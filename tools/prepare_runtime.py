#!/usr/bin/env python3
"""Prepare one pinned ABI runtime; does not build an APK or use credentials."""
import argparse, hashlib, io, json, os, pathlib, shutil, subprocess, tarfile, urllib.request
ROOT = pathlib.Path(__file__).resolve().parents[1]
CACHE = ROOT / '.runtime'

def digest(path):
    with open(path, 'rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()

def download(name, entry, abi):
    cache = CACHE if abi == 'arm64-v8a' else CACHE / abi
    cache.mkdir(parents=True, exist_ok=True)
    path = cache / (name + ('.deb' if entry['url'].endswith('.deb') else '.tar.gz'))
    if not path.exists() or digest(path) != entry['sha256']:
        partial = path.with_suffix('.partial')
        subprocess.run(['curl', '-fL', '--retry', '2', '--connect-timeout', '20', '--max-time', '600', entry['url'], '-o', str(partial)], check=True)
        if digest(partial) != entry['sha256']:
            partial.unlink(); raise RuntimeError('SHA256 mismatch: ' + name)
        partial.replace(path)
    print('VERIFIED', name, digest(path), flush=True)
    return path

def deb_data(path):
    # .deb is an ar archive. Read member bytes without depending on host dpkg.
    with open(path, 'rb') as f:
        assert f.read(8) == b'!<arch>\n'
        while header := f.read(60):
            size = int(header[48:58]); name = header[:16].decode().strip().rstrip('/')
            data = f.read(size)
            if size % 2: f.read(1)
            if name.startswith('data.tar'): return tarfile.open(fileobj=io.BytesIO(data), mode='r:*')
    raise RuntimeError('No data archive')

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--abi', choices=('arm64-v8a', 'x86_64'), default='arm64-v8a')
    abi = parser.parse_args().abi
    CACHE.mkdir(exist_ok=True)
    lockfile = 'runtime-lock.json' if abi == 'arm64-v8a' else 'runtime-lock-x86_64.json'
    lock = json.loads((ROOT / lockfile).read_text())
    paths = {k: download(k, v, abi) for k, v in lock.items()}
    assets = ROOT / 'app/src/main/assets/runtime'; assets.mkdir(parents=True, exist_ok=True)
    # AAPT treats .gz assets specially. Opaque names preserve the exact pinned bytes.
    for old in ('rootfs.tar.gz', 'codex.tar.gz'):
        (assets / old).unlink(missing_ok=True)
    native = ROOT / 'app/src/main/jniLibs' / abi; native.mkdir(parents=True, exist_ok=True)
    notices = assets / 'notices'; notices.mkdir(exist_ok=True)
    arch = 'aarch64' if abi == 'arm64-v8a' else 'x86_64'
    outputs = {'_abi': abi, '_codexBinary': f'codex-{arch}-unknown-linux-musl'}
    for name in ('rootfs', 'codex', 'code-mode-host'):
        target = assets / (name + '.bin'); shutil.copyfile(paths[name], target)
        outputs[target.name] = digest(target)
    wanted = {'bin/proot':'libproot.so', 'libexec/proot/loader':'libproot-loader.so', 'lib/libtalloc.so.2.5.0':'libtalloc.so', 'lib/libandroid-shmem.so':'libandroid-shmem.so'}
    for name in ('proot', 'talloc', 'shmem'):
        with deb_data(paths[name]) as archive:
            for member in archive:
                if member.isfile() and ('/share/doc/' in member.name) and member.name.endswith(('/copyright', '/LICENSE')):
                    with archive.extractfile(member) as source:
                        (notices / (name + '-' + pathlib.Path(member.name).name + '.txt')).write_bytes(source.read())
                for suffix, output in wanted.items():
                    if member.name.endswith('/' + suffix) and member.isfile():
                        target = native / output
                        with archive.extractfile(member) as source, open(target, 'wb') as dest: shutil.copyfileobj(source, dest)
                        target.chmod(0o755); outputs[output] = digest(target)
    for output in wanted.values():
        if not (native / output).is_file(): raise RuntimeError('Missing native library: ' + output)
    (assets / 'manifest.json').write_text(json.dumps(outputs, indent=2))
    print('READY: assets/runtime and jniLibs/' + abi)

if __name__ == '__main__': main()
