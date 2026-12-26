import asyncio
import json
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import Response
from model import tokenization, classification
from agent import agent_response
from whisper_stt import StreamingWhisperSession
import httpx
app = FastAPI()
agent_responses = {}

cl=0
@app.get("/")
def home():
    return {"message": "this is home page"}


@app.websocket("/stt")
async def stt(websocket: WebSocket):
    await websocket.accept()
    session = StreamingWhisperSession(
        sample_rate=16000,
        window_seconds=4.0,
        overlap_seconds=1.0,
    )
    call_id = "unknown"
    try:
        while True:
            message = await websocket.receive()
            if message.get("type") == "websocket.disconnect":
                break

            if "text" in message and message["text"] is not None:
                try:
                    data = json.loads(message["text"])
                except json.JSONDecodeError:
                    continue
                msg_type = data.get("type")
                if msg_type == "start":
                    call_id = str(data.get("call_id", "unknown"))
                elif msg_type == "end":
                    delta = await asyncio.to_thread(session.flush)
                    if delta:
                        
                        await websocket.send_text(json.dumps({
                            "type": "transcript",
                            "call_id": call_id,
                            "text": delta,
                            "full_text": session.full_text,
                        }))
                    agent_responses[call_id]+=session.full_text
                    if cl!=1:
                        async with httpx.AsyncClient() as client:
                            response = await client.post(
                            "http://localhost:8000/decoder_classifier",
                            json={"text":session.full_text,"call_id":call_id},
                            )
                            response.raise_for_status()
                    else:
                        async with httpx.AsyncClient() as client:
                            response = await client.post(
                                "http://localhost:8000/agent_response",
                                json={"call_id":call_id},
                            )
                            response.raise_for_status()
                    break

            elif "bytes" in message and message["bytes"] is not None:
                deltas = await asyncio.to_thread(session.push_pcm, message["bytes"])
                for delta in deltas:
                    await websocket.send_text(json.dumps({
                        "type": "transcript",
                        "call_id": call_id,
                        "text": delta,
                        "full_text": session.full_text,
                    }))
                
    except WebSocketDisconnect:
        pass
    finally:
        session.clear()
@app.post("/decoder_classifier")
async def decoder(payload: dict):
    enc=tokenization(payload["text"])
    global cl
    cl=classification(enc)
    if int(cl)==1:
        async with httpx.AsyncClient() as client:
            response = await client.post("http://localhost:8000/agent_response",json={"call_id": payload["call_id"]})
            response.raise_for_status()
    else:
        return {"class":"normal"}

@app.post("/agent_response")
async def res(payload: dict):
    res=agent_response(agent_responses[payload["call_id"]])
    print(res)
    agent_responses[payload["call_id"]]+=res
    return {"response":res}
@app.get("/endcall")
def end_call(call_id):
    agent_responses[call_id]=""
    return {"status":"ok"}
