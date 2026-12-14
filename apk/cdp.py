# Évalue une expression JavaScript dans la WebView de l'appli (débogage USB de l'émulateur).
import json, sys, urllib.request
import websocket
tabs = json.load(urllib.request.urlopen('http://127.0.0.1:9222/json', timeout=10))
page = [t for t in tabs if t.get('type') == 'page'][0]
ws = websocket.create_connection(page['webSocketDebuggerUrl'], timeout=10, suppress_origin=True)
ws.send(json.dumps({'id': 1, 'method': 'Runtime.evaluate', 'params': {'expression': sys.argv[1], 'returnByValue': True}}))
while True:
    r = json.loads(ws.recv())
    if r.get('id') == 1:
        print(json.dumps(r['result']['result'].get('value')))
        break
