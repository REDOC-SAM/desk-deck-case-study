# Rebuilds the Macro Deck "Gaming" folder: big CPU / GPU / RAM / FPS tiles + volume, mute, back.
# usage: python gaming_layout.py [tall|wide] [dry]
import json, sys, base64, uuid, mcp
G = '7cbd6595-ded9-442b-9cd8-13289560a098'
PROFILE = 'e341118b-020b-407c-8c61-08e5f470e124'; HOME = 'f860088a-b260-4976-87e0-356b57c0701a'
mode = sys.argv[1] if len(sys.argv) > 1 else 'tall'
dry = 'dry' in sys.argv
def j(r): return json.loads(r['result']['content'][0]['text'])

old = j(mcp.call('list', {'entity': 'widgets', 'folderId': G}))['items']
back = j(mcp.call('get', {'entity': 'widgets', 'id': '6b5beee5-9e5f-4354-9354-cb877f24a553'}))['item']  # Games folder Back
vars_ = [v['name'] for v in j(mcp.call('list', {'entity': 'variables'}))['items']]
icon = 'data:image/webp;base64,' + base64.b64encode(open('mute.webp', 'rb').read()).decode()

def P(name, typ, label, value, required=False, desc=None):
    return {'name': name, 'type': typ, 'label': label, 'description': desc, 'required': required, 'secret': False,
            'options': None, 'defaultValue': None, 'value': value}
def graph(var, title, mx):
    return {'valueVariable': var, 'title': title, 'subtitle': '', 'showSubtitle': True, 'maxValue': mx, 'minValue': 0,
            'flows': '[]', 'border': {'style': 'off'}, 'thresholdsEnabled': False, 'backgroundColor': '#000000'}

stats = [('core_average_temperature', 'CPU Temp', 100), ('gpu_core_temperature', 'GPU Temp', 100),
         ('system_ram_used_gb', 'RAM', 16), ('game_fps', 'FPS', 165)]
if mode == 'tall':   # 4 columns x 3 rows: stats 1 wide x 2 tall, controls on the bottom row
    cols, rows = 4, 3
    pos = [(i, 0, 1, 2) for i in range(4)]
    slider, mute, bk = (0, 2, 2, 1), (2, 2, 1, 1), (3, 2, 1, 1)
else:                # 4 columns x 3 rows: stats 2 wide x 1 tall
    cols, rows = 4, 3
    pos = [(0, 0, 2, 1), (2, 0, 2, 1), (0, 1, 2, 1), (2, 1, 2, 1)]
    slider, mute, bk = (0, 2, 2, 1), (2, 2, 1, 1), (3, 2, 1, 1)

ch = []
if 'game_fps' not in vars_:
    ch.append({'op': 'create', 'entity': 'variable', 'data': {'name': 'game_fps', 'type': 'numeric', 'value': 0}})
for w in old:
    ch.append({'op': 'delete', 'entity': 'widget', 'id': w['id']})
ch.append({'op': 'update', 'entity': 'folder', 'id': G, 'data': {'name': 'Gaming', 'profileId': PROFILE, 'parentId': HOME, 'rows': rows, 'columns': cols}})
def W(typ, p, data):
    x, y, w, h = p
    return {'op': 'create', 'entity': 'widget', 'data': {'folderId': G, 'type': typ, 'positionX': x, 'positionY': y, 'width': w, 'height': h, 'data': data}}
for (var, title, mx), p in zip(stats, pos):
    ch.append(W('HistoryGraph', p, graph(var, title, mx)))
ch.append(W('Slider', slider, {'orientation': 'horizontal', 'label': 'Volume', 'showLabel': True, 'showValue': True,
    'border': {'style': 'off'}, 'min': 0, 'max': 100, 'step': 1, 'interaction': 'absolute', 'thresholdsEnabled': False,
    'flows': [], 'customStep': False, 'valueVariable': 'system_volume_percent', 'backgroundColor': '#000000', 'color': '#3b82f6'}))
mute_flow = [{'triggerId': 'onShortPress', 'triggerType': 'onShortPress', 'children': [{
    'id': str(uuid.uuid5(uuid.NAMESPACE_URL, 'gaming-mute')), 'type': 'action', 'blockType': 'app.macro-deck.system.mute-volume',
    'label': 'Mute / Unmute', 'color': '#3b82f6', 'integrationId': 'app.macro-deck.system', 'actionId': 'mute-volume',
    'parameters': [P('device', 'dynamicChoice', 'Audio device', None, desc='Which audio device the action controls.')]}]}]
ch.append(W('ActionButton', mute, {'label': '', 'labelColor': '#9aa0aa', 'backgroundColor': '#000000', 'imageUrl': icon, 'flows': mute_flow}))
ch.append(W('ActionButton', bk, dict(back['data'])))
print(json.dumps(mcp.call('apply_changes', {'changes': ch, 'dryRun': dry}))[:1500])
