#!/usr/bin/env python3
"""Credential-free Android/Termux PRoot + real Codex initialization probe."""
import json, os, pathlib, selectors, shutil, subprocess, tarfile, time
ROOT = pathlib.Path(__file__).resolve().parents[1]
WORK = ROOT / '.runtime/probe'

def prepare():
    WORK.mkdir(parents=True, exist_ok=True)
    guest = WORK / 'rootfs'
    if not (guest / 'bin/sh').exists():
        guest.mkdir(exist_ok=True)
        with tarfile.open(ROOT / '.runtime/rootfs.tar.gz') as tf:
            # Pinned vendor rootfs, Unix symlinks are needed by the guest.
            for member in tf:
                if member.isfile() or member.isdir() or member.issym() or member.islnk(): tf.extract(member, guest, filter='fully_trusted')
    binary = guest / 'usr/local/bin/codex'
    if not binary.exists():
        with tarfile.open(ROOT / '.runtime/codex.tar.gz') as tf:
            member = next(m for m in tf if m.name.endswith('codex-aarch64-unknown-linux-musl'))
            binary.parent.mkdir(parents=True, exist_ok=True)
            with tf.extractfile(member) as source, open(binary, 'wb') as target: shutil.copyfileobj(source, target)
            binary.chmod(0o755)
    home = WORK / 'codex-home'; home.mkdir(exist_ok=True)
    # Match the APK installer: the code-mode helper must live beside Codex.
    with tarfile.open(ROOT / 'app/build/generated/runtime/arm64-v8a/standalone/assets/runtime/code-mode-host.bin') as tf:
        member = next(m for m in tf if m.isfile() and m.name == 'codex-code-mode-host-aarch64-unknown-linux-musl')
        helper = guest / 'usr/local/bin/codex-code-mode-host'
        with tf.extractfile(member) as source, helper.open('wb') as target: shutil.copyfileobj(source, target)
        helper.chmod(0o755)
    project = WORK / 'workspace'; project.mkdir(exist_ok=True)
    (guest / 'codex-home').mkdir(exist_ok=True); (guest / 'workspace').mkdir(exist_ok=True)
    env = os.environ.copy(); env.update(HOME='/root', TMPDIR='/tmp', CODEX_HOME='/codex-home', PATH='/usr/local/bin:/usr/bin:/bin', RUST_LOG='error')
    prefix = pathlib.Path(shutil.which('proot')).parent.parent
    env['PROOT_LOADER'] = str(prefix/'libexec/proot/loader')
    env['PROOT_TMP_DIR'] = str(WORK)
    env.pop('LD_PRELOAD', None)
    args = [shutil.which('proot'), '--link2symlink', '-0', '-r', str(guest), '-b', '/dev', '-b', '/proc', '-b', f'{home}:/codex-home', '-b', f'{project}:/workspace', '-w', '/workspace', '/usr/local/bin/codex']
    return args, env

def main():
    args, env = prepare()
    helper = subprocess.run(args[:-1] + ['/usr/local/bin/codex-code-mode-host', '--help'], env=env,
                            capture_output=True, text=True, timeout=30)
    assert helper.returncode == 0 and '--listen' in helper.stdout, 'Code Mode host failed to execute: ' + helper.stderr[-1000:]
    print('PASS bundled Code Mode host executes under PRoot', flush=True)
    version = subprocess.run(args + ['--version'], env=env, capture_output=True, text=True, timeout=30)
    print('VERSION', version.returncode, version.stdout.strip(), flush=True)
    if version.returncode: raise RuntimeError(version.stderr[-2000:])
    proc = subprocess.Popen(args + ['app-server'], env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=open(WORK / 'stderr.log','w'), text=True, bufsize=1)
    try:
        request = {'id': '1', 'method': 'initialize', 'params': {'clientInfo': {'name': 'coding_sachet_probe', 'version': '0.1.0'}, 'capabilities': {'experimentalApi':False}}}
        proc.stdin.write(json.dumps(request)+'\n'); proc.stdin.flush()
        sel = selectors.DefaultSelector(); sel.register(proc.stdout, selectors.EVENT_READ)
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline:
            if not sel.select(1): continue
            line = proc.stdout.readline()
            if not line: raise RuntimeError('app-server exited')
            obj = json.loads(line)
            if obj.get('id') == '1':
                print('INITIALIZE', json.dumps(obj), flush=True)
                assert 'result' in obj, obj
                proc.stdin.write(json.dumps({'method':'initialized'})+'\n'); proc.stdin.flush()
                print('PASS real Codex app-server handshake under PRoot on Android', flush=True)
                return
        raise TimeoutError('initialize timed out')
    finally:
        proc.terminate()
        try: proc.wait(5)
        except subprocess.TimeoutExpired: proc.kill(); proc.wait()

if __name__ == '__main__': main()
