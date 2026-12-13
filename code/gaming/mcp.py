# Minimal Macro Deck MCP client (JSON-RPC over HTTP). Usage: python mcp.py <tool> <args.json|-> 
import json, sys, os, urllib.request
cfg = json.load(open(os.path.expanduser('~/.claude.json'), encoding='utf-8'))
srv = cfg['projects'][os.path.expanduser('~').replace('\\', '/')]['mcpServers']['macro-deck']
URL, HDR = srv['url'], dict(srv.get('headers', {}))
def post(body, sid=None):
    h = dict(HDR, **{'Content-Type': 'application/json', 'Accept': 'application/json, text/event-stream'})
    if sid: h['Mcp-Session-Id'] = sid
    r = urllib.request.urlopen(urllib.request.Request(URL, json.dumps(body).encode(), h), timeout=60)
    txt = r.read().decode('utf-8'); sid2 = r.headers.get('Mcp-Session-Id')
    if txt.startswith('event:') or 'data:' in txt[:20]:
        txt = '\n'.join(l[5:].strip() for l in txt.splitlines() if l.startswith('data:'))
    return (json.loads(txt) if txt.strip() else None), sid2
def call(tool, args):
    _, sid = post({'jsonrpc': '2.0', 'id': 1, 'method': 'initialize', 'params': {'protocolVersion': '2025-03-26', 'capabilities': {}, 'clientInfo': {'name': 'deck-script', 'version': '1'}}})
    post({'jsonrpc': '2.0', 'method': 'notifications/initialized'}, sid)
    res, _ = post({'jsonrpc': '2.0', 'id': 2, 'method': 'tools/call', 'params': {'name': tool, 'arguments': args}}, sid)
    return res
if __name__ == '__main__':
    a = sys.argv[2]; args = json.load(sys.stdin if a == '-' else open(a, encoding='utf-8'))
    r = call(sys.argv[1], args)
    print(json.dumps(r)[:3000])
