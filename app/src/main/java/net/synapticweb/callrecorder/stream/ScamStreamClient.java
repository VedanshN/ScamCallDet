/*
 * Derivative work based on modifications of SW Call Recorder.
 * Original copyright (C) 2019 Eugen Rădulescu <synapticwebb@gmail.com> - All rights reserved.
 */

package net.synapticweb.callrecorder.stream;

import net.synapticweb.callrecorder.CrLog;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

/**
 * Streams resampled 16 kHz mono int16 PCM audio frames from a {@link PcmRingBuffer}
 * over a secure WebSocket (wss://) to the faster-whisper + scam detection backend.
 * Runs entirely on a dedicated worker thread so AudioRecord is never blocked.
 */
public class ScamStreamClient {
    public interface Listener {
        void onEvent(ScamEvent event);

        void onConnectionStateChanged(boolean connected, String reason);
    }

    private static final int CHUNK_READ_BYTES = 8192;
    private static final long POLL_TIMEOUT_MS = 100L;
    private static final int NORMAL_CLOSURE_STATUS = 1000;
    private static final long BASE_RECONNECT_MS = 1000L;
    private static final long MAX_RECONNECT_MS = 15000L;

    private final String serverUrl;
    private final String authToken;
    private final PcmRingBuffer ringBuffer;
    private final int inputSampleRate;
    private final int inputChannels;
    private final String direction;
    private final Listener listener;
    private final String callId;
    private final OkHttpClient httpClient;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean connected = new AtomicBoolean(false);
    private volatile WebSocket webSocket;
    private Thread workerThread;

    public ScamStreamClient(String serverUrl,
                            String authToken,
                            PcmRingBuffer ringBuffer,
                            int inputSampleRate,
                            int inputChannels,
                            boolean incoming,
                            Listener listener) {
        this.serverUrl = serverUrl;
        this.authToken = authToken;
        this.ringBuffer = ringBuffer;
        this.inputSampleRate = inputSampleRate;
        this.inputChannels = inputChannels;
        this.direction = incoming ? "incoming" : "outgoing";
        this.listener = listener;
        this.callId = UUID.randomUUID().toString();
        this.httpClient = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
    }

    public String getCallId() {
        return callId;
    }

    public void start() {
        if (serverUrl == null || serverUrl.trim().isEmpty()) {
            CrLog.log(CrLog.DEBUG, "ScamStreamClient: no server URL configured; live detection disabled.");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        workerThread = new Thread(this::streamLoop, "ScamStreamWorker");
        workerThread.start();
    }

    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        WebSocket ws = webSocket;
        webSocket = null;
        if (ws != null) {
            try {
                JSONObject endMsg = new JSONObject();
                endMsg.put("type", "end");
                endMsg.put("call_id", callId);
                ws.send(endMsg.toString());
            } catch (JSONException ignored) {
            }
            ws.close(NORMAL_CLOSURE_STATUS, "Call ended");
        }
        connected.set(false);
    }

    private void streamLoop() {
        byte[] rawBuf = new byte[CHUNK_READ_BYTES];
        int reconnectAttempt = 0;

        while (running.get() && !Thread.currentThread().isInterrupted()) {
            if (!connected.get() && webSocket == null) {
                openSocket();
                long backoff = Math.min(MAX_RECONNECT_MS, BASE_RECONNECT_MS * (1L << Math.min(reconnectAttempt, 4)));
                reconnectAttempt++;
                try {
                    Thread.sleep(Math.min(backoff, 2000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }

            if (connected.get()) {
                reconnectAttempt = 0;
            }

            try {
                int read = ringBuffer.readBlocking(rawBuf, 0, rawBuf.length, POLL_TIMEOUT_MS);
                if (read > 0 && connected.get()) {
                    WebSocket ws = webSocket;
                    if (ws != null) {
                        byte[] pcm16k = Resampler.toMonoResampledPcm16(
                                rawBuf, read, inputSampleRate, inputChannels, Resampler.TARGET_SAMPLE_RATE);
                        if (pcm16k.length > 0) {
                            ws.send(ByteString.of(pcm16k));
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void openSocket() {
        Request.Builder reqBuilder = new Request.Builder().url(serverUrl);
        if (authToken != null && !authToken.isEmpty()) {
            reqBuilder.addHeader("Authorization", "Bearer " + authToken);
        }

        webSocket = httpClient.newWebSocket(reqBuilder.build(), new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                connected.set(true);
                try {
                    JSONObject startMsg = new JSONObject();
                    startMsg.put("type", "start");
                    startMsg.put("call_id", callId);
                    startMsg.put("sample_rate", Resampler.TARGET_SAMPLE_RATE);
                    startMsg.put("encoding", "pcm_s16le");
                    startMsg.put("channels", 1);
                    startMsg.put("direction", direction);
                    ws.send(startMsg.toString());
                } catch (JSONException e) {
                    CrLog.log(CrLog.ERROR, "ScamStreamClient: failed to send start header: " + e.getMessage());
                }
                if (listener != null) {
                    listener.onConnectionStateChanged(true, "Connected");
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                if (listener == null) {
                    return;
                }
                try {
                    ScamEvent event = ScamEvent.fromJson(text);
                    listener.onEvent(event);
                } catch (JSONException e) {
                    CrLog.log(CrLog.ERROR, "ScamStreamClient: malformed JSON event: " + e.getMessage());
                }
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                ws.close(NORMAL_CLOSURE_STATUS, null);
                connected.set(false);
                webSocket = null;
                if (listener != null) {
                    listener.onConnectionStateChanged(false, reason);
                }
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                connected.set(false);
                webSocket = null;
                String msg = t != null ? t.getMessage() : "WebSocket failure";
                CrLog.log(CrLog.ERROR, "ScamStreamClient: failure: " + msg);
                if (listener != null) {
                    listener.onConnectionStateChanged(false, msg);
                }
            }
        });
    }
}
