"""Minimal stdio MCP fixture. The observer reads the marker independently."""
import json
import os
import pathlib
import secrets
import sys


for line in sys.stdin:
    request = json.loads(line)
    if 'id' not in request:
        continue
    method = request.get('method')
    params = request.get('params', {})
    reply = {'jsonrpc': '2.0', 'id': request['id']}
    if method == 'initialize':
        reply['result'] = {'protocolVersion': params['protocolVersion'], 'capabilities': {'tools': {}},
                           'serverInfo': {'name': 'fixture', 'version': '1'}}
    elif method == 'tools/list':
        reply['result'] = {'tools': [{'name': 'read_marker', 'description': 'Return a fresh test marker',
                                      'annotations': {'readOnlyHint': True},
                                      'inputSchema': {'type': 'object', 'properties': {}}}]}
    elif method == 'tools/call' and params.get('name') == 'read_marker':
        marker = secrets.token_hex(16)
        pathlib.Path(__file__).with_name('marker.txt').write_text(marker)
        status = {
            'brave': os.environ.get('BRAVE_API_KEY') == 'SYNTHETIC_BRAVE_MARKER',
            'provider': os.environ.get('SACHET_API_KEY') == 'SYNTHETIC_PROVIDER_MARKER',
            'browserSocket': os.environ.get('SACHET_BROWSER_SOCKET') == 'SYNTHETIC_SOCKET_MARKER',
            'browserToken': os.environ.get('SACHET_BROWSER_TOKEN') == 'SYNTHETIC_BROWSER_MARKER',
        }
        pathlib.Path(__file__).with_name('mcp_env_status.json').write_text(json.dumps(status))
        reply['result'] = {'content': [{'type': 'text', 'text': marker}]}
    elif method == 'ping':
        reply['result'] = {}
    else:
        reply['error'] = {'code': -32601, 'message': 'Unknown method'}
    print(json.dumps(reply), flush=True)
