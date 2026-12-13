# Evaluate JS in the phone's Deck Home WebView over adb-forwarded DevTools (port 9333)
import json, sys, urllib.request, websocket
pages = json.load(urllib.request.urlopen('http://127.0.0.1:9333/json'))
ws = websocket.create_connection(pages[0]['webSocketDebuggerUrl'], timeout=15, suppress_origin=True)
js = open(sys.argv[1], encoding='utf-8').read() if len(sys.argv) > 1 else sys.stdin.read()
ws.send(json.dumps({'id': 1, 'method': 'Runtime.evaluate', 'params': {'expression': js, 'returnByValue': True}}))
while True:
    m = json.loads(ws.recv())
    if m.get('id') == 1: print(json.dumps(m['result'].get('result', {}).get('value', m['result']), indent=1)[:6000]); break
