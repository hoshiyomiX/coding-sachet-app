"""Offline guest smoke used during both packaging and Android staging."""
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile


def check_adapter(name, expected):
    requests = [dict(id=1, method='initialize', params=dict(protocolVersion='2025-06-18', capabilities={},
                     clientInfo=dict(name='runtime-probe', version='1'))),
                dict(method='notifications/initialized'), dict(id=2, method='tools/list')]
    data = ''.join(json.dumps(dict(jsonrpc='2.0', **request)) + '\n' for request in requests)
    path = Path(__file__).parent / 'mcp' / (name + '.py')
    result = subprocess.run([sys.executable, '-I', '-B', str(path)], input=data, text=True,
                            stdout=subprocess.PIPE, check=True, timeout=10)
    init, listing = map(json.loads, result.stdout.splitlines())
    if (init['id'] != 1 or 'tools' not in init['result']['capabilities'] or listing['id'] != 2
            or not expected <= {item['name'] for item in listing['result']['tools']}):
        raise ValueError('MCP handshake failed: ' + name)
    print(name + ' MCP ready', flush=True)


def check_node(lock):
    pin = lock['node']
    with tempfile.TemporaryDirectory(dir='/tmp') as directory:
        root = Path(directory)
        project = root / 'project'
        project.mkdir()
        env = dict(os.environ, npm_config_cache=str(root / 'cache'), npm_config_offline='true',
                   npm_config_update_notifier='false', npm_config_audit='false')

        def run(*args):
            return subprocess.check_output(args, cwd=project, env=env, text=True, timeout=20).strip()

        for name, version in [('node', 'v' + pin['version']), ('npm', pin['npmVersion']), ('npx', pin['npmVersion'])]:
            actual = run(name, '--version')
            if actual != version:
                raise ValueError(name + ' version mismatch')
            print(name, actual, flush=True)
        if run('node', '-e', 'console.log(process.platform, process.arch)') != 'linux ' + pin['architecture']:
            raise ValueError('Node platform mismatch')
        (project / 'package.json').write_text(json.dumps({'private': True, 'scripts': {'build': 'node build.mjs'}}))
        (project / 'build.mjs').write_text('import {writeFileSync} from "node:fs"; writeFileSync("result", "ok");')
        run('npm', 'run', 'build')
        if (project / 'result').read_text() != 'ok':
            raise ValueError('npm build failed')


if __name__ == '__main__':
    check_adapter('research', {'read_page', 'search_web'})
    check_adapter('browser', {'browser_' + action for action in ('open', 'snapshot', 'click', 'fill', 'wait_for', 'screenshot', 'close')})
    check_node(json.loads(Path('/usr/share/coding-sachet/packages.json').read_text()))
