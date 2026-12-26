from ollama import chat

def agent_response(text):
	res =chat(
		model='gemma3:1b',
		messages=[
		{'role': 'system', 'content': """your are an intelligent agent whose purpose it to provide advice and questions to expose the scam definetly.
	you will be give the context of a scam call and your job is to give users advice to not fall into the scam and prevent user from giving any money away to scammer. 
	Answer in small text with only the questions the user is supposed to ask or actions that user is supposed to do """},
		{'role': 'user', 'content': text}]
	)
	return res['message']['content']
