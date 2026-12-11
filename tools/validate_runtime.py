#!/usr/bin/env python3
"""Validate prepared APK inputs without downloading or changing runtime assets."""
import argparse
import hashlib
import json
import pathlib
import re
import struct
import tarfile
import tempfile

def resolve_guest(root, relative):
    """Resolve rooted links within the guest instead of the host filesystem."""
    pending = list(pathlib.PurePosixPath('/' + str(relative).lstrip('/')).parts[1:])
    parts = []
    links = 0
    while pending:
        part = pending.pop(0)
        if part in ('', '.'):
            continue
        if part == '..':
            if not parts:
                raise ValueError('path escapes root: ' + str(relative))
            parts.pop(); continue
        path = root.joinpath(*parts, part)
        if path.is_symlink():
            links += 1
            if links > 40:
                raise ValueError('symlink loop: ' + str(relative))
            target = pathlib.PurePosixPath(path.readlink())
            if target.is_absolute():
                parts = []
                pending = list(target.parts[1:]) + pending
            else:
                pending = list(target.parts) + pending
        else:
            parts.append(part)
    return root.joinpath(*parts)


def elf_dependencies(path, machine):
    with path.open('rb') as source:
        header = source.read(64)
        if not header.startswith(b'\x7fELF'):
            return None
        if len(header) != 64 or header[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', header, 18)[0] != machine:
            raise ValueError(str(path) + ': wrong ELF ABI')
        offset = struct.unpack_from('<Q', header, 32)[0]
        size, count = struct.unpack_from('<HH', header, 54)
        if count and size != 56:
            raise ValueError(str(path) + ': invalid ELF program headers')
        segments = []
        for index in range(count):
            source.seek(offset + index * size)
            data = source.read(56)
            if len(data) != 56:
                raise ValueError(str(path) + ': truncated ELF')
            segments.append(struct.unpack('<IIQQQQQQ', data))
        interpreter, needed = None, []
        dynamic = []
        for kind, flags, file_offset, address, physical, length, memory, alignment in segments:
            if kind == 3:
                source.seek(file_offset)
                interpreter = source.read(length).rstrip(b'\0').decode()
            elif kind == 2:
                source.seek(file_offset)
                for _ in range(length // 16):
                    entry = source.read(16)
                    if len(entry) != 16:
                        raise ValueError(str(path) + ': truncated ELF dynamic table')
                    tag, value = struct.unpack('<QQ', entry)
                    if tag == 0:
                        break
                    dynamic.append((tag, value))
        string_address = next((value for tag, value in dynamic if tag == 5), None)
        if string_address is not None:
            string_offset = next((s[2] + string_address - s[3] for s in segments
                                  if s[0] == 1 and s[3] <= string_address < s[3] + s[5]), None)
            if string_offset is None:
                raise ValueError(str(path) + ': invalid ELF string table')
            for tag, value in dynamic:
                if tag == 1:
                    source.seek(string_offset + value)
                    needed.append(source.read(4096).split(b'\0', 1)[0].decode())
        return interpreter, needed


def validate_tree(root, abi, required_paths=None):
    root = pathlib.Path(root)
    try:
        from tools.build_runtime_rootfs import REQUIRED_PATHS
    except ModuleNotFoundError:
        from build_runtime_rootfs import REQUIRED_PATHS
    for relative in required_paths or REQUIRED_PATHS:
        path = resolve_guest(root, relative)
        if not path.is_file() or not path.stat().st_size:
            raise ValueError('missing or empty component: ' + relative)
        if relative.startswith('usr/bin/'):
            if not path.stat().st_mode & 0o111:
                raise ValueError(relative + ': tool is not executable')
            if elf_dependencies(path, ARCH[abi][1]) is None:
                raise ValueError(relative + ': expected executable ELF')
    package_manifest = json.loads((root / 'usr/share/coding-sachet/packages.json').read_text())
    pins = {entry['name']: (entry['version'], entry['architecture']) for entry in package_manifest['packages']}
    if not pins:
        raise ValueError('empty configured package manifest')
    installed = {}
    for paragraph in (root / 'var/lib/dpkg/status').read_text().split('\n\n'):
        fields = dict(line.split(': ', 1) for line in paragraph.splitlines() if ': ' in line and not line.startswith(' '))
        if 'Package' not in fields:
            continue
        if fields.get('Status') != 'install ok installed':
            raise ValueError(fields['Package'] + ': package not configured')
        installed[fields['Package']] = (fields['Version'], fields['Architecture'])
    if installed != pins:
        raise ValueError('configured package manifest differs from dpkg status')
    python = [p for p in (root / 'usr/lib').glob('python3.*') if p.is_dir()]
    for name in ('ssl.py', 'json/__init__.py', 'sqlite3/__init__.py'):
        if not any((p / name).is_file() for p in python):
            raise ValueError('python3 missing stdlib: ' + name)
    for name in ('_ssl', '_sqlite3'):
        if not any(list((p / 'lib-dynload').glob(name + '.*.so')) for p in python):
            raise ValueError('python3 missing extension: ' + name)
    files = []
    for path in root.rglob('*'):
        if path.is_symlink():
            if not resolve_guest(root, path.relative_to(root)).exists():
                raise ValueError('broken symlink component: ' + str(path.relative_to(root)))
        elif path.is_file():
            files.append(path)
    for path in files:
        dependencies = elf_dependencies(path, ARCH[abi][1])
        if dependencies is None:
            continue
        interpreter, needed = dependencies
        if interpreter and not resolve_guest(root, interpreter).is_file():
            raise ValueError(str(path.relative_to(root)) + ': missing interpreter ' + interpreter)
        for name in needed:
            # Restrict search to loader library locations, not arbitrary matching filenames.
            library = None
            for parent in ('usr/lib', 'lib', 'usr/lib/' + ARCH[abi][0] + '-linux-gnu',
                           'lib/' + ARCH[abi][0] + '-linux-gnu'):
                resolved = resolve_guest(root, parent + '/' + name)
                if resolved.is_file():
                    library = resolved
                    break
            if library is None:
                raise ValueError(str(path.relative_to(root)) + ': missing dependency ' + name)
            if elf_dependencies(library, ARCH[abi][1]) is None:
                raise ValueError(str(path.relative_to(root)) + ': dependency is not an ELF shared library: ' + name)


def validate_v2(root, abi, assets, native, manifest):
    try:
        from tools.prepare_runtime import bundle_id, expanded_size
        from tools.build_runtime_rootfs import extract_rootfs, REQUIRED_PATHS
    except ModuleNotFoundError:
        from prepare_runtime import bundle_id, expanded_size
        from build_runtime_rootfs import extract_rootfs, REQUIRED_PATHS
    arch, machine = ARCH[abi]
    if manifest['abi'] != abi or manifest['codexBinary'] != f'codex-{arch}-unknown-linux-musl':
        raise ValueError('manifest ABI or Codex binary does not match runtimeAbi')
    if manifest['bundleId'] != bundle_id(manifest):
        raise ValueError('bundleId mismatch')
    if set(manifest['requiredPaths']) != set(REQUIRED_PATHS):
        raise ValueError('manifest requiredPaths incomplete')
    resources, libraries = manifest['resources'], manifest['nativeLibraries']
    if len(resources) != 3 or {r['name'] for r in resources} != {'rootfs.bin', 'codex.bin', 'code-mode-host.bin'}:
        raise ValueError('manifest resources incomplete')
    if len(libraries) != len(NATIVE) or {r['name'] for r in libraries} != set(NATIVE):
        raise ValueError('manifest nativeLibraries incomplete')
    for entry in resources + libraries:
        name = entry['name']
        path = (native if name in NATIVE else assets) / name
        if not re.fullmatch('[0-9a-f]{64}', entry['sha256']):
            raise ValueError('invalid SHA256: ' + name)
        if not path.is_file() or not path.stat().st_size:
            raise ValueError('missing or empty runtime input: ' + name)
        with path.open('rb') as source:
            if hashlib.file_digest(source, 'sha256').hexdigest() != entry['sha256']:
                raise ValueError('checksum mismatch: ' + name)
        if name in NATIVE:
            try:
                dependencies = elf_dependencies(path, machine)
            except ValueError:
                raise ValueError('wrong native ELF ABI: ' + name) from None
            if dependencies is None:
                raise ValueError('wrong native ELF ABI: ' + name)
        else:
            expected_url = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                            + manifest['bundleId'] + '-' + abi + '/' + name)
            if entry['url'] != expected_url:
                raise ValueError('unexpected resource URL: ' + name)
            if path.stat().st_size != entry['sizeBytes'] or expanded_size(path) != entry['expandedBytes']:
                raise ValueError('resource size mismatch: ' + name)
    with tempfile.TemporaryDirectory(prefix='validate-runtime-') as temporary:
        tree = pathlib.Path(temporary)
        extract_rootfs(assets / 'rootfs.bin', tree)
        validate_tree(tree, abi, manifest['requiredPaths'])

NATIVE = ('libproot.so', 'libproot-loader.so', 'libtalloc.so', 'libandroid-shmem.so')
ARCH = {'arm64-v8a': ('aarch64', 183), 'x86_64': ('x86_64', 62)}


def validate(root, abi):
    root = pathlib.Path(root)
    arch, machine = ARCH[abi]
    assets = root / 'app/src/main/assets/runtime'
    native = root / 'app/src/main/jniLibs' / abi
    manifest = json.loads((assets / 'manifest.json').read_text())
    if manifest.get('schemaVersion') == 2:
        validate_v2(root, abi, assets, native, manifest)
        return
    required = {'_abi', '_codexBinary', 'rootfs.bin', 'codex.bin', 'code-mode-host.bin', *NATIVE}
    if set(manifest) != required:
        raise ValueError('manifest must contain exactly the ABI, Codex binary and seven payload checksums')
    if manifest['_abi'] != abi or manifest['_codexBinary'] != f'codex-{arch}-unknown-linux-musl':
        raise ValueError('manifest ABI or Codex binary does not match runtimeAbi')
    lock = json.loads((root / ('runtime-lock.json' if abi == 'arm64-v8a' else 'runtime-lock-x86_64.json')).read_text())
    for name in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin', *NATIVE):
        expected = manifest[name]
        if not isinstance(expected, str) or not re.fullmatch('[0-9a-f]{64}', expected):
            raise ValueError('invalid SHA256: ' + name)
        path = (native if name in NATIVE else assets) / name
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError('missing or empty runtime input: ' + str(path))
        with path.open('rb') as source:
            header = source.read(20)
            source.seek(0)
            actual = hashlib.file_digest(source, 'sha256').hexdigest()
        if actual != expected:
            raise ValueError('checksum mismatch: ' + name)
        if name in NATIVE:
            if len(header) < 20 or header[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', header, 18)[0] != machine:
                raise ValueError('wrong native ELF ABI: ' + name)
        elif expected != lock[name.removesuffix('.bin')]['sha256']:
            raise ValueError('archive differs from pinned runtime lock: ' + name)
    for name in ('rootfs.tar.gz', 'codex.tar.gz'):
        if (assets / name).exists():
            raise ValueError('obsolete compressed asset: ' + name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1])
    parser.add_argument('--abi', choices=ARCH, required=True)
    args = parser.parse_args()
    try:
        validate(args.root, args.abi)
    except (OSError, ValueError, KeyError, TypeError, tarfile.TarError) as error:
        parser.exit(1, f'Runtime assets invalid: {error}\nRun python3 tools/prepare_runtime.py --abi {args.abi} before building an APK.\n')
    print('PASS prepared runtime asset contract: ' + args.abi)


if __name__ == '__main__':
    main()
