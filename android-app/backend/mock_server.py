"""Mock backend for Call Voice App. It follows the real backend protocol.

Run:
    python -m pip install websockets
    python backend/mock_server.py

It listens on port 8000 and answers the same paths as the real backend:

  WS   /stt
       App sends {"type":"start","call_id":"<string>"}, then binary PCM frames
       (16 kHz, mono, signed 16-bit little-endian, 3200 bytes = 100 ms), then
       {"type":"end"}.
       Every 10 chunks (about 1 second) the server sends:
         {"type":"transcript","call_id":"...","text":"<new words>","full_text":"..."}

  GET  /decoder_classifier?text=<text>
       -> {"class":"scam"} or {"class":"normal"}   (mock rule: "scam" in text)

  POST /agent_response?text=<text>&call_id=<int>
       -> {"response":"<advice text>"}

  GET  /endcall?call_id=<int>
       -> {"status":"ok"}

The mock answers are fixed. No real speech-to-text or model is used.
Needs websockets 14 or newer (the new asyncio server API).
"""

import asyncio
import json
from urllib.parse import parse_qs, urlparse

from websockets.asyncio.server import serve
from websockets.datastructures import Headers
from websockets.http11 import Response

HOST = "0.0.0.0"
PORT = 8000
CHUNKS_PER_TRANSCRIPT = 10  # 10 x 100 ms = about 1 second of audio

# The mock cycles through these phrases. The second one triggers the "scam" path.
MOCK_PHRASES = [
    "hello this is a mock transcript",
    "this is a scam call please send money now",
]

MOCK_REPLY = (
    "# Scam warning (mock)\n\n"
    "This looks like a scam call.\n\n"
    "- Do not share OTPs or PINs.\n"
    "- Hang up and call your bank.\n"
    "- Check the number with the official app.\n"
)

# call_id -> list of texts sent to /agent_response (kept in memory, like the real server)
call_history: dict[str, list[str]] = {}


def log(message: str) -> None:
    print(message, flush=True)


def json_response(status: int, payload: dict) -> Response:
    body = json.dumps(payload).encode("utf-8")
    headers = Headers(
        [
            ("Content-Type", "application/json"),
            ("Content-Length", str(len(body))),
            ("Connection", "close"),
        ]
    )
    reason = "OK" if status == 200 else "Not Found"
    return Response(status, reason, headers, body)


def handle_http(request) -> Response:
    url = urlparse(request.path)
    query = parse_qs(url.query)
    text = query.get("text", [""])[0]
    call_id = query.get("call_id", [""])[0]

    if url.path == "/decoder_classifier":
        cls = "scam" if "scam" in text.lower() else "normal"
        log(f"[http] decoder_classifier -> {cls} for text: {text[:60]!r}")
        return json_response(200, {"class": cls})

    if url.path == "/agent_response":
        call_history.setdefault(call_id, []).append(text)
        log(f"[http] agent_response for call_id={call_id!r}, saved {len(call_history[call_id])} entries")
        return json_response(200, {"response": MOCK_REPLY})

    if url.path == "/endcall":
        log(f"[http] endcall for call_id={call_id!r}")
        return json_response(200, {"status": "ok"})

    return json_response(404, {"error": "not found"})


def process_request(connection, request):
    # WebSocket handshake for /stt passes through. All other requests are HTTP.
    if request.headers.get("Upgrade", "").lower() == "websocket":
        return None
    return handle_http(request)


async def stt_handler(websocket):
    call_id = ""
    full_text = ""
    chunks = 0
    phrase_index = 0
    log("[stt] client connected")
    try:
        async for message in websocket:
            if isinstance(message, bytes):
                if not call_id:
                    continue  # audio before a start message: ignore
                chunks += 1
                if chunks >= CHUNKS_PER_TRANSCRIPT:
                    words = MOCK_PHRASES[phrase_index % len(MOCK_PHRASES)]
                    phrase_index += 1
                    full_text = (full_text + " " + words).strip()[-4000:]
                    await websocket.send(
                        json.dumps(
                            {
                                "type": "transcript",
                                "call_id": call_id,
                                "text": words,
                                "full_text": full_text,
                            }
                        )
                    )
                    log(f"[stt] transcript for call {call_id}: {words}")
                    chunks = 0
            else:
                try:
                    data = json.loads(message)
                except ValueError:
                    continue
                kind = data.get("type")
                if kind == "start":
                    call_id = str(data.get("call_id", ""))
                    log(f"[stt] start call_id={call_id!r}")
                elif kind == "end":
                    log(f"[stt] end call_id={call_id!r}")
                    await websocket.close()
    except Exception as error:
        log(f"[stt] client error: {error}")
    log("[stt] client disconnected")


async def main():
    async with serve(stt_handler, HOST, PORT, process_request=process_request):
        log(f"Mock server listening on ws://{HOST}:{PORT}/stt and http://{HOST}:{PORT}")
        await asyncio.Future()  # run until Ctrl+C


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        log("Server stopped")
