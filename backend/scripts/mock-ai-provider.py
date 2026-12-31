"""Local integration-test upstream. Never deploy this mock with the application."""
import json
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

lock = threading.Lock()
calls = []
seen = {}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path != '/test/calls':
            self.send_error(404)
            return
        with lock:
            body = json.dumps(calls).encode()
        self.send_response(200)
        self.send_header('Content-Type', 'application/json')
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        if self.path != '/v1/chat/completions' or self.headers.get('Authorization') != 'Bearer isolated-mock-key':
            self.send_error(401)
            return
        payload = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        context = payload['messages'][-1]['content']
        marker = next((item for item in ('MOCK_RATE_LIMIT', 'MOCK_TIMEOUT', 'MOCK_DIRECT_ANSWER', 'MOCK_INCOMPLETE_ANSWER', 'MOCK_GENERAL_QUESTION') if item in context), '')
        with lock:
            seen[marker] = seen.get(marker, 0) + 1
            count = seen[marker]
            calls.append({'timestamp': time.time(), 'marker': marker, 'context': context, 'model': payload['model']})
        if marker == 'MOCK_RATE_LIMIT' and count == 1:
            self.send_response(429)
            self.send_header('Retry-After', '12')
            self.send_header('Content-Length', '0')
            self.end_headers()
            return
        if marker == 'MOCK_TIMEOUT' and count == 1:
            time.sleep(8)
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()
        try:
            chunks = [
                {'choices': [{'delta': {'content': 'Inspect the function and compare it with the public test. ' * 4}}]},
                {'choices': [{'delta': {'content': 'Verify the change using the provided sample.'}}]},
                {'choices': [], 'usage': {'prompt_tokens': 120, 'completion_tokens': 40}},
            ]
            if marker=='MOCK_DIRECT_ANSWER':
                chunks=[{'choices':[{'delta':{'content':'Replace the condition with the following:\n```python\nreturn True\n```'}}]}]
            if marker=='MOCK_INCOMPLETE_ANSWER':
                answer="I'll start by examining the repository. Let me first inspect the source files." if count==1 else 'Use `new ArrayList<>()` to create a mutable Java list.'
                chunks=[{'choices':[{'delta':{'content':answer},'finish_reason':'stop'}]}, {'choices': [], 'usage': {'prompt_tokens': 40, 'completion_tokens': 20}}]
            if marker=='MOCK_GENERAL_QUESTION':
                answer='Use Integer.parseInt for an int.\n\n```java\nint number = Integer.parseInt("123");\n```\n\nInvalid text raises NumberFormatException.'
                chunks=[{'choices':[{'delta':{'content':answer},'finish_reason':'stop'}]}, {'choices': [], 'usage': {'prompt_tokens': 40, 'completion_tokens': 20}}]
            for chunk in chunks:
                self.wfile.write(f'data: {json.dumps(chunk)}\n\n'.encode())
                self.wfile.flush()
                time.sleep(.2)
            self.wfile.write(b'data: [DONE]\n\n')
        except (BrokenPipeError, ConnectionResetError):
            pass


ThreadingHTTPServer(('0.0.0.0', 8090), Handler).serve_forever()
