package com.example.callvoiceapp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Foreground service with the "microphone" type.
 *
 * It records 16 kHz mono PCM from the microphone and streams 100 ms chunks to
 * the backend /stt WebSocket. Transcript messages go to the screen and are
 * checked with /decoder_classifier. If the class is "scam", the service asks
 * /agent_response for advice and shows it in the reply box.
 */
class AudioStreamService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var streamJob: Job? = null

    // WebSocket client: no read timeout, the socket stays open.
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    // HTTP client for the classifier, agent and endcall calls.
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private var socket: WebSocket? = null
    private val dropped = AtomicBoolean(false)
    private val dropReason = AtomicReference("")

    // Numeric call id for the current listening session (start time in seconds).
    @Volatile
    private var callId: Long = 0L

    // Last text sent to the classifier, to skip repeats.
    @Volatile
    private var lastCheckedText: String = ""

    // Incremented on every start and stop, so late results do not touch a new session.
    @Volatile
    private var sessionSeq: Long = 0L

    private val classifyMutex = Mutex()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }

        // Must call startForeground quickly, especially when the activity used
        // startForegroundService(). Android 14 also checks the mic permission here.
        startInForeground()

        if (streamJob?.isActive != true) {
            sessionSeq++
            callId = System.currentTimeMillis() / 1000
            lastCheckedText = ""
            StreamState.begin()
            streamJob = scope.launch { runSession() }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        closeSocket()
        scope.cancel()
        super.onDestroy()
    }

    // --- Foreground notification ---

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Microphone streaming",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun startInForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioStreamService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle("Call Voice App")
            .setContentText("Listening to the microphone")
            .setContentIntent(openIntent)
            .addAction(0, "Stop", stopIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    // --- Streaming (WebSocket /stt) ---

    private suspend fun runSession() {
        var reconnectUsed = false
        while (true) {
            try {
                streamOnce()
                return // stopped by the user
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                closeSocket()
                if (reconnectUsed) {
                    finishCall()
                    StreamState.setError(e.message ?: "Connection failed")
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return
                }
                reconnectUsed = true
                StreamState.setStatus(StreamStatus.LISTENING, "Connection lost. Reconnecting...")
                delay(1000)
            }
        }
    }

    /**
     * Opens the microphone and the WebSocket, then sends audio chunks until the
     * user stops the service or the connection drops (throws on drop).
     */
    private suspend fun streamOnce() {
        StreamState.setStatus(StreamStatus.LISTENING, "Connecting to ${BackendConfig.STT_URL}...")
        val recorder = createRecorder()
        try {
            recorder.startRecording()
            dropped.set(false)
            dropReason.set("")

            val ws = connectWebSocket()
            val startSent = ws.send("""{"type":"start","call_id":"$callId"}""")
            if (!startSent) throw IOException("Could not send the start message")
            StreamState.setStatus(StreamStatus.SENDING, "Connected. Sending audio...")

            val buffer = ByteArray(BackendConfig.CHUNK_BYTES)
            var sentFirst = false
            while (coroutineContext.isActive && !dropped.get()) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read <= 0) throw IOException("Microphone read failed ($read)")
                val sent = ws.send(buffer.toByteString(0, read))
                if (!sent) throw IOException(dropReason.get().ifEmpty { "Connection lost" })
                if (!sentFirst) {
                    sentFirst = true
                    StreamState.setStatus(StreamStatus.CONNECTED, "Streaming audio. Waiting for speech...")
                }
            }
            if (dropped.get()) throw IOException(dropReason.get().ifEmpty { "Connection lost" })
        } finally {
            runCatching { recorder.stop() }
            recorder.release()
        }
    }

    private fun createRecorder(): AudioRecord {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Microphone permission is not granted")
        }
        val minBuffer = AudioRecord.getMinBufferSize(
            BackendConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuffer <= 0) throw IOException("The microphone does not support 16 kHz mono PCM16")
        val bufferSize = maxOf(minBuffer, BackendConfig.CHUNK_BYTES * 4)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            BackendConfig.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("Could not open the microphone")
        }
        return recorder
    }

    private suspend fun connectWebSocket(): WebSocket {
        val opened = CompletableDeferred<WebSocket>()
        val request = Request.Builder().url(BackendConfig.STT_URL).build()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                opened.complete(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                dropReason.set(t.message ?: "Connection failed")
                dropped.set(true)
                opened.completeExceptionally(IOException(dropReason.get()))
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                dropReason.set("Server closed the connection ($code)")
                dropped.set(true)
                opened.completeExceptionally(IOException(dropReason.get()))
            }
        }
        val ws = client.newWebSocket(request, listener)
        socket = ws
        return withTimeout(10_000) { opened.await() }
    }

    private fun handleMessage(text: String) {
        try {
            val json = JSONObject(text)
            if (json.optString("type") == "transcript") {
                onTranscript(json.optString("text"), json.optString("full_text"))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring bad message from server: $text", e)
        }
    }

    // --- Transcript -> classifier -> agent ---

    /** Called on an OkHttp thread. Does not block audio capture. */
    private fun onTranscript(newWords: String, fullText: String) {
        val words = newWords.trim()
        if (words.isEmpty()) return
        StreamState.addTranscript(words)

        // Use full_text when it is present, cut to the latest MAX_TEXT_CHARS.
        val source = fullText.trim().ifEmpty { words }
        val checkText = if (source.length > BackendConfig.MAX_TEXT_CHARS) {
            source.takeLast(BackendConfig.MAX_TEXT_CHARS)
        } else {
            source
        }
        if (checkText == lastCheckedText) return
        lastCheckedText = checkText

        val seq = sessionSeq
        scope.launch {
            classifyMutex.withLock { classifyAndRespond(checkText, seq) }
        }
    }

    private suspend fun classifyAndRespond(text: String, seq: Long) {
        val cls = try {
            val body = withContext(Dispatchers.IO) {
                httpGet(BackendConfig.decoderClassifierUrl(text))
            }
            JSONObject(body).optString("class").lowercase()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (seq == sessionSeq) {
                StreamState.setDetailError("Scam check failed: ${e.message ?: e.javaClass.simpleName}")
            }
            return
        }
        if (seq != sessionSeq) return

        when (cls) {
            "scam" -> {
                StreamState.setDetail("Scam detected. Getting advice...")
                try {
                    val body = withContext(Dispatchers.IO) {
                        httpPost(BackendConfig.agentResponseUrl(text, callId))
                    }
                    val reply = JSONObject(body).optString("response")
                    if (seq == sessionSeq) {
                        if (reply.isNotBlank()) StreamState.setReply(reply)
                        StreamState.setDetail("Scam detected. Advice received.")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (seq == sessionSeq) {
                        StreamState.setDetailError("Advice request failed: ${e.message ?: e.javaClass.simpleName}")
                    }
                }
            }

            "normal" -> StreamState.setDetail("normal")

            else -> StreamState.setDetailError("Unexpected class from server: '$cls'")
        }
    }

    private fun httpGet(url: String): String {
        val request = Request.Builder().url(url).get().build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return body
        }
    }

    private fun httpPost(url: String): String {
        val request = Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return body
        }
    }

    // --- End of call ---

    /** Sends {"type":"end"} on the socket and calls /endcall once per session. */
    private fun finishCall() {
        val id = callId
        if (id == 0L) return
        callId = 0L
        val ws = socket
        socket = null
        ws?.send("""{"type":"end"}""")
        // Run on a plain thread: the service can stop before this work ends.
        Thread {
            runCatching { httpGet(BackendConfig.endCallUrl(id)) }
                .onFailure { Log.w(TAG, "endcall failed", it) }
            // Give the end frame time to reach the server before closing.
            runCatching { Thread.sleep(400) }
            runCatching { ws?.close(1000, "Stopped") }
        }.start()
    }

    private fun closeSocket() {
        socket?.close(1000, "Stopped")
        socket = null
    }

    private fun stopEverything() {
        sessionSeq++
        streamJob?.cancel()
        streamJob = null
        finishCall() // sends end on the still-open socket
        closeSocket()
        StreamState.setIdle()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    companion object {
        private const val TAG = "AudioStreamService"
        private const val CHANNEL_ID = "mic_stream"
        private const val NOTIFICATION_ID = 1

        const val ACTION_START = "com.example.callvoiceapp.action.START"
        const val ACTION_STOP = "com.example.callvoiceapp.action.STOP"

        /** Call after RECORD_AUDIO is granted. */
        fun start(context: Context) {
            val intent = Intent(context, AudioStreamService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        /** Also works from the notification "Stop" action. */
        fun stop(context: Context) {
            val intent = Intent(context, AudioStreamService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }
    }
}
