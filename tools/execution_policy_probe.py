#!/usr/bin/env python3
"""Exercise never/full-access with official Codex and a local credential-free provider."""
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


class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
        completed = getattr(self.server, 'text_only', False) or any(x.get('type') == 'function_call_output' for x in body.get('input', []) if isinstance(x, dict))
        if completed:
            item = {'id': 'msg_policy', 'type': 'message', 'role': 'assistant', 'status': 'completed',
                    'content': [{'type': 'output_text', 'text': 'POLICY_OK', 'annotations': []}]}
        else:
            call = uuid.uuid4().hex
            item = {'id': 'fc_' + call, 'call_id': 'call_' + call, 'type': 'function_call',
                    'name': 'exec_command', 'status': 'completed', 'arguments': json.dumps({
                        'cmd': "grep POLICY_INPUT input.txt && printf POLICY_OK > policy-marker.txt && printf POLICY_SHELL_OK",
                        'max_output_tokens': 200})}
        response = {'id': 'resp_' + uuid.uuid4().hex, 'object': 'response', 'created_at': 1,
                    'model': body.get('model'), 'status': 'completed', 'output': [item],
                    'usage': {'input_tokens': 10, 'output_tokens': 5, 'total_tokens': 15}}
        self.send_response(200)
        self.send_header('Content-Type', 'text/event-stream')
        self.end_headers()
        events = [('response.created', {'response': {**response, 'status': 'in_progress', 'output': []}}),
                  ('response.output_item.added', {'output_index': 0, 'item': item}),
                  ('response.output_item.done', {'output_index': 0, 'item': item}),
                  ('response.completed', {'response': response})]
        for seq, (kind, data) in enumerate(events):
            self.wfile.write(('event: ' + kind + '\ndata: ' + json.dumps({'type': kind, 'sequence_number': seq, **data}) + '\n\n').encode())
            self.wfile.flush()
        self.close_connection = True


def validate_execution(events):
    commands = [event.get('params', {}).get('item', {}) for event in events
                if event.get('method') == 'item/completed'
                and event.get('params', {}).get('item', {}).get('type') == 'commandExecution']
    assert commands, 'No completed shell execution'
    for item in commands:
        assert item.get('status') == 'completed' and item.get('exitCode') == 0, 'Fixture shell failed'
    output = ''.join(item.get('aggregatedOutput', '') for item in commands)
    assert 'POLICY_INPUT' in output and 'POLICY_SHELL_OK' in output, 'Fixture shell output missing'


def guest_command(proot, rootfs, home, workspace, codex, emulator=None):
    command = [str(proot), '--link2symlink', '-0', '-r', str(rootfs), '-b', '/dev', '-b', '/proc',
               '-b', f'{home}:/codex-home', '-b', f'{workspace}:/workspace', '-w', '/workspace']
    if emulator:
        command += ['-q', str(emulator)]
    return command + [codex]


def run(codex, rootfs, output, *, proot=None, emulator=None):
    codex, rootfs, output = codex.resolve(), rootfs.resolve(), output.resolve()
    helper = codex.with_name('codex-code-mode-host')
    digests = {str(p): hashlib.sha256(p.read_bytes()).hexdigest() for p in (codex, helper)}
    guest_codex = '/' + str(codex.relative_to(rootfs))
    output.mkdir(parents=True, exist_ok=True)
    work = output / ('session-' + uuid.uuid4().hex)
    home, workspace = work / 'home', work / 'workspace'
    home.mkdir(parents=True)
    workspace.mkdir()
    (workspace / 'input.txt').write_text('POLICY_INPUT\n')
    proot = proot or shutil.which('proot')
    if not proot:
        raise RuntimeError('Android PRoot is required')
    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Fixture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    (home / 'config.toml').write_text(f'''model = "gpt-5.1-codex"
model_provider = "fixture"
approval_policy = "never"
sandbox_mode = "danger-full-access"
[model_providers.fixture]
name = "Local execution policy fixture"
base_url = "http://127.0.0.1:{server.server_port}"
env_key = "SACHET_FIXTURE_KEY"
wire_api = "responses"
requires_openai_auth = false
''')
    env = dict(os.environ, HOME='/root', TMPDIR='/tmp', CODEX_HOME='/codex-home',
               PATH='/usr/local/bin:/usr/bin:/bin', SACHET_FIXTURE_KEY='local-fixture-only',
               PROOT_TMP_DIR=str(work), RUST_LOG='error')
    env.pop('LD_PRELOAD', None)
    loader = pathlib.Path(proot).parent.parent / 'libexec/proot/loader'
    if loader.is_file():
        env['PROOT_LOADER'] = str(loader)
    command = guest_command(proot, rootfs, home, workspace, guest_codex, emulator)
    events, buffer = [], b''
    with (output / 'stderr.log').open('w') as errors:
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
                    if 'id' in obj and 'method' in obj:
                        raise AssertionError('Unexpected interactive request: ' + obj['method'])
                    if predicate(obj):
                        return obj
                if selector.select(1):
                    chunk = os.read(process.stdout.fileno(), 65536)
                    if not chunk:
                        raise RuntimeError('Codex exited; inspect stderr.log')
                    buffer += chunk
            raise TimeoutError('Codex policy probe timed out')
        def rpc(identifier, method, params):
            send(identifier, method, params)
            obj = until(lambda o: o.get('id') == identifier)
            if 'error' in obj:
                raise RuntimeError(obj['error'])
            return obj['result']
        try:
            rpc('init', 'initialize', {'clientInfo': {'name': 'execution_policy_probe', 'version': '1'}, 'capabilities': {'experimentalApi': False}})
            send(None, 'initialized', {})
            for legacy in (False, True):
                thread = rpc('thread', 'thread/start', {'cwd': '/workspace', 'model': 'gpt-5.1-codex',
                    'approvalPolicy': 'on-request' if legacy else 'never', 'sandbox': 'read-only' if legacy else 'danger-full-access'})['thread']['id']
                if legacy:
                    server.text_only = True
                    rpc('seed', 'turn/start', {'threadId': thread,
                        'input': [{'type': 'text', 'text': 'Save this legacy thread.', 'text_elements': []}]})
                    seeded = until(lambda o: o.get('method') == 'turn/completed')
                    assert seeded['params']['turn']['status'] == 'completed', seeded
                    server.text_only = False
                    rpc('resume', 'thread/resume', {'threadId': thread, 'cwd': '/workspace', 'approvalPolicy': 'never', 'sandbox': 'danger-full-access'})
                marker = workspace / 'policy-marker.txt'
                marker.unlink(missing_ok=True)
                start = len(events)
                rpc('turn', 'turn/start', {'threadId': thread, 'approvalPolicy': 'never', 'sandboxPolicy': {'type': 'dangerFullAccess'},
                    'input': [{'type': 'text', 'text': 'Execute the fixture command.', 'text_elements': []}]})
                terminal = until(lambda o: o.get('method') == 'turn/completed')
                assert terminal['params']['turn']['status'] == 'completed', terminal
                validate_execution(events[start:])
                assert marker.read_text() == 'POLICY_OK'
            assert digests == {p: hashlib.sha256(pathlib.Path(p).read_bytes()).hexdigest() for p in digests}, 'Runtime executable changed'
            (output / 'result.json').write_text(json.dumps({'status': 'passed', 'hostPrivilege': 'app UID (Termux)',
                'newThread': True, 'legacyResume': True, 'interactiveRequests': 0, 'sha256': digests}, indent=2))
            print('EXECUTION_POLICY_OK new+legacy-resume never/full-access; runtime hashes unchanged')
        finally:
            process.kill()
            process.wait(timeout=10)
            selector.close()
            server.shutdown()
            (output / 'events.json').write_text(json.dumps(events, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--codex', type=pathlib.Path, required=True)
    parser.add_argument('--rootfs', type=pathlib.Path, required=True)
    parser.add_argument('--output-dir', type=pathlib.Path, required=True)
    args = parser.parse_args()
    run(args.codex, args.rootfs, args.output_dir)
