package com.example.callvoiceapp

import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Backend settings and protocol, in one place.
 *
 * Real backend (default port 8000, plain ws:// and http://, no auth):
 *
 * 1. WebSocket ws://HOST:8000/stt  (audio in, transcripts out)
 *    - App -> server text frame:   {"type":"start","call_id":"<string>"}  (sent first)
 *    - App -> server binary frames: raw PCM audio, 16 kHz, mono, signed 16-bit
 *      little-endian. One frame is 3200 bytes = 100 ms of audio.
 *    - App -> server text frame:   {"type":"end"}  (sent when listening stops)
 *    - Server -> app JSON text frame:
 *        {"type":"transcript","call_id":"...","text":"<new words>","full_text":"<whole transcript>"}
 *      This socket sends transcripts only. No reply here.
 *
 * 2. GET http://HOST:8000/decoder_classifier?text=<text>
 *    Response: {"class":"scam"} or {"class":"normal"}
 *
 * 3. POST http://HOST:8000/agent_response?text=<text>&call_id=<int>
 *    Response: {"response":"<advice text>"}
 *
 * 4. GET http://HOST:8000/endcall?call_id=<int>
 *    Response: {"status":"ok"}  (called when listening stops)
 *
 * call_id is an integer on the HTTP endpoints. The app uses the session start
 * time in seconds and sends its string form on the WebSocket.
 */
object BackendConfig {
    // Android emulator: 10.0.2.2 is the host computer (your laptop).
    // Real phone: replace with the laptop's local network IP, for example "192.168.1.20".
    const val HOST = "10.0.2.2"
    const val PORT = 8000

    const val SAMPLE_RATE = 16000
    const val CHUNK_BYTES = 3200 // 3200 bytes = 1600 samples = 100 ms of PCM16 mono at 16 kHz

    // Max characters sent to the HTTP endpoints, so requests stay small.
    const val MAX_TEXT_CHARS = 2000

    val STT_URL: String = "ws://$HOST:$PORT/stt"

    fun decoderClassifierUrl(text: String): String =
        baseHttpUrl("decoder_classifier").addQueryParameter("text", text).build().toString()

    fun agentResponseUrl(text: String, callId: Long): String =
        baseHttpUrl("agent_response")
            .addQueryParameter("text", text)
            .addQueryParameter("call_id", callId.toString())
            .build()
            .toString()

    fun endCallUrl(callId: Long): String =
        baseHttpUrl("endcall").addQueryParameter("call_id", callId.toString()).build().toString()

    private fun baseHttpUrl(path: String) =
        "http://$HOST:$PORT".toHttpUrl().newBuilder().addPathSegment(path)
}
