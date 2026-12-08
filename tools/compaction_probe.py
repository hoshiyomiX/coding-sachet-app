#!/usr/bin/env python3
"""Isolated real native manual/automatic compaction; no production credentials."""
import argparse
import http.server
import json
import os
import pathlib
import shutil
import threading
import uuid
from chat_management_probe import Rpc
from stream_probe import Fixture


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--rootfs', type=pathlib.Path, required=True)
    parser.add_argument('--work', type=pathlib.Path, default=pathlib.Path('.runtime/compaction-probe'))
    options = parser.parse_args()
    work = options.work.resolve() / uuid.uuid4().hex
    home, project = work / 'home', work / 'workspace'
    home.mkdir(parents=True); project.mkdir()
    marker = project / 'marker.txt'; marker.write_text('unchanged')
    requests = []

    class Capture(Fixture):
        def do_POST(self):
            requests.append(self.path)
            super().do_POST()

    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Capture)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    # Deliberately low only in this isolated fixture; production config stays native-default.
    (home / 'config.toml').write_text(f'''model = "gpt-5.1-codex"
model_provider = "fixture"
model_auto_compact_token_limit = 1024
[model_providers.fixture]
name = "Fixture"
base_url = "http://127.0.0.1:{server.server_port}"
env_key = "SACHET_FIXTURE_KEY"
wire_api = "responses"
requires_openai_auth = false
''')
    proot = pathlib.Path(shutil.which('proot'))
    env = os.environ.copy(); env.pop('LD_PRELOAD', None)
    env.update(CODEX_HOME='/codex-home', TMPDIR='/tmp', PATH='/usr/local/bin:/usr/bin:/bin',
               SACHET_FIXTURE_KEY='fixture-only', PROOT_TMP_DIR=str(work),
               PROOT_LOADER=str(proot.parent.parent / 'libexec/proot/loader'))
    args = [str(proot), '--link2symlink', '-0', '-r', str(options.rootfs.resolve()), '-b', '/dev', '-b', '/proc',
            '-b', f'{home}:/codex-home', '-b', f'{project}:/workspace', '-w', '/workspace', '/usr/local/bin/codex', 'app-server']
    rpc = None
    try:
        with (work / 'stderr.log').open('w') as stderr:
            rpc = Rpc(args, env, stderr); runtime = rpc.initialize()['userAgent']
            thread = rpc.call('thread/start', {'cwd': '/workspace', 'sandbox': 'read-only', 'approvalPolicy': 'never'})['thread']['id']
            rpc.turn(thread, 'VISIBLE_FIRST ' + 'fixture text ' * 700)
            start = len(rpc.seen)
            rpc.call('thread/compact/start', {'threadId': thread})
            completed = rpc.until(lambda event: event.get('method') == 'turn/completed')
            assert completed['params']['turn']['status'] == 'completed', completed
            manual = rpc.seen[start:]
            assert any(event.get('method') == 'item/completed' and event.get('params', {}).get('item', {}).get('type') == 'contextCompaction' for event in manual)
            start = len(rpc.seen)
            rpc.turn(thread, 'VISIBLE_SECOND ' + 'more fixture text ' * 700)
            automatic = rpc.seen[start:]
            assert any(event.get('method') == 'item/completed' and event.get('params', {}).get('item', {}).get('type') == 'contextCompaction' for event in automatic), 'native auto-compaction not observed'
            turns = rpc.call('thread/turns/list', {'threadId': thread, 'sortDirection': 'asc', 'limit': 100, 'itemsView': 'full'})['data']
            assert marker.read_text() == 'unchanged'
            record = dict(runtime=runtime, same_thread=True, workspace_preserved=True,
                          manual_compaction=True, automatic_compaction=True,
                          requests=requests, turns=[{'id': turn['id'], 'status': turn['status'],
                              'items': [item['type'] for item in turn['items']]} for turn in turns])
            (work / 'events.json').write_text(json.dumps(rpc.seen, indent=2))
            (work / 'result.json').write_text(json.dumps(record, indent=2))
            print('PASS', json.dumps(record)); print('Evidence:', work / 'result.json')
    finally:
        if rpc: rpc.close()
        server.shutdown(); server.server_close()


if __name__ == '__main__':
    main()
