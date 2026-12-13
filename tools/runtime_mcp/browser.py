#!/usr/bin/env python3
"""Standalone MCP stdio adapter for the active Android preview."""
import json
import os
import socket
import sys
import threading
import time
from urllib.parse import urlsplit


TEXT = {'type': 'string', 'minLength': 1, 'maxLength': 4096}
REF = dict(TEXT, maxLength=96)
TOOLS = {}


def tool(name, description, required=(), **properties):
    name = 'browser_' + name
    TOOLS[name] = dict(name=name, description=description, inputSchema={
        'type': 'object', 'properties': properties, 'required': list(required),
        'additionalProperties': False})


tool('open', 'Open dist/ (default), session dev/ server if available, or public HTTPS. Width is in dp.',
     url=TEXT, width={'type': 'integer', 'enum': [360, 412]})
tool('snapshot', 'Read rendered page text and visible controls with document-scoped refs.')
tool('click', 'Click a visible control by ref.', ('ref',), ref=REF)
tool('fill', 'Set a text field by ref.', ('ref', 'value'), ref=REF, value=dict(TEXT, minLength=0))
tool('wait_for', 'Wait for visible text or a control label.', ('text',), text=TEXT,
     timeout_ms={'type': 'integer', 'minimum': 100, 'maximum': 20000})
tool('screenshot', 'Capture rendered viewport as a PNG image.')
tool('close', 'Close preview and delete its screenshot.')


def valid(name, args):
    if not isinstance(name, str) or name not in TOOLS or not isinstance(args, dict):
        return False
    schema = TOOLS[name]['inputSchema']
    if not set(schema['required']) <= args.keys() <= schema['properties'].keys():
        return False
    for key, value in args.items():
        rule = schema['properties'][key]
        if rule['type'] == 'integer':
            if type(value) is not int or value not in rule.get('enum', [value]):
                return False
            if not rule.get('minimum', 0) <= value <= rule.get('maximum', 20000):
                return False
        elif not isinstance(value, str) or not rule['minLength'] <= len(value) <= rule['maxLength']:
            return False
    if 'url' in args and args['url'] not in ('dist/', 'dev/'):
        try:
            url = urlsplit(args['url'])
            return url.scheme == 'https' and bool(url.hostname) and url.username is None
        except ValueError:
            return False
    return True


lock = threading.Lock()
pending = {}


def reply(ident, **fields):
    print(json.dumps(dict(jsonrpc='2.0', id=ident, **fields)), flush=True)


def result(data):
    image = data.pop('image', None)
    content = [dict(type='text', text=json.dumps(data, ensure_ascii=False))]
    if image:
        content.append(dict(type='image', mimeType='image/png', data=image))
    return dict(content=content, isError='error' in data)


def exchange(peer, name, args):
    endpoint = os.getenv('SACHET_BROWSER_SOCKET')
    token = os.getenv('SACHET_BROWSER_TOKEN')
    if not endpoint or not token:
        return {'error': 'browser_unavailable'}
    deadline = time.monotonic() + args.get('timeout_ms', 12000) / 1000 + 1
    peer.settimeout(1)
    peer.connect('\0' + endpoint)
    request = dict(name=name, token=token, arguments=args)
    peer.sendall((json.dumps(request) + '\n').encode())
    data = bytearray()
    while len(data) <= 4 * 1024 * 1024:
        remaining = deadline - time.monotonic()
        if remaining <= 0:
            raise TimeoutError
        peer.settimeout(remaining)
        chunk = peer.recv(65536)
        if not chunk:
            return {'error': 'session_closed'}
        data.extend(chunk)
        if data.endswith(b'\n'):
            response = json.loads(data)
            if isinstance(response, dict):
                return response
            break
    return {'error': 'invalid_response'}


def call(ident, peer, name, args):
    with peer:
        try:
            data = exchange(peer, name, args)
        except TimeoutError:
            data = {'error': 'timeout'}
        except (OSError, ValueError, RecursionError):
            data = {'error': 'browser_unavailable'}
        with lock:
            if pending.get(ident) is peer:
                del pending[ident]
                reply(ident, result=result(data))


def cancel(ident):
    peer = pending.pop(ident, None)
    if peer:
        try:
            peer.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        peer.close()


def handle(message):
    if not isinstance(message, dict):
        return reply(None, error=dict(code=-32600, message='Invalid request'))
    ident = message.get('id')
    method = message.get('method')
    params = message.get('params', {})
    if not isinstance(params, dict):
        return reply(ident, error=dict(code=-32602, message='Invalid params'))
    if 'id' not in message:
        if method == 'notifications/cancelled' and isinstance(params.get('requestId'), (str, int)):
            cancel(params['requestId'])
        return
    if not isinstance(ident, (str, int)):
        return reply(None, error=dict(code=-32600, message='Invalid request'))
    if method == 'initialize':
        version = params.get('protocolVersion')
        if version not in ('2024-11-05', '2025-03-26', '2025-06-18', '2025-11-25'):
            version = '2025-06-18'
        reply(ident, result=dict(protocolVersion=version, capabilities={'tools': {}},
                                 serverInfo=dict(name='sachet-browser', version='1.0')))
    elif method == 'ping':
        reply(ident, result={})
    elif method == 'tools/list':
        reply(ident, result=dict(tools=list(TOOLS.values())))
    elif method == 'tools/call':
        name, args = params.get('name'), params.get('arguments', {})
        if not valid(name, args):
            return reply(ident, result=result({'error': 'invalid_arguments'}))
        if len(pending) >= 4 or ident in pending:
            return reply(ident, result=result({'error': 'browser_busy'}))
        peer = pending[ident] = socket.socket(socket.AF_UNIX)
        threading.Thread(target=call, args=(ident, peer, name, args)).start()
    else:
        reply(ident, error=dict(code=-32601, message='Method not found'))


if __name__ == '__main__':
    for line in sys.stdin.buffer:
        with lock:
            try:
                handle(json.loads(line))
            except (ValueError, RecursionError):
                reply(None, error=dict(code=-32700, message='Parse error'))
