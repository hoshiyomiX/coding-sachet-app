"""Measure isolated Codex capabilities against synthetic stdio MCP and Responses fixtures."""
import argparse
import hashlib
import http.server
import json
import os
from pathlib import Path
import platform
import re
import selectors
import shutil
import subprocess
import tempfile
import threading
import time
import uuid

from execution_policy_probe import guest_command


def rpc_status(reply):
    if 'error' not in reply:
        return {'status': 'ok'}
    error = reply['error']
    code = error.get('code')
    status = {-32601: 'unsupported', 401: 'authRequired'}.get(code, 'error')
    if any(s in error.get('message', '').lower() for s in ('login required', 'not authenticated', 'requires authentication')):
        status = 'authRequired'
    return {'status': status, 'code': code}


def catalog(method, fetch):
    cursor, seen = None, set()
    report = {'count': 0}
    for page in range(1, 101):
        report['pages'] = page
        reply = fetch(cursor)
        if 'error' in reply:
            report.update(rpc_status(reply))
            if report['count']:
                report.update(reason=report['status'], status='partial')
            return report
        result = reply['result']
        if method.startswith('plugin/'):
            markets = result.get('marketplaces')
            if markets is None or any('plugins' not in m for m in markets):
                return dict(report, status='error', reason='missingCatalog')
            report['count'] = sum(len(m['plugins']) for m in markets)
            if result.get('marketplaceLoadErrors'):
                report['reason'] = 'marketplaceLoadErrors'
            break
        if not isinstance(result.get('data'), list):
            report['reason'] = 'missingData'
            break
        report['count'] += len(result['data'])
        if method == 'mcpServerStatus/list':
            for server in result['data']:
                report.setdefault('servers', []).append({'auth': server.get('authStatus'),
                    'tools': len(server.get('tools') or {}), 'markerListed': 'read_marker' in (server.get('tools') or {})})
                if server.get('toolsError'):
                    report['reason'] = 'toolsError'
        cursor = result.get('nextCursor')
        if not cursor:
            break
        if cursor in seen:
            report['reason'] = 'repeatedCursor'
            break
        seen.add(cursor)
    else:
        report['reason'] = 'pageLimit'
    if 'reason' in report:
        return dict(report, status='partial' if report['count'] else 'error')
    return dict(report, status='ok' if report['count'] else 'empty')


def matches(body, call_id, marker):
    outputs = [i.get('output') for i in body.get('input', []) if isinstance(i, dict)
               and i.get('type') == 'function_call_output' and i.get('call_id') == call_id]
    if not marker or len(outputs) != 1:
        return False
    output = outputs[0]
    if isinstance(output, list) and len(output) == 2:
        header = output[0]
        if (isinstance(header, dict) and header.get('type') == 'input_text' and
                re.fullmatch(r'Wall time: [0-9.]+ seconds\nOutput:', header.get('text', ''))):
            output = output[1:]
    return output in (marker, [{'type': 'input_text', 'text': marker}])


def web_status(item):
    results = item.get('results')
    if not isinstance(results, list):
        return 'notExposed'
    return 'present' if results else 'empty'


def text_output(value):
    if isinstance(value, str):
        return value
    if isinstance(value, list):
        return ''.join(text_output(item) for item in value)
    if isinstance(value, dict):
        return text_output(value.get('text', ''))
    return ''


class Provider(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        case = self.server.case
        case['requests'] += 1
        call = self.server.call_id
        if case['requests'] == 1:
            tools = body['tools']
            case['offeredTools'] = [t.get('name', t.get('type', '')) for t in tools]
            case['webOffers'] = [t['type'] for t in tools if t['type'].startswith('web_search')]
            tool = next((t for t in tools if t['type'] == 'namespace' and t['name'] == 'mcp__fixture'
                         and any(f['name'] == 'read_marker' for f in t['tools'])), None)
            shell = next((t for t in tools if t.get('name') == 'exec_command'), None)
            if not tool or not shell:
                case['failure'] = 'requiredFixtureToolNotOffered'
                self.send_error(400)
                return
            case.update(namespace=tool['name'], tool='read_marker', toolType=tool['type'])
            self.server.shell_call_id = 'shell_' + call
            items = [
                {'type': 'function_call', 'id': 'fc_' + call, 'call_id': call,
                 'namespace': tool['name'], 'name': 'read_marker', 'arguments': '{}', 'status': 'completed'},
                {'type': 'function_call', 'id': 'fc_' + self.server.shell_call_id,
                 'call_id': self.server.shell_call_id, 'name': 'exec_command',
                 'arguments': json.dumps({'cmd': 'if [ -n "$BRAVE_API_KEY" ]; then printf BRAVE_SHELL_PRESENT; else printf BRAVE_SHELL_ABSENT; fi; if [ -n "$SACHET_API_KEY" ]; then printf PROVIDER_SHELL_PRESENT; else printf PROVIDER_SHELL_ABSENT; fi; if [ -n "$SACHET_BROWSER_SOCKET" ]; then printf SOCKET_SHELL_PRESENT; else printf SOCKET_SHELL_ABSENT; fi; if [ -n "$SACHET_BROWSER_TOKEN" ]; then printf TOKEN_SHELL_PRESENT; else printf TOKEN_SHELL_ABSENT; fi',
                                         'max_output_tokens': 100}), 'status': 'completed'}
            ]
            if case['webOffers']:
                items.insert(0, {'id': 'ws_' + call, 'type': 'web_search_call', 'status': 'completed',
                                 'action': {'type': 'search', 'query': 'synthetic sample'}})
        else:
            marker = self.server.marker
            case['matched'] = (case['requests'] == 2 and marker.exists() and
                               matches(body, call, marker.read_text()))
            shell_outputs = [i.get('output') for i in body.get('input', []) if isinstance(i, dict)
                             and i.get('type') == 'function_call_output'
                             and i.get('call_id') == self.server.shell_call_id]
            shell_text = text_output(shell_outputs)
            mcp_environment = json.loads(self.server.key_status.read_text()) if self.server.key_status.exists() else {}
            case['secretBoundary'] = {
                'mcpKeyForwarded': mcp_environment.get('brave') is True,
                'mcpProviderKeyForwarded': mcp_environment.get('provider') is True,
                'mcpBrowserSocketForwarded': mcp_environment.get('browserSocket') is True,
                'mcpBrowserTokenForwarded': mcp_environment.get('browserToken') is True,
                'shellObserved': all(label in shell_text for label in (
                    'BRAVE_SHELL_', 'PROVIDER_SHELL_', 'SOCKET_SHELL_', 'TOKEN_SHELL_')),
                'shellKeyPresent': 'BRAVE_SHELL_PRESENT' in shell_text,
                'shellProviderKeyPresent': 'PROVIDER_SHELL_PRESENT' in shell_text,
                'shellBrowserSocketPresent': 'SOCKET_SHELL_PRESENT' in shell_text,
                'shellBrowserTokenPresent': 'TOKEN_SHELL_PRESENT' in shell_text,
            }
            case['webOutputReturned'] = any(i.get('call_id') == 'ws_' + call and 'output' in i
                                            for i in body['input'] if isinstance(i, dict))
            if not case['matched'] or not case['secretBoundary']['shellObserved']:
                case['failure'] = 'nextInputMismatch' if marker.exists() else 'markerNotGenerated'
                self.send_error(400)
                return
            items = [{'id': 'msg_' + call, 'type': 'message', 'role': 'assistant', 'status': 'completed',
                      'content': [{'type': 'output_text', 'text': 'FIXTURE_COMPLETE', 'annotations': []}]}]
        response = {'id': 'resp_' + uuid.uuid4().hex, 'object': 'response', 'created_at': 1,
                    'model': body['model'], 'status': 'completed', 'output': items,
                    'usage': {'input_tokens': 10, 'output_tokens': 5, 'total_tokens': 15}}
        events = [('response.created', {'response': dict(response, status='in_progress', output=[])})]
        for index, item in enumerate(items):
            for phase in ('added', 'done'):
                events.append(('response.output_item.' + phase, {'output_index': index, 'item': item}))
        events.append(('response.completed', {'response': response}))
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()
        for seq, (kind, data) in enumerate(events):
            event = json.dumps({'type': kind, 'sequence_number': seq, **data})
            self.wfile.write(f'event: {kind}\ndata: {event}\n\n'.encode())


class Rpc:
    def __init__(self, command, env):
        self.process = subprocess.Popen(command, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                        stderr=subprocess.DEVNULL)
        self.selector = selectors.DefaultSelector()
        self.selector.register(self.process.stdout, selectors.EVENT_READ)
        self.buffer = b''
        self.seen = []

    def until(self, predicate):
        deadline = time.monotonic() + 60
        while time.monotonic() < deadline:
            if b'\n' not in self.buffer:
                if not self.selector.select(1):
                    continue
                chunk = os.read(self.process.stdout.fileno(), 65536)
                if not chunk:
                    raise RuntimeError('app-server exited')
                self.buffer += chunk
                continue
            line, self.buffer = self.buffer.split(b'\n', 1)
            message = json.loads(line)
            self.seen.append(message)
            if predicate(message):
                return message
        raise TimeoutError('app-server timeout')

    def call(self, method, params):
        identifier = uuid.uuid4().hex
        message = {'id': identifier, 'method': method, 'params': params}
        self.process.stdin.write((json.dumps(message) + '\n').encode())
        self.process.stdin.flush()
        return self.until(lambda obj: obj.get('id') == identifier)

    def turn(self, thread, text):
        start = len(self.seen)
        reply = self.call('turn/start', {'threadId': thread, 'input': [{'type': 'text', 'text': text}]})
        if 'error' in reply:
            raise RuntimeError('turn/start failed')
        turn = reply['result']['turn']['id']
        def completed(event):
            return event.get('method') == 'turn/completed' and event['params']['turn']['id'] == turn
        event = next(filter(completed, self.seen[start:]), None) or self.until(completed)
        if event['params']['turn']['status'] != 'completed':
            raise RuntimeError('turn failed')

    def close(self):
        self.process.stdin.close()
        try:
            self.process.wait(5)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
        self.selector.close()
        self.process.stdout.close()


def inspect(rpc, thread, server, methods):
    config = rpc.call('config/read', {'cwd': '/workspace', 'includeLayers': True})
    value = config.get('result', {})
    origin = value.get('origins', {}).get('web_search', {}).get('name', {})
    methods['config/read'] = dict(rpc_status(config), webSearch=value.get('config', {}).get('web_search'),
                                  origin=origin.get('type'))
    for method in ('plugin/list', 'plugin/installed', 'app/list', 'mcpServerStatus/list'):
        def fetch(cursor):
            params = {'cwds': ['/workspace']} if method.startswith('plugin/') else {'threadId': thread, 'cursor': cursor}
            return rpc.call(method, params)
        methods[method] = catalog(method, fetch)
    reply = rpc.call('mcpServer/tool/call', {'threadId': thread, 'server': 'fixture',
                                                 'tool': 'read_marker', 'arguments': {}})
    result = reply.get('result', {})
    matched = server.marker.exists() and not result.get('isError') and any(
        c.get('type') == 'text' and c.get('text') == server.marker.read_text() for c in result.get('content', []))
    methods['mcpServer/tool/call'] = dict(rpc_status(reply), matched=matched,
        syntheticKeyForwarded=(server.key_status.exists() and
            json.loads(server.key_status.read_text()).get('brave') is True))


def exercise(command, env, server, report):
    methods = report['methods']
    thread = None
    for phase in ('start', 'resume'):
        case = report[phase] = {'requests': 0, 'matched': False}
        server.case = case
        server.call_id = 'call_' + uuid.uuid4().hex
        rpc = Rpc(command + ['app-server'], env)
        try:
            init = rpc.call('initialize', {'clientInfo': {'name': 'capability_probe', 'version': '1'},
                                           'capabilities': {'experimentalApi': True}})
            methods['initialize'] = rpc_status(init)
            if 'error' in init:
                raise RuntimeError('initialize failed')
            rpc.process.stdin.write(b'{"method":"initialized"}\n')
            params = {'cwd': '/workspace', 'approvalPolicy': 'never', 'sandbox': 'danger-full-access'}
            if thread:
                params['threadId'] = thread
            result = rpc.call('thread/' + phase, params)['result']
            thread = result['thread']['id']
            if phase == 'start':
                inspect(rpc, thread, server, methods)
            server.marker.unlink(missing_ok=True)
            start = len(rpc.seen)
            try:
                rpc.turn(thread, 'Run the synthetic read_marker fixture.')
                case['completed'] = True
            except (AssertionError, TimeoutError, RuntimeError) as error:
                case.setdefault('failure', type(error).__name__)
            items = [e['params']['item'] for e in rpc.seen[start:] if e.get('method') == 'item/completed']
            case['webEvents'] = [web_status(i) for i in items if i['type'] == 'webSearch']
            case['mcpEvents'] = [i.get('status') for i in items if i['type'] == 'mcpToolCall']
        finally:
            rpc.close()


def hashes(codex):
    result = {}
    for path in (codex, codex.with_name('codex-code-mode-host')):
        with path.open('rb') as stream:
            result[path.name] = hashlib.file_digest(stream, 'sha256').hexdigest()
    return result


def run(codex, rootfs, output, fixture_python_root=None):
    codex, rootfs, output = codex.resolve(), rootfs.resolve(), output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    report = {'abi': platform.machine(), 'uid': os.getuid(), 'sha256': hashes(codex), 'methods': {},
              'scope': 'PRoot, synthetic provider only', 'nativeWebSources': 'unverified'}
    proot = shutil.which('proot')
    if not proot:
        raise RuntimeError('PRoot required')
    with tempfile.TemporaryDirectory(dir=output) as tmp, http.server.HTTPServer(('127.0.0.1', 0), Provider) as server:
        home, workspace = Path(tmp) / 'home', Path(tmp) / 'workspace'
        home.mkdir()
        workspace.mkdir()
        server.marker = home / 'marker.txt'
        server.key_status = home / 'mcp_env_status.json'
        python = '/usr/bin/python3'
        python_env = {}
        report['python'] = 'guest'
        if fixture_python_root:
            python = '/fixture/usr/bin/python3'
            python_env['LD_LIBRARY_PATH'] = f'/fixture/usr/lib/{platform.machine()}-linux-gnu'
            report['python'] = 'fixture overlay'
        shutil.copyfile(Path(__file__).parent / 'fixtures/capabilities/marker.py', home / 'marker.py')
        (home / 'config.toml').write_text(f'''model = "gpt-5.1-codex"
model_provider = "fixture"
web_search = "live"
[model_providers.fixture]
name = "Local fixture"
base_url = "http://127.0.0.1:{server.server_port}"
wire_api = "responses"
requires_openai_auth = false
env_key = "SACHET_API_KEY"
[shell_environment_policy.filters]
BRAVE_API_KEY = "exclude"
SACHET_API_KEY = "exclude"
SACHET_BROWSER_SOCKET = "exclude"
SACHET_BROWSER_TOKEN = "exclude"
[mcp_servers.fixture]
command = "{python}"
args = ["/codex-home/marker.py"]
env_vars = ["BRAVE_API_KEY"]
[mcp_servers.fixture.env]
{''.join(f'{key} = "{value}"' for key, value in python_env.items())}
''')
        env = dict(HOME='/codex-home', CODEX_HOME='/codex-home', TMPDIR='/tmp', PROOT_TMP_DIR=tmp,
                   PATH='/usr/local/bin:/usr/bin:/bin', BRAVE_API_KEY='SYNTHETIC_BRAVE_MARKER',
                   SACHET_API_KEY='SYNTHETIC_PROVIDER_MARKER',
                   SACHET_BROWSER_SOCKET='SYNTHETIC_SOCKET_MARKER',
                   SACHET_BROWSER_TOKEN='SYNTHETIC_BROWSER_MARKER')
        loader = Path(proot).parent.parent / 'libexec/proot/loader'
        if loader.exists():
            env['PROOT_LOADER'] = str(loader)
        command = guest_command(proot, rootfs, home, workspace, '/' + str(codex.relative_to(rootfs)))
        if fixture_python_root:
            command[-1:-1] = ['-b', f'{fixture_python_root.resolve()}:/fixture']
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            report['version'] = subprocess.check_output(command + ['--version'], env=env, timeout=30, text=True).strip()
            subprocess.run(command + ['app-server', 'generate-json-schema', '--out', '/workspace/schema'],
                           env=env, check=True, timeout=60)
            schema = json.loads((workspace / 'schema/ClientRequest.json').read_text())
            supported = {name for item in schema['oneOf'] for name in item['properties']['method']['enum']}
            exercise(command, env, server, report)
            for method, status in report['methods'].items():
                status['inSchema'] = method in supported
        finally:
            server.shutdown()
            report['hashesUnchanged'] = hashes(codex) == report['sha256']
            report['syntheticSecretBoundary'] = 'passed' if all(
                report.get(phase, {}).get('secretBoundary') == {
                    'mcpKeyForwarded': True, 'mcpProviderKeyForwarded': False,
                    'mcpBrowserSocketForwarded': False, 'mcpBrowserTokenForwarded': False,
                    'shellObserved': True, 'shellKeyPresent': False,
                    'shellProviderKeyPresent': False, 'shellBrowserSocketPresent': False,
                    'shellBrowserTokenPresent': False
                } for phase in ('start', 'resume')) else 'failed'
            (output / 'capabilities.json').write_text(json.dumps(report, indent=2) + '\n')
    boundary_ok = all(report[p].get('secretBoundary') == {
        'mcpKeyForwarded': True, 'mcpProviderKeyForwarded': False,
        'mcpBrowserSocketForwarded': False, 'mcpBrowserTokenForwarded': False,
        'shellObserved': True, 'shellKeyPresent': False,
        'shellProviderKeyPresent': False, 'shellBrowserSocketPresent': False,
        'shellBrowserTokenPresent': False
    } for p in ('start', 'resume'))
    if not (report['hashesUnchanged'] and report['methods']['mcpServer/tool/call']['matched'] and
            report['methods']['mcpServer/tool/call']['syntheticKeyForwarded'] and boundary_ok and
            all(report[p]['matched'] and report[p].get('completed') for p in ('start', 'resume'))):
        raise SystemExit('Capability check failed. See capabilities.json')
    print('MCP_DIRECT_START_RESUME_OK')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ('codex', 'rootfs', 'output-dir'):
        parser.add_argument('--' + flag, type=Path, required=True)
    parser.add_argument('--fixture-python-root', type=Path, help='Optional extracted guest Python packages for minimal rootfs')
    args = parser.parse_args()
    run(args.codex, args.rootfs, args.output_dir, args.fixture_python_root)
