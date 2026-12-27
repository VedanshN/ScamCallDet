"""Test client for the REAL backend (ScamCallDet server). Uses the real protocol.

Run:
    python backend/test_real_client.py speech.wav
    python backend/test_real_client.py speech.wav ws://127.0.0.1:8000

The wav file can be any sample rate / mono 16-bit. It is converted to
16 kHz mono signed 16-bit little-endian PCM, the format the app sends.
"""

import asyncio
import io
import json
import sys
import urllib.parse
import urllib.request
import wave

import numpy as np
import websockets

BASE = sys.argv[2] if len(sys.argv) > 2 else "ws://127.0.0.1:8000"
HTTP = BASE.replace("ws://", "http://").replace("wss://", "https://")
CALL_ID = 1700000000
CHUNK_BYTES = 3200  # 100 ms at 16 kHz mono PCM16


def load_pcm16k(path: str) -> bytes:
    with wave.open(path, "rb") as wav:
        rate = wav.getframerate()
        channels = wav.getnchannels()
        if wav.getsampwidth() != 2:
            raise ValueError("wav must be 16-bit")
        data = np.frombuffer(wav.readframes(wav.getnframes()), dtype=np.int16)
    if channels > 1:
        data = data.reshape(-1, channels).mean(axis=1).astype(np.int16)
    if rate != 16000 and len(data) > 1:
        new_len = int(round(len(data) * 16000 / rate))
        old_x = np.linspace(0, 1, len(data))
        new_x = np.linspace(0, 1, new_len)
        data = np.interp(new_x, old_x, data.astype(np.float32)).astype(np.int16)
    return data.tobytes()


def http_call(path: str, method: str = "GET", **params):
    url = f"{HTTP}{path}?{urllib.parse.urlencode(params)}"
    data = b"" if method == "POST" else None
    request = urllib.request.Request(url, data=data, method=method)
    try:
        with urllib.request.urlopen(request, timeout=180) as response:
            return response.status, json.loads(response.read())
    except urllib.error.HTTPError as error:
        body = error.read().decode("utf-8", "replace")[:300]
        return error.code, body


async def main():
    pcm = load_pcm16k(sys.argv[1])
    print(f"Audio: {len(pcm)} bytes = {len(pcm) / 32000:.1f} s at 16 kHz mono")
    transcripts = []
    async with websockets.connect(f"{BASE}/stt", max_size=None) as ws:
        await ws.send(json.dumps({"type": "start", "call_id": str(CALL_ID)}))
        for offset in range(0, len(pcm), CHUNK_BYTES):
            await ws.send(pcm[offset : offset + CHUNK_BYTES])
            await ws.recv() if False else None
        # Read whatever the server sends before we end the call.
        while True:
            try:
                raw = await asyncio.wait_for(ws.recv(), timeout=8)
            except asyncio.TimeoutError:
                break
            message = json.loads(raw)
            print("Transcript message:", message)
            transcripts.append(message)
        await ws.send(json.dumps({"type": "end"}))
        # The server flushes the last window on "end".
        try:
            while True:
                raw = await asyncio.wait_for(ws.recv(), timeout=30)
                message = json.loads(raw)
                print("Transcript message:", message)
                transcripts.append(message)
        except (asyncio.TimeoutError, websockets.ConnectionClosed):
            pass

    if not transcripts:
        print("No transcripts received.")
        return
    text = transcripts[-1].get("full_text", "")[-2000:]
    print("--- classifier text ---")
    print(text)
    status, cls = http_call("/decoder_classifier", text=text)
    print("decoder_classifier:", status, cls)
    if isinstance(cls, dict) and cls.get("class") == "scam":
        status, agent = http_call("/agent_response", method="POST", text=text, call_id=CALL_ID)
        print("agent_response:", status, agent)
    status, end = http_call("/endcall", call_id=CALL_ID)
    print("endcall:", status, end)


if __name__ == "__main__":
    asyncio.run(main())
