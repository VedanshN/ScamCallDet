import asyncio
import json
from fastapi import FastAPI, WebSocket, WebSocketDisconnect
from fastapi.responses import Response
from model import tokenization, classification
from agent import agent_response
from whisper_stt import StreamingWhisperSession

app = FastAPI()
agent_responses = {}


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
@app.get("/decoder_classifier")
def decoder(text: str):
    enc=tokenization(text)
    cl=classification(enc)
    if int(cl)==1:
        return {"class":"scam"}
    else:
        return {"class":"normal"}
@app.get("/tts")
def tts(text: str):
    pass
    return Response(content=audio, media_type="audio/wav")

@app.post("/agent_response")
def res(text: str,call_id: int):
    if call_id in agent_responses.keys():
        text+=agent_responses[call_id]
        agent_responses[call_id]=text
    else:
        agent_responses[call_id]=text
    res=agent_response(text)
    text+=res
    agent_responses[call_id]=text
    return {"response":res}
@app.get("/endcall")
def end_call(call_id):
    agent_responses[call_id]=""
    return {"status":"ok"}
