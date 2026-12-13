"""Verify Codex tool results at the native and provider-request boundaries."""
import re
import argparse
import hashlib
import http.server
import json
import os
import pathlib
import selectors
import shutil
import subprocess
import threading
import time
import uuid
from execution_policy_probe import guest_command


def validate_tool_round_trip(events, provider_requests, expected_text, expected_exit):
    items = [e.get('params', {}).get('item', {}) for e in events if e.get('method') == 'item/completed']
    commands = [i for i in items if i.get('type') == 'commandExecution']
    assert len(commands) == 1, 'Expected exactly one command completion'
    command = commands[0]
    assert 'aggregatedOutput' in command, 'Native stdout field absent'
    assert (command['aggregatedOutput'] or '') == expected_text, 'Native stdout absent or mismatched'
    assert command.get('exitCode') == expected_exit, 'Native exit mismatched'
    outputs = [i for r in provider_requests for i in r.get('input', [])
               if isinstance(i, dict) and i.get('type') == 'function_call_output'
               and i.get('call_id') == command.get('id')]
    assert outputs, 'No matching result in subsequent provider input'
    output = outputs[-1].get('output')
    assert isinstance(output, str), 'Unsupported result envelope'
    match = re.search(r'Process exited with code (\d+)\n(?:[^\n]*\n)*?Output:\n([\s\S]*)', output)
    assert match, 'Result envelope has no explicit stdout'
    assert int(match[1]) == expected_exit and match[2] == expected_text, 'Provider result mismatched'
    return {'stdout': expected_text, 'commandSucceeded': expected_exit == 0, 'callId': command['id']}


class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        self.server.requests.append(body)
        returned = any(i.get('type') == 'function_call_output' for i in body.get('input', []) if isinstance(i, dict))
        if returned:
            # Gate the final fixture response on the actual provider boundary.
            native = [{'method': 'item/completed', 'params': {'item': {
                'type': 'commandExecution', 'id': 'call_control',
                'aggregatedOutput': self.server.expected_text, 'exitCode': self.server.expected_exit}}}]
            try:
                validate_tool_round_trip(native, [body], self.server.expected_text, self.server.expected_exit)
            except AssertionError as error:
                self.server.validation_error = str(error)
                self.send_error(400, 'Tool result validation failed')
                return
            item = {'id': 'msg_control', 'type': 'message', 'role': 'assistant', 'status': 'completed',
                    'content': [{'type': 'output_text', 'text': 'FIXTURE_COMPLETE', 'annotations': []}]}
        else:
            item = {'id': 'fc_control', 'call_id': 'call_control', 'type': 'function_call',
                    'name': 'exec_command', 'status': 'completed',
                    'arguments': json.dumps({'cmd': self.server.command, 'max_output_tokens': 200})}
        response = {'id': 'resp_' + uuid.uuid4().hex, 'object': 'response', 'created_at': 1,
                    'model': body.get('model'), 'status': 'completed', 'output': [item],
                    'usage': {'input_tokens': 10, 'output_tokens': 5, 'total_tokens': 15}}
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()
        for seq, (kind, data) in enumerate([
            ('response.created', {'response': {**response, 'status': 'in_progress', 'output': []}}),
            ('response.output_item.added', {'output_index': 0, 'item': item}),
            ('response.output_item.done', {'output_index': 0, 'item': item}),
            ('response.completed', {'response': response})]):
            self.wfile.write(('event: ' + kind + '\ndata: ' + json.dumps({'type': kind, 'sequence_number': seq, **data}) + '\n\n').encode())
            self.wfile.flush()
        self.close_connection = True


def run(codex, rootfs, output):
    codex, rootfs, output = codex.resolve(), rootfs.resolve(), output.resolve()
    helper = codex.with_name('codex-code-mode-host')
    hashes = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in (codex, helper)}
    output.mkdir(parents=True, exist_ok=True)
    results = []
    for name, cmd, text, code in [('text', 'printf TOOL_RESULT_MARKER', 'TOOL_RESULT_MARKER', 0),
                                  ('empty', 'true', '', 0),
                                  ('failure', 'printf TOOL_FAILURE_MARKER; exit 7', 'TOOL_FAILURE_MARKER', 7)]:
        work = output / name
        home, workspace = work / 'home', work / 'workspace'
        home.mkdir(parents=True, exist_ok=True)
        workspace.mkdir(exist_ok=True)
        server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Fixture)
        server.command, server.requests = cmd, []
        server.expected_text, server.expected_exit = text, code
        threading.Thread(target=server.serve_forever, daemon=True).start()
        (home / 'config.toml').write_text(f'''model = "gpt-5.1-codex"
model_provider = "fixture"
approval_policy = "never"
sandbox_mode = "danger-full-access"
[model_providers.fixture]
name = "Local result fixture"
base_url = "http://127.0.0.1:{server.server_port}"
env_key = "SACHET_FIXTURE_KEY"
wire_api = "responses"
requires_openai_auth = false
''')
        proot = shutil.which('proot')
        assert proot, 'PRoot required'
        env = dict(os.environ, HOME='/root', TMPDIR='/tmp', CODEX_HOME='/codex-home',
                   PATH='/usr/local/bin:/usr/bin:/bin', SACHET_FIXTURE_KEY='local-fixture-only',
                   PROOT_TMP_DIR=str(work), RUST_LOG='error')
        env.pop('LD_PRELOAD', None)
        loader = pathlib.Path(proot).parent.parent / 'libexec/proot/loader'
        if loader.exists():
            env['PROOT_LOADER'] = str(loader)
        command = guest_command(proot, rootfs, home, workspace, '/' + str(codex.relative_to(rootfs)))
        events, buffer = [], b''
        with (work / 'stderr.log').open('w') as errors:
            process = subprocess.Popen(command + ['app-server'], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=errors)
            selector = selectors.DefaultSelector()
            selector.register(process.stdout, selectors.EVENT_READ)
            def send(identifier, method, params):
                obj = {'method': method, 'params': params}
                if identifier is not None:
                    obj['id'] = identifier
                process.stdin.write((json.dumps(obj) + '\n').encode())
                process.stdin.flush()
            def until(predicate):
                nonlocal buffer
                deadline = time.monotonic() + 90
                while time.monotonic() < deadline:
                    while b'\n' in buffer:
                        line, buffer = buffer.split(b'\n', 1)
                        obj = json.loads(line)
                        events.append(obj)
                        assert not ('id' in obj and 'method' in obj), 'Unexpected client request'
                        if predicate(obj):
                            return obj
                    if selector.select(1):
                        chunk = os.read(process.stdout.fileno(), 65536)
                        assert chunk, 'Codex exited'
                        buffer += chunk
                raise TimeoutError('Result probe timed out')
            def rpc(identifier, method, params):
                send(identifier, method, params)
                reply = until(lambda o: o.get('id') == identifier)
                assert 'error' not in reply, reply
                return reply['result']
            try:
                rpc('init', 'initialize', {'clientInfo': {'name': 'tool_result_probe', 'version': '1'}, 'capabilities': {'experimentalApi': False}})
                send(None, 'initialized', {})
                thread = rpc('thread', 'thread/start', {'cwd': '/workspace', 'model': 'gpt-5.1-codex', 'approvalPolicy': 'never', 'sandbox': 'danger-full-access'})['thread']['id']
                rpc('turn', 'turn/start', {'threadId': thread, 'input': [{'type': 'text', 'text': 'Execute fixture command.', 'text_elements': []}]})
                until(lambda o: o.get('method') == 'turn/completed')
                results.append({'case': name, **validate_tool_round_trip(events, server.requests, text, code)})
            finally:
                process.kill()
                process.wait(timeout=10)
                selector.close()
                server.shutdown()
                server.server_close()
                (work / 'events.json').write_text(json.dumps(events, indent=2))
                (work / 'provider-requests.json').write_text(json.dumps(server.requests, indent=2))
    assert hashes == {p: hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest() for p in hashes}
    (output / 'result.json').write_text(json.dumps({'scope': 'Termux UID; command control only', 'cases': results, 'sha256': hashes}, indent=2))
    print('TOOL_RESULT_ROUND_TRIP_OK text/empty/nonzero; Termux UID only')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for flag in ('codex', 'rootfs', 'output-dir'):
        parser.add_argument('--' + flag, type=pathlib.Path, required=True)
    args = parser.parse_args()
    run(args.codex, args.rootfs, args.output_dir)
