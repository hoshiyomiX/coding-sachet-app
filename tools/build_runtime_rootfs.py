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
import struct
import subprocess
import tarfile
import tempfile
import uuid

RECIPE = 'configured-rootfs-v1'
ARCH = {'arm64-v8a': 'arm64', 'x86_64': 'amd64'}
REQUIRED_PATHS = ['usr/bin/' + name for name in ('git', 'curl', 'python3', 'rg', 'patch', 'bwrap')] + [
    'etc/ssl/certs/ca-certificates.crt', 'usr/share/coding-sachet/packages.json', 'var/lib/dpkg/status']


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
        calls = tuple(range(198, 213)) + (242, 243, 269)
    elif machine in ('x86_64', 'amd64'):
        calls = tuple(range(41, 56)) + (288, 299, 307)
    else:
        raise RuntimeError('unsupported network isolation architecture: ' + machine)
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


def run_target(root, command, *, offline=True, capture=False):
    proot = shutil.which('proot')
    if not proot:
        raise RuntimeError('target execution requires PRoot (and QEMU for a foreign ABI)')
    args = [proot, '-0', '-r', str(root), '-b', '/dev', '-b', '/proc', '-w', '/']
    emulator = os.environ.get('RUNTIME_QEMU')
    if emulator:
        args += ['-q', emulator]
    args += ['/usr/bin/env', '-i', 'PATH=/usr/sbin:/usr/bin:/sbin:/bin',
             'HOME=/root', 'LANG=C.UTF-8', 'LC_ALL=C.UTF-8', 'TZ=UTC',
             'DEBIAN_FRONTEND=noninteractive', 'SOURCE_DATE_EPOCH=0', *command]
    # The target is untrusted maintainer code. Do not pass caller credentials or
    # proxy settings to PRoot itself (the guest also receives an explicit env -i).
    env = {'PATH': '/usr/bin:/bin', 'HOME': '/root', 'LANG': 'C.UTF-8',
           'LC_ALL': 'C.UTF-8', 'TZ': 'UTC', 'SOURCE_DATE_EPOCH': '0',
           'DEBIAN_FRONTEND': 'noninteractive'}
    result = subprocess.run(args, env=env, check=True, text=True,
                            stdout=subprocess.PIPE if capture else None,
                            preexec_fn=deny_network if offline else None)
    return result.stdout if capture else None


def configure_packages(root, package_paths):
    """Unpack the fully verified closure, then run maintainer configuration offline."""
    run_target(root, ['dpkg', '--unpack', *package_paths], offline=True)
    run_target(root, ['dpkg', '--configure', '-a'], offline=True)


def fetch_package(entry, cache):
    cache = pathlib.Path(cache)
    path = cache / (entry['name'] + '.deb')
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
    for relative in ('var/cache/apt/archives', 'var/lib/apt/lists', 'var/log', 'tmp', 'var/tmp',
                     'root', 'run', 'packages'):
        path = root / relative
        if path.exists():
            shutil.rmtree(path)
        path.mkdir(parents=True)
        path.chmod(0o1777 if relative in ('tmp', 'var/tmp') else 0o755)
    for relative in ('etc/machine-id', 'etc/resolv.conf'):
        path = root / relative
        path.unlink(missing_ok=True)
        path.write_bytes(b'')
    for relative in ('etc/apt/auth.conf', 'etc/apt/auth.conf.d', 'var/lib/systemd/random-seed',
                     'var/cache/ldconfig/aux-cache'):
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


def smoke(root):
    commands = [('/bin/sh', '-ec', 'mkdir -p /tmp/runtime-git; cd /tmp/runtime-git; git init -q; git status --porcelain'),
                ('curl', '--version'), ('python3', '-c', 'import ssl,sqlite3,json; assert ssl.create_default_context().get_ca_certs()'),
                ('rg', '--version'), ('patch', '--version'), ('bwrap', '--version')]
    for command in commands:
        run_target(root, list(command))


def smoke_payloads(root, abi, archives, version):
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
        output = run_target(root, ['/tmp/payload-smoke/codex', '--version'], capture=True)
        if output.strip() != 'codex-cli ' + version:
            raise ValueError('Codex unexpected version: ' + output.strip())
        output = run_target(root, ['/tmp/payload-smoke/codex-code-mode-host', '--help'], capture=True)
        if '--listen' not in output:
            raise ValueError('Code Mode host --help contract failed')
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
    packages = []
    for entry in lock['packages']:
        packages.append(fetch_package(entry, cache))
    with tempfile.TemporaryDirectory(prefix='configured-', dir=output_dir) as temporary:
        root = pathlib.Path(temporary)
        extract_rootfs(base_archive, root)
        (root / 'packages').mkdir()
        for path in packages:
            shutil.copyfile(path, root / 'packages' / path.name)
        configure_packages(root, ['/packages/' + p.name for p in packages])
        audit = run_target(root, ['dpkg', '--audit'], capture=True)
        if audit.strip():
            raise ValueError('dpkg --audit: ' + audit)
        status = run_target(root, ['dpkg-query', '-W', '-f=${Package}\t${Version}\t${Architecture}\t${Status}\n'], capture=True)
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
        smoke(root)
        normalize(root)
        try:
            from tools.validate_runtime import validate_tree
        except ModuleNotFoundError:
            from validate_runtime import validate_tree
        validate_tree(root, abi)
        return archive_rootfs(root, output_dir / 'rootfs.bin')
