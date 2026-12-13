#!/usr/bin/env python3
"""Prepare one pinned ABI runtime; does not build an APK or use credentials."""
import argparse, hashlib, io, json, os, pathlib, shutil, subprocess, tarfile, urllib.request
import tempfile
ROOT = pathlib.Path(__file__).resolve().parents[1]
CACHE = ROOT / '.runtime'

def bundle_id(manifest):
    identity = {'abi': manifest['abi'], 'recipeVersion': manifest['recipeVersion'],
                'resources': {item['name']: item['sha256'] for item in manifest['resources']},
                'nativeLibraries': {item['name']: item['sha256'] for item in manifest['nativeLibraries']}}
    return hashlib.sha256(json.dumps(identity, sort_keys=True, separators=(',', ':')).encode()).hexdigest()

def resource_manifest(abi, recipe, resources, native, required_paths):
    arch = 'aarch64' if abi == 'arm64-v8a' else 'x86_64'
    manifest = {'schemaVersion': 2, 'abi': abi, 'recipeVersion': recipe,
                'codexBinary': f'codex-{arch}-unknown-linux-musl',
                'resources': [{'name': name, 'sha256': digest(path), 'sizeBytes': path.stat().st_size,
                               'expandedBytes': expanded} for name, (path, expanded) in resources.items()],
                'nativeLibraries': [{'name': name, 'sha256': digest(path)} for name, path in native.items()],
                'requiredPaths': required_paths}
    manifest['bundleId'] = bundle_id(manifest)
    for entry in manifest['resources']:
        entry['url'] = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                        + manifest['bundleId'] + '-' + abi + '/' + entry['name'])
    return manifest

def expanded_size(path):
    with tarfile.open(path, 'r:*') as archive:
        return sum(member.size for member in archive if member.isfile())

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

def publish_prepared(root, abi, assets, native, manifest):
    """Publish validated ABI inputs; flavors consume separate generated trees."""
    try:
        from tools.validate_runtime import validate_v2
    except ModuleNotFoundError:
        from validate_runtime import validate_v2
    root = pathlib.Path(root)
    validate_v2(root, abi, assets, native, manifest)
    parent = root / 'app/build/generated/runtime'; parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=abi + '-stage-', dir=parent) as temporary:
        stage = pathlib.Path(temporary) / abi
        shared = stage / 'shared/assets/runtime'; shared.mkdir(parents=True)
        payloads = stage / 'standalone/assets/runtime'; payloads.mkdir(parents=True)
        text = json.dumps(manifest, indent=2) + '\n'
        (shared / 'manifest.json').write_text(text)
        (stage / 'verified-bundle.json').write_text(text)
        if (assets / 'notices').exists(): shutil.copytree(assets / 'notices', shared / 'notices')
        for entry in manifest['resources']:
            shutil.copyfile(assets / entry['name'], payloads / entry['name'])
        libraries = stage / 'shared/jniLibs' / abi; libraries.mkdir(parents=True)
        for entry in manifest['nativeLibraries']:
            shutil.copy2(native / entry['name'], libraries / entry['name'])
        destination = parent / abi
        previous = pathlib.Path(temporary) / 'previous'
        if destination.exists(): destination.rename(previous)
        try:
            stage.rename(destination)
        except BaseException:
            if previous.exists(): previous.rename(destination)
            raise
    return destination

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--abi', choices=('arm64-v8a', 'x86_64'), default='arm64-v8a')
    parser.add_argument('--verify-reproducible', action='store_true', help='build twice and require identical rootfs digests')
    args = parser.parse_args()
    abi = args.abi
    CACHE.mkdir(exist_ok=True)
    lockfile = 'runtime-lock.json' if abi == 'arm64-v8a' else 'runtime-lock-x86_64.json'
    lock = json.loads((ROOT / lockfile).read_text())
    paths = {k: download(k, v, abi) for k, v in lock.items()}
    try:
        from tools.build_runtime_rootfs import build_rootfs, RECIPE, REQUIRED_PATHS
    except ModuleNotFoundError:
        from build_runtime_rootfs import build_rootfs, RECIPE, REQUIRED_PATHS
    tools_lock = ROOT / ('runtime-tools-lock.json' if abi == 'arm64-v8a' else 'runtime-tools-lock-x86_64.json')
    tools_lock_data = json.loads(tools_lock.read_text())
    output = CACHE / abi / 'configured'
    base_archive = paths['rootfs']
    paths['rootfs'] = build_rootfs(abi, base_archive, tools_lock, output)
    if args.verify_reproducible:
        first = digest(paths['rootfs'])
        paths['rootfs'] = build_rootfs(abi, base_archive, tools_lock, output)
        if digest(paths['rootfs']) != first:
            raise RuntimeError('configured rootfs is not reproducible')
    # Execute pinned Codex/helper against the configured guest before publishing
    # local APK inputs. No resource is marked ready on smoke failure.
    try:
        from tools.build_runtime_rootfs import extract_rootfs, smoke_payloads, run_target
    except ModuleNotFoundError:
        from build_runtime_rootfs import extract_rootfs, smoke_payloads, run_target
    import tempfile
    with tempfile.TemporaryDirectory(prefix='payload-smoke-', dir=output) as temporary:
        guest = pathlib.Path(temporary)
        extract_rootfs(paths['rootfs'], guest)
        run_target(guest, ['python3', '-I', '-B', '/usr/lib/coding-sachet/probe.py'], lock=tools_lock_data)
        smoke_payloads(guest, abi, paths, '0.174.0', tools_lock_data)
    assets = output / 'inputs/assets/runtime'; assets.mkdir(parents=True, exist_ok=True)
    # AAPT treats .gz assets specially. Opaque names preserve the exact pinned bytes.
    for old in ('rootfs.tar.gz', 'codex.tar.gz'):
        (assets / old).unlink(missing_ok=True)
    native = output / 'inputs/jniLibs' / abi; native.mkdir(parents=True, exist_ok=True)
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
    resources = {name + '.bin': (assets / (name + '.bin'), expanded_size(paths[name]))
                 for name in ('rootfs', 'codex', 'code-mode-host')}
    manifest = resource_manifest(abi, RECIPE, resources, {name: native / name for name in wanted.values()}, REQUIRED_PATHS)
    (assets / 'manifest.json').write_text(json.dumps(manifest, indent=2) + '\n')
    publish_prepared(ROOT, abi, assets, native, manifest)
    try:
        from tools.validate_runtime import validate
    except ModuleNotFoundError:
        from validate_runtime import validate
    validate(ROOT, abi, 'standalone')
    validate(ROOT, abi, 'minimal')
    print('READY: app/build/generated/runtime/' + abi)

if __name__ == '__main__': main()
