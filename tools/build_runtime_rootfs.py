#!/usr/bin/env python3
"""Build a configured runtime from verified base and snapshot package inputs.

Only fetching inputs may use the network. Configuration and smoke commands inherit
a Linux seccomp filter that denies networking, including under PRoot/QEMU.
"""
import ctypes
import errno
import gzip
import hashlib
import json
import os
import pathlib
import platform
import re
import shutil
import subprocess
import sys
import tarfile
import tempfile
import uuid

RECIPE = 'configured-rootfs-v2'
ARCH = {'arm64-v8a': 'arm64', 'x86_64': 'amd64'}
GUEST_SCRIPTS = {'usr/lib/coding-sachet/probe.py': 'guest_runtime_probe.py',
                 'usr/lib/coding-sachet/mcp/research.py': 'runtime_mcp/research.py',
                 'usr/lib/coding-sachet/mcp/browser.py': 'runtime_mcp/browser.py'}
REQUIRED_PATHS = ['usr/bin/' + name for name in ('git', 'curl', 'python3', 'rg', 'patch', 'bwrap', 'env', 'node', 'npm', 'npx')] + [
    'usr/lib/node_modules/npm/package.json', 'usr/share/doc/node/LICENSE', *GUEST_SCRIPTS,
    'etc/ssl/certs/ca-certificates.crt', 'usr/share/coding-sachet/packages.json', 'var/lib/dpkg/status']
ANDROID_SYSTEM_LIBRARIES = frozenset({
    'libaaudio.so', 'libandroid.so', 'libbinder_ndk.so', 'libcamera2ndk.so', 'libc.so',
    'libdl.so', 'libEGL.so', 'libGLESv1_CM.so', 'libGLESv2.so', 'libjnigraphics.so',
    'liblog.so', 'libm.so', 'libmediandk.so', 'libnativewindow.so', 'libneuralnetworks.so',
    'libOpenSLES.so', 'libsync.so', 'libvulkan.so', 'libz.so',
})
TARGET_ENV = {'PATH': '/usr/bin:/bin', 'HOME': '/root', 'LANG': 'C.UTF-8',
              'LC_ALL': 'C.UTF-8', 'TZ': 'UTC', 'SOURCE_DATE_EPOCH': '0',
              'DEBIAN_FRONTEND': 'noninteractive'}


def sha256(path):
    with open(path, 'rb') as source:
        return hashlib.file_digest(source, 'sha256').hexdigest()


def verify_file(path, entry):
    name = entry.get('name', pathlib.Path(path).name)
    if sha256(path) != entry['sha256']:
        raise ValueError('checksum mismatch: ' + name)
    if 'sizeBytes' in entry and pathlib.Path(path).stat().st_size != entry['sizeBytes']:
        raise ValueError('size mismatch: ' + name)


def validate_lock(lock, abi):
    if lock.get('abi') != abi or not lock.get('recipeVersion') or not lock.get('toolchain'):
        raise ValueError('package lock ABI, recipe or toolchain identity missing')
    if not re.fullmatch(r'https://snapshot\.ubuntu\.com/ubuntu/\d{8}T\d{6}Z/', lock.get('snapshot', '')):
        raise ValueError('package lock requires an immutable snapshot')
    if not re.fullmatch('[0-9a-f]{64}', lock.get('baseSha256', '')):
        raise ValueError('package lock base checksum missing')
    if not lock.get('packages'):
        raise ValueError('empty package closure')
    seen = set()
    for entry in lock['packages']:
        name = entry.get('name', '<unnamed>')
        if entry.get('architecture') not in (ARCH[abi], 'all'):
            raise ValueError('package architecture mismatch: ' + name)
        if (not re.fullmatch('[a-z0-9][a-z0-9+.-]*', name) or name in seen
                or not entry.get('version') or not entry.get('url', '').startswith(lock['snapshot'])
                or not re.fullmatch('[0-9a-f]{64}', entry.get('sha256', ''))
                or not isinstance(entry.get('sizeBytes'), int) or entry['sizeBytes'] <= 0):
            raise ValueError('incomplete or duplicate package pin: ' + name)
        seen.add(name)
    validate_node_pin(lock.get('node'), abi)
    validate_executor(lock, abi)


def validate_node_pin(pin, abi):
    arch = {'arm64-v8a': 'arm64', 'x86_64': 'x64'}[abi]
    version = pin.get('version') if isinstance(pin, dict) else None
    if (not isinstance(version, str) or not re.fullmatch(r'24\.\d+\.\d+', version)
            or pin.get('architecture') != arch
            or pin.get('url') != f'https://nodejs.org/dist/v{version}/node-v{version}-linux-{arch}.tar.xz'
            or not re.fullmatch(r'\d+\.\d+\.\d+', pin.get('npmVersion', ''))
            or not re.fullmatch('[0-9a-f]{64}', pin.get('sha256', ''))
            or type(pin.get('sizeBytes')) is not int or pin['sizeBytes'] <= 0):
        raise ValueError('incomplete or incompatible Node archive pin')


def install_node(root, archive, pin):
    verify_file(archive, pin)
    prefix = f"node-v{pin['version']}-linux-{pin['architecture']}"
    # Unpack into an empty directory so links cannot redirect writes into Ubuntu.
    with tempfile.TemporaryDirectory(dir=root.parent) as temporary:
        extract_rootfs(archive, temporary)
        source = pathlib.Path(temporary) / prefix
        if source.is_symlink() or not source.is_dir():
            raise ValueError('unexpected Node archive layout')
        for name, destination in [('bin/node', 'usr/bin/node'), ('lib/node_modules/npm', 'usr/lib/node_modules/npm'),
                                  ('LICENSE', 'usr/share/doc/node/LICENSE')]:
            path = source / name
            target = root / destination
            if path.resolve() != path or target.resolve() != target.absolute() or target.exists():
                raise ValueError('unsafe Node archive target: ' + name)
            target.parent.mkdir(parents=True, exist_ok=True)
            path.rename(target)
        for name in ('npm', 'npx'):
            (root / 'usr/bin' / name).symlink_to(f'../lib/node_modules/npm/bin/{name}-cli.js')


def install_scripts(root):
    for relative, source in GUEST_SCRIPTS.items():
        target = root / relative
        if target.resolve() != target.absolute():
            raise ValueError('unsafe guest script path: ' + relative)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(pathlib.Path(__file__).parent / source, target)
        target.chmod(0o644)


def validate_executor(lock, abi):
    """Resolve only the exact host executors declared by the package lock."""
    if lock.get('abi') != abi:
        raise ValueError('executor lock ABI mismatch')
    executor = lock.get('toolchain', {}).get('executor')
    if not isinstance(executor, dict):
        raise ValueError('locked executor identity missing')

    python_pin = executor.get('hostPython', {})
    python_path = pathlib.Path(sys.executable).resolve()
    python_version = platform.python_version()
    if python_pin.get('implementation') != platform.python_implementation():
        raise ValueError('host Python implementation does not match lock')
    if python_pin.get('version') != python_version:
        raise ValueError('host Python version does not match lock')
    if python_pin.get('policy') != 'exact-version-and-sha256' or python_pin.get('sha256') != sha256(python_path):
        raise ValueError('host Python SHA-256 or identity policy does not match lock')

    proot_pin = executor.get('proot', {})
    proot_path = shutil.which('proot')
    if not proot_path:
        raise ValueError('locked PRoot executable is unavailable')
    proot_path = str(pathlib.Path(proot_path).resolve())
    proot_version = executor_version(proot_path, 'PRoot')
    if proot_pin.get('version') != proot_version:
        raise ValueError('PRoot version does not match lock')
    if proot_pin.get('policy') != 'exact-version-and-sha256' or proot_pin.get('sha256') != sha256(proot_path):
        raise ValueError('PRoot SHA-256 or identity policy does not match lock')

    qemu_pin = executor.get('qemu', {})
    qemu_setting = os.environ.get('RUNTIME_QEMU')
    qemu_path = None
    if qemu_pin.get('policy') == 'disabled':
        if qemu_setting:
            raise ValueError('QEMU is disabled by the executor lock')
    elif qemu_pin.get('policy') == 'optional-pinned':
        if qemu_setting:
            qemu_path = shutil.which(qemu_setting) if not pathlib.Path(qemu_setting).is_absolute() else qemu_setting
            if not qemu_path or not pathlib.Path(qemu_path).is_file():
                raise ValueError('locked QEMU executable is unavailable')
            qemu_path = str(pathlib.Path(qemu_path).resolve())
            if executor_version(qemu_path, 'QEMU') != qemu_pin.get('version'):
                raise ValueError('QEMU version does not match lock')
            if qemu_pin.get('sha256') != sha256(qemu_path):
                raise ValueError('QEMU SHA-256 does not match lock')
        elif not re.fullmatch('[0-9a-f]{64}', qemu_pin.get('sha256', '')) or not qemu_pin.get('version'):
            raise ValueError('optional QEMU identity is incomplete in lock')
    else:
        raise ValueError('unsupported QEMU identity policy in lock')
    return {'proot': proot_path, 'qemu': qemu_path}


def executor_version(path, label):
    result = subprocess.run([path, '--version'], env=TARGET_ENV, check=True,
                            capture_output=True, text=True)
    output = result.stdout + '\n' + result.stderr
    match = re.search(r'(?i)version\s+(\d+(?:\.\d+)+)', output)
    if not match and label == 'PRoot':
        match = re.search(r'(?<![\d.])(\d+\.\d+\.\d+\.\d+)(?![\d.])', output)
    if not match:
        raise ValueError(label + ' version cannot be determined')
    return match.group(1)


def extract_rootfs(archive_path, destination):
    """Reject writes outside staging, allowing rooted Linux symlinks inside it."""
    destination = pathlib.Path(destination)
    destination.mkdir(parents=True, exist_ok=True)
    with tarfile.open(archive_path, 'r:*') as archive:
        for member in archive:
            name = pathlib.PurePosixPath(member.name)
            if name.is_absolute() or '..' in name.parts:
                raise ValueError('unsafe archive path: ' + member.name)
            if member.isdev() or member.isfifo():
                continue
            if member.issym() or member.islnk():
                target = pathlib.PurePosixPath(member.linkname)
                level = 0 if target.is_absolute() or member.islnk() else len(name.parent.parts)
                for part in target.parts:
                    if part == '..':
                        level -= 1
                        if level < 0:
                            raise ValueError('unsafe archive link: ' + member.name)
                    elif part not in ('/', '.'):
                        level += 1
            # tar_filter rejects writes through previously created escaping links.
            archive.extract(member, destination, filter='tar')


def archive_rootfs(root, output):
    """Stable gzip/tar bytes independent of host ownership, order and timestamps."""
    root, output = pathlib.Path(root), pathlib.Path(output)
    with output.open('wb') as raw, gzip.GzipFile(filename='', mode='wb', fileobj=raw, mtime=0) as compressed:
        with tarfile.open(fileobj=compressed, mode='w', format=tarfile.GNU_FORMAT) as archive:
            for path in sorted(root.rglob('*'), key=lambda p: p.relative_to(root).as_posix()):
                info = archive.gettarinfo(str(path), path.relative_to(root).as_posix())
                if not (info.isfile() or info.isdir() or info.issym() or info.islnk()):
                    raise ValueError('unsupported archive entry: ' + info.name)
                info.uid = info.gid = info.mtime = 0
                info.uname = info.gname = ''
                info.mode &= 0o777
                if info.isfile():
                    with path.open('rb') as source:
                        archive.addfile(info, source)
                else:
                    archive.addfile(info)
    return output


def network_syscalls(machine):
    if machine in ('aarch64', 'arm64'):
        calls = (198,) + tuple(range(200, 213)) + (242, 243, 269)
    elif machine in ('x86_64', 'amd64'):
        calls = tuple(range(41, 53)) + (54, 55, 288, 299, 307)
    else:
        raise RuntimeError('unsupported network isolation architecture: ' + machine)
    # socketpair (199/53) creates private IPC endpoints, not network access.
    # io_uring can issue socket/connect operations without the traditional calls.
    return calls + (425, 426, 427)


def deny_network():
    """Install a fail-closed seccomp filter before exec; no optional fallback."""
    machine = platform.machine()
    if machine in ('aarch64', 'arm64'):
        audit_arch = 0xc00000b7
    elif machine in ('x86_64', 'amd64'):
        audit_arch = 0xc000003e
    else:
        raise RuntimeError('unsupported network isolation architecture: ' + machine)
    calls = network_syscalls(machine)
    class Filter(ctypes.Structure):
        _fields_ = [('code', ctypes.c_ushort), ('jt', ctypes.c_ubyte),
                    ('jf', ctypes.c_ubyte), ('k', ctypes.c_uint)]
    class Program(ctypes.Structure):
        _fields_ = [('len', ctypes.c_ushort), ('filter', ctypes.POINTER(Filter))]
    instructions = [(0x20, 0, 0, 4), (0x15, 1, 0, audit_arch), (0x06, 0, 0, 0x80000000),
                    (0x20, 0, 0, 0)]
    for call in calls:
        instructions += [(0x15, 0, 1, call), (0x06, 0, 0, 0x00050000 | errno.EPERM)]
    instructions += [(0x06, 0, 0, 0x7fff0000)]
    filters = (Filter * len(instructions))(*(Filter(*i) for i in instructions))
    program = Program(len(filters), filters)
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(38, 1, 0, 0, 0) or libc.prctl(22, 2, ctypes.byref(program), 0, 0):
        raise OSError(ctypes.get_errno(), 'cannot enforce offline configuration')


def run_target(root, command, *, lock, offline=True, capture=False):
    executors = validate_executor(lock, lock['abi'])
    proot = executors['proot']
    args = [proot, '-0', '-l', '-r', str(root), '-b', '/dev', '-b', '/proc', '-w', '/']
    emulator = executors['qemu']
    if emulator:
        args += ['-q', emulator]
    args += ['/usr/bin/env', '-i', 'PATH=/usr/sbin:/usr/bin:/sbin:/bin',
             'HOME=/root', 'LANG=C.UTF-8', 'LC_ALL=C.UTF-8', 'TZ=UTC',
             'DEBIAN_FRONTEND=noninteractive', 'SOURCE_DATE_EPOCH=0', *command]
    # The target is untrusted maintainer code. Do not pass caller credentials or
    # proxy settings to PRoot itself (the guest also receives an explicit env -i).
    result = subprocess.run(args, env=TARGET_ENV, check=True, text=True,
                            stdout=subprocess.PIPE if capture else None,
                            preexec_fn=deny_network if offline else None)
    return result.stdout if capture else None


def configure_packages(root, package_paths, lock):
    """Install only provided packages and their dependencies, fully offline."""
    root = pathlib.Path(root)
    # Ubuntu base omits locale/doc files while retaining links to some of them.
    # Reinstall the locked closure without its minimal-image exclusions.
    (root / 'etc/dpkg/dpkg.cfg.d/excludes').unlink(missing_ok=True)
    apt_sandbox = root / 'tmp/runtime-offline-apt'
    sources = apt_sandbox / 'sources.list'
    source_parts = apt_sandbox / 'parts'
    source_parts.mkdir(parents=True, exist_ok=True)
    sources.touch()
    try:
        run_target(root, ['apt-get', '--yes', '--reinstall', '--no-install-recommends',
                          # PRoot/QEMU cannot change host UIDs. File acquisition
                          # uses the same emulated user as package scripts;
                          # the process-wide network filter remains enforced.
                          '-o', 'APT::Sandbox::User=root',
                          '-o', 'Dir::Etc::sourcelist=/tmp/runtime-offline-apt/sources.list',
                          '-o', 'Dir::Etc::sourceparts=/tmp/runtime-offline-apt/parts',
                          'install', *package_paths], lock=lock, offline=True)
        run_target(root, ['dpkg', '--configure', '-a'], lock=lock, offline=True)
    finally:
        shutil.rmtree(apt_sandbox, ignore_errors=True)


def fetch_package(entry, cache, filename=None):
    cache = pathlib.Path(cache)
    path = cache / (filename or entry['name'] + '.deb')
    if path.exists() and sha256(path) == entry['sha256']:
        return path
    partial = path.with_name(path.name + '.' + uuid.uuid4().hex + '.partial')
    try:
        subprocess.run(['curl', '-fL', '--proto', '=https', '--proto-redir', '=https',
                        '--retry', '2', entry['url'], '-o', str(partial)], check=True)
        verify_file(partial, entry)
        partial.replace(path)
    finally:
        partial.unlink(missing_ok=True)
    return path


def normalize(root):
    root = pathlib.Path(root).resolve()
    for relative in ('var/cache/apt/archives', 'var/lib/apt/lists', 'var/log', 'tmp', 'var/tmp',
                     'root', 'run', 'packages'):
        path = root / relative
        if path.exists():
            shutil.rmtree(path)
        path.mkdir(parents=True)
        path.chmod(0o1777 if relative in ('tmp', 'var/tmp') else 0o755)
    # Ubuntu's /var/lock points to /run/lock; keep its empty mount-point target.
    (root / 'run/lock').mkdir(mode=0o755)
    for relative in ('etc/machine-id', 'etc/resolv.conf'):
        path = root / relative
        path.unlink(missing_ok=True)
        path.write_bytes(b'')
    for relative in ('etc/apt/auth.conf', 'etc/apt/auth.conf.d', 'var/lib/systemd/random-seed',
                     'var/cache/ldconfig/aux-cache', 'var/cache/apt/pkgcache.bin',
                     'var/cache/apt/srcpkgcache.bin'):
        path = root / relative
        if path.is_dir():
            shutil.rmtree(path)
        else:
            path.unlink(missing_ok=True)
    # Bytecode records the build path/timestamps; Python generates it when needed.
    for path in root.rglob('*.pyc'):
        path.unlink()
    for path in root.rglob('__pycache__'):
        if path.is_dir():
            shutil.rmtree(path)
    # PRoot's --link2symlink stores emulated hard-link targets using absolute
    # host paths. Make those links portable before validating or archiving.
    for path in root.rglob('*'):
        if not path.is_symlink():
            continue
        target = pathlib.Path(os.readlink(path))
        if not target.is_absolute() or not target.name.startswith('.l2s.'):
            continue
        try:
            target.relative_to(root)
        except ValueError:
            continue
        if not target.exists():
            raise ValueError('broken PRoot hard-link emulation: ' + str(path.relative_to(root)))
        path.unlink()
        path.symlink_to(os.path.relpath(target, path.parent))
    # Ubuntu ships locale/doc aliases to optional files absent from its packages.
    # Preserve available data and license notices; omit only dangling aliases.
    try:
        from tools.validate_runtime import resolve_guest
    except ModuleNotFoundError:
        from validate_runtime import resolve_guest
    for directory in ('usr/share/locale', 'usr/share/doc'):
        for path in (root / directory).rglob('*'):
            if path.is_symlink() and not resolve_guest(root, path.relative_to(root)).exists():
                path.unlink()


def smoke(root, lock):
    commands = [('/bin/sh', '-ec', 'mkdir -p /tmp/runtime-git; cd /tmp/runtime-git; git init -q; git status --porcelain'),
                ('curl', '--version'), ('python3', '-c', 'import ssl,sqlite3,json; assert ssl.create_default_context().get_ca_certs()'),
                ('rg', '--version'), ('patch', '--version'), ('bwrap', '--version'),
                ('python3', '-I', '-B', '/usr/lib/coding-sachet/probe.py')]
    for command in commands:
        run_target(root, list(command), lock=lock)


def smoke_payloads(root, abi, archives, version, lock):
    arch = 'aarch64' if abi == 'arm64-v8a' else 'x86_64'
    binary_dir = pathlib.Path(root) / 'tmp/payload-smoke'
    binary_dir.mkdir(parents=True, exist_ok=True)
    try:
        for name, binary in (('codex', 'codex'), ('code-mode-host', 'codex-code-mode-host')):
            with tarfile.open(archives[name], 'r:*') as archive:
                member = archive.getmember(binary + '-' + arch + '-unknown-linux-musl')
                if not member.isfile():
                    raise ValueError('invalid executable payload: ' + name)
                with archive.extractfile(member) as source, (binary_dir / binary).open('wb') as target:
                    shutil.copyfileobj(source, target)
                (binary_dir / binary).chmod(0o755)
        output = run_target(root, ['/tmp/payload-smoke/codex', '--version'], lock=lock, capture=True)
        if output.strip() != 'codex-cli ' + version:
            raise ValueError('Codex unexpected version: ' + output.strip())
        output = run_target(root, ['/tmp/payload-smoke/codex-code-mode-host', '--help'], lock=lock, capture=True)
        if '--listen' not in output:
            raise ValueError('Code Mode host --help contract failed')
        try:
            from tools.check_codex_execution_contract import check_contract
            from tools.execution_policy_probe import run as probe_execution
        except ModuleNotFoundError:
            from check_codex_execution_contract import check_contract
            from execution_policy_probe import run as probe_execution
        schema_dir = binary_dir / 'schema'
        run_target(root, ['/tmp/payload-smoke/codex', 'app-server', 'generate-json-schema',
                          '--out', '/tmp/payload-smoke/schema'], lock=lock)
        check_contract({str(p.relative_to(schema_dir)): json.loads(p.read_text())
                        for p in schema_dir.rglob('*.json')})
        executors = validate_executor(lock, abi)
        probe_execution(binary_dir / 'codex', pathlib.Path(root),
                        pathlib.Path(root).parent / ('execution-policy-' + abi),
                        proot=executors['proot'], emulator=executors['qemu'])
    finally:
        shutil.rmtree(binary_dir)


def build_rootfs(abi, base_archive, package_lock, output_dir):
    lock = json.loads(pathlib.Path(package_lock).read_text()) if not isinstance(package_lock, dict) else package_lock
    validate_lock(lock, abi)
    if lock['recipeVersion'] != RECIPE:
        raise ValueError('unsupported rootfs recipe: ' + lock['recipeVersion'])
    verify_file(base_archive, {'name': 'base rootfs', 'sha256': lock['baseSha256']})
    output_dir = pathlib.Path(output_dir).resolve()
    output_dir.mkdir(parents=True, exist_ok=True)
    cache = output_dir / 'packages'; cache.mkdir(exist_ok=True)
    # Verify all inputs before any maintainer script executes.
    node = fetch_package(lock['node'], cache, lock['node']['url'].split('/')[-1])
    verify_file(node, lock['node'])
    packages = []
    for entry in lock['packages']:
        packages.append(fetch_package(entry, cache))
    with tempfile.TemporaryDirectory(prefix='configured-', dir=output_dir) as temporary:
        root = pathlib.Path(temporary)
        extract_rootfs(base_archive, root)
        (root / 'packages').mkdir()
        for path in packages:
            shutil.copyfile(path, root / 'packages' / path.name)
        configure_packages(root, ['/packages/' + p.name for p in packages], lock)
        audit = run_target(root, ['dpkg', '--audit'], lock=lock, capture=True)
        if audit.strip():
            raise ValueError('dpkg --audit: ' + audit)
        status = run_target(root, ['dpkg-query', '-W', '-f=${Package}\t${Version}\t${Architecture}\t${Status}\n'],
                            lock=lock, capture=True)
        actual = {}
        for line in status.splitlines():
            name, version, architecture, state = line.split('\t', 3)
            if state != 'install ok installed':
                raise ValueError('unconfigured package: ' + name)
            actual[name] = (version, architecture)
        expected = {p['name']: (p['version'], p['architecture']) for p in lock['packages']}
        if actual != expected:
            raise ValueError('configured package closure differs from lock')
        metadata = root / 'usr/share/coding-sachet/packages.json'
        metadata.parent.mkdir(parents=True, exist_ok=True)
        metadata.write_text(json.dumps(lock, sort_keys=True, indent=2) + '\n')
        install_node(root, node, lock['node'])
        install_scripts(root)
        smoke(root, lock)
        normalize(root)
        try:
            from tools.validate_runtime import validate_tree
        except ModuleNotFoundError:
            from validate_runtime import validate_tree
        validate_tree(root, abi)
        return archive_rootfs(root, output_dir / 'rootfs.bin')
