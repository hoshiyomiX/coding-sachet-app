#!/usr/bin/env python3
"""Native Codex lifecycle/revert acceptance with isolated storage and local SSE.

Requires an already extracted Linux rootfs; never downloads runtime or uses a key.
"""
import argparse
import http.server
import io
import json
import os
import pathlib
import selectors
import shutil
import subprocess
import threading
import time
import uuid
from stream_probe import Fixture


class Rpc:
    def __init__(self, args, env, stderr):
        self.process = subprocess.Popen(args, env=env, stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, stderr=stderr, bufsize=0)
        self.selector = selectors.DefaultSelector()
        self.selector.register(self.process.stdout, selectors.EVENT_READ)
        self.buffer = b''
        self.number = 0
        self.seen = []

    def until(self, predicate):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            if b'\n' not in self.buffer:
                if not self.selector.select(1):
                    continue
                chunk = os.read(self.process.stdout.fileno(), 65536)
                if not chunk:
                    raise RuntimeError('app-server exited')
                self.buffer += chunk
                if len(self.buffer) > 2 * 1024 * 1024:
                    raise RuntimeError('RPC frame exceeds probe budget')
            while b'\n' in self.buffer:
                line, self.buffer = self.buffer.split(b'\n', 1)
                obj = json.loads(line)
                self.seen.append(obj)
                if predicate(obj):
                    return obj
        raise TimeoutError('native RPC/event timeout')

    def call(self, method, params):
        self.number += 1
        request_id = str(self.number)
        self.process.stdin.write((json.dumps({'id': request_id, 'method': method,
                                             'params': params}) + '\n').encode())
        self.process.stdin.flush()
        obj = self.until(lambda item: item.get('id') == request_id)
        if 'error' in obj:
            raise RuntimeError(f'{method}: {obj["error"]}')
        return obj['result']

    def initialize(self):
        info = self.call('initialize', {'clientInfo': {'name': 'sachet_chat_probe', 'version': '0.1'},
                                       'capabilities': {'experimentalApi': True}})
        self.process.stdin.write(b'{"method":"initialized"}\n')
        self.process.stdin.flush()
        return info

    def turn(self, thread, text):
        start = len(self.seen)
        result = self.call('turn/start', {'threadId': thread, 'input': [
            {'type': 'text', 'text': text, 'text_elements': []}]})
        turn_id = result['turn']['id']
        matches = lambda obj: (obj.get('method') == 'turn/completed' and
                               obj.get('params', {}).get('turn', {}).get('id') == turn_id)
        completed = next((obj for obj in self.seen[start:] if matches(obj)), None)
        if completed is None:
            completed = self.until(matches)
        assert completed['params']['turn']['status'] == 'completed', completed
        return turn_id

    def turns(self, thread):
        result = self.call('thread/turns/list', {'threadId': thread, 'limit': 100,
                                               'sortDirection': 'asc', 'itemsView': 'notLoaded'})
        assert result.get('nextCursor') is None
        return [turn['id'] for turn in result['data']]

    def close(self):
        self.process.terminate()
        try:
            self.process.wait(5)
        except subprocess.TimeoutExpired:
            self.process.kill()
            self.process.wait()
        self.selector.close()
        self.process.stdin.close()
        self.process.stdout.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rootfs', type=pathlib.Path, required=True)
    parser.add_argument('--work', type=pathlib.Path, default=pathlib.Path('.runtime/chat-management-probe'))
    parser.add_argument('--model-optional', action='store_true', help='Omit model in config and thread/start; use the native default')
    options = parser.parse_args()
    rootfs = options.rootfs.resolve()
    assert (rootfs / 'usr/local/bin/codex').is_file(), 'Codex rootfs missing'
    work = options.work.resolve() / uuid.uuid4().hex
    home = work / 'home'
    project = work / 'workspace'
    home.mkdir(parents=True)
    project.mkdir()
    marker = project / 'workspace-marker.txt'
    marker.write_text('workspace remains current')
    received = []

    class CaptureFixture(Fixture):
        def do_POST(self):
            body = self.rfile.read(int(self.headers['Content-Length']))
            received.append(json.loads(body))
            self.rfile = io.BytesIO(body)
            super().do_POST()

    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), CaptureFixture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    model_config = '' if options.model_optional else 'model = "gpt-5.1-codex"\n'
    (home / 'config.toml').write_text(model_config + f'''model_provider = "fixture"
[model_providers.fixture]
name = "Local fixture"
base_url = "http://127.0.0.1:{server.server_port}"
env_key = "SACHET_FIXTURE_KEY"
wire_api = "responses"
requires_openai_auth = false
''')
    proot = shutil.which('proot')
    assert proot, 'Android PRoot executable missing'
    env = os.environ.copy()
    env.update(CODEX_HOME='/codex-home', TMPDIR='/tmp', PATH='/usr/local/bin:/usr/bin:/bin',
               SACHET_FIXTURE_KEY='not-a-real-credential', PROOT_TMP_DIR=str(work),
               PROOT_LOADER=str(pathlib.Path(proot).parent.parent / 'libexec/proot/loader'))
    env.pop('LD_PRELOAD', None)
    args = [proot, '--link2symlink', '-0', '-r', str(rootfs), '-b', '/dev', '-b', '/proc',
            '-b', f'{home}:/codex-home', '-b', f'{project}:/workspace', '-w', '/workspace',
            '/usr/local/bin/codex', 'app-server']
    rpc = None
    record = {}
    try:
        with (work / 'stderr.log').open('w') as stderr:
            rpc = Rpc(args, env, stderr)
            record['runtime'] = rpc.initialize()['userAgent']
            model_metadata = rpc.call('model/list', {'limit': 100})
            assert isinstance(model_metadata.get('data'), list)
            mode_metadata = rpc.call('collaborationMode/list', {})
            assert isinstance(mode_metadata.get('data'), list)
            start_params = {'cwd': '/workspace', 'sandbox': 'read-only', 'approvalPolicy': 'never'}
            if not options.model_optional:
                start_params['model'] = 'gpt-5.1-codex'
            started = rpc.call('thread/start', start_params)
            thread = started['thread']['id']
            record['model_optional'] = options.model_optional
            record['native_default_model'] = started.get('model')
            first = rpc.turn(thread, 'SACHET_FIRST_PROMPT')
            second = rpc.turn(thread, 'SACHET_REMOVED_PROMPT')
            assert rpc.turns(thread) == [first, second]
            rpc.close()
            rpc = Rpc(args, env, stderr)
            rpc.initialize()
            # Engine lifecycle actions run on a new connection, with durable history unloaded.
            assert rpc.turns(thread) == [first, second]
            resumed = rpc.call('thread/resume', {'threadId': thread, 'cwd': '/workspace',
                                                 'sandbox': 'read-only', 'approvalPolicy': 'never'})
            assert resumed['thread']['id'] == thread
            result = rpc.call('thread/revert', {'threadId': thread, 'beforeTurnId': second})
            assert result['thread']['id'] == thread
            assert result['thread']['turns'] == []
            assert rpc.turns(thread) == [first]
            assert marker.read_text() == 'workspace remains current'
            rpc.call('thread/resume', {'threadId': thread, 'cwd': '/workspace',
                                       'sandbox': 'read-only', 'approvalPolicy': 'never'})
            replacement = rpc.turn(thread, 'SACHET_EDITED_PROMPT')
            assert replacement != second
            assert rpc.turns(thread) == [first, replacement]
            payload = json.dumps(received[-1].get('input', []))
            assert 'SACHET_EDITED_PROMPT' in payload
            assert 'SACHET_REMOVED_PROMPT' not in payload, 'removed prompt leaked into resend context'
            # Recover the accepted replacement from durable native history on a fresh process.
            rpc.close()
            rpc = Rpc(args, env, stderr)
            rpc.initialize()
            assert rpc.turns(thread) == [first, replacement]
            recovered = rpc.call('thread/turns/list', {'threadId': thread, 'limit': 1,
                                                     'sortDirection': 'desc', 'itemsView': 'full'})['data']
            assert len(recovered) == 1 and recovered[0]['id'] == replacement
            assert recovered[0]['status'] == 'completed' and recovered[0]['itemsView'] == 'full'
            user = [item for item in recovered[0]['items'] if item['type'] == 'userMessage']
            assert len(user) == 1
            assert all(part['type'] == 'text' for part in user[0]['content'])
            assert ''.join(part['text'] for part in user[0]['content']) == 'SACHET_EDITED_PROMPT'
            assert any(item['type'] == 'agentMessage' and item['text'] for item in recovered[0]['items'])
            assert len(received) == 3, 'recovery issued an unexpected provider request'
            rpc.call('thread/name/set', {'threadId': thread, 'name': 'Sachet lifecycle acceptance'})
            found = rpc.call('thread/list', {'searchTerm': 'Sachet lifecycle acceptance', 'archived': False, 'limit': 100})
            assert thread in [item['id'] for item in found['data']]
            rpc.call('thread/archive', {'threadId': thread})
            archived = rpc.call('thread/list', {'searchTerm': 'Sachet lifecycle acceptance', 'archived': True, 'limit': 100})
            assert thread in [item['id'] for item in archived['data']]
            restored = rpc.call('thread/unarchive', {'threadId': thread})
            assert restored['thread']['id'] == thread
            rpc.call('thread/delete', {'threadId': thread})
            remaining = rpc.call('thread/list', {'searchTerm': 'Sachet lifecycle acceptance', 'archived': False, 'limit': 100})
            assert thread not in [item['id'] for item in remaining['data']]
            assert marker.read_text() == 'workspace remains current'
            record.update(revert_same_thread=True, resend_context_excludes_removed_prompt=True,
                          resend_recovery_after_restart=True, native_lifecycle=True,
                          workspace_preserved=True, responses_requests=len(received))
            (work / 'result.json').write_text(json.dumps(record, indent=2))
            print('PASS', json.dumps(record))
            print('Evidence:', work / 'result.json')
    finally:
        if rpc is not None:
            rpc.close()
        server.shutdown()
        server.server_close()


if __name__ == '__main__':
    main()
