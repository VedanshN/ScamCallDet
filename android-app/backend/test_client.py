"""Small test client for backend/mock_server.py. It uses the real protocol.

Run (start the server first):
    python backend/test_client.py
    python backend/test_client.py ws://127.0.0.1:8000
"""

import asyncio
import json
import sys
import urllib.parse
import urllib.request

import websockets

BASE = sys.argv[1] if len(sys.argv) > 1 else "ws://127.0.0.1:8000"
HTTP = BASE.replace("ws://", "http://").replace("wss://", "https://")
CALL_ID = 1700000000  # integer call id, like a session start time in seconds
CHUNK = bytes(3200)  # 100 ms of silence in 16 kHz mono PCM16
TOTAL_CHUNKS = 20  # two blocks of 10 chunks -> two transcripts


def http_call(path: str, method: str = "GET", **params) -> dict:
    url = f"{HTTP}{path}?{urllib.parse.urlencode(params)}"
    data = b"" if method == "POST" else None
    request = urllib.request.Request(url, data=data, method=method)
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.loads(response.read())


async def main():
    transcripts = []
    async with websockets.connect(f"{BASE}/stt") as ws:
        await ws.send(json.dumps({"type": "start", "call_id": str(CALL_ID)}))
        for _ in range(TOTAL_CHUNKS):
            await ws.send(CHUNK)
            await asyncio.sleep(0.01)
        while len(transcripts) < 2:
            raw = await asyncio.wait_for(ws.recv(), timeout=5)
            message = json.loads(raw)
            print("Transcript message:", message)
            transcripts.append(message)
        await ws.send(json.dumps({"type": "end"}))

    text = transcripts[-1].get("full_text", "")[-2000:]
    cls = http_call("/decoder_classifier", text=text)
    print("decoder_classifier:", cls)
    if cls.get("class") == "scam":
        agent = http_call("/agent_response", method="POST", text=text, call_id=CALL_ID)
        print("agent_response:", agent)
    end = http_call("/endcall", call_id=CALL_ID)
    print("endcall:", end)
    print("OK")


if __name__ == "__main__":
    asyncio.run(main())
