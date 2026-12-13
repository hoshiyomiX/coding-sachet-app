#!/usr/bin/env python3
"""Validate prepared APK inputs without downloading or changing runtime assets."""
import argparse
import hashlib
import json
import pathlib
import re
import ssl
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


def elf_dependencies(path, machine, *, executable=False, search_paths=None):
    with path.open('rb') as source:
        header = source.read(64)
        if not header.startswith(b'\x7fELF'):
            return None
        if len(header) != 64 or header[:6] != b'\x7fELF\x02\x01':
            raise ValueError(str(path) + ': wrong ELF ABI')
        file_size = source.seek(0, 2)
        elf_type, elf_machine, version = struct.unpack_from('<HHI', header, 16)
        entry_point, offset = struct.unpack_from('<QQ', header, 24)
        elf_header_size, size, count = struct.unpack_from('<HHH', header, 52)
        if elf_machine != machine:
            raise ValueError(str(path) + ': wrong ELF ABI')
        if elf_type not in (2, 3) or version != 1 or elf_header_size != 64:
            raise ValueError(str(path) + ': invalid ELF type, version, or header size')
        if not count or size != 56 or offset < 64 or offset + size * count > file_size or count > 4096:
            raise ValueError(str(path) + ': invalid ELF program header table')
        segments = []
        for index in range(count):
            source.seek(offset + index * size)
            data = source.read(56)
            if len(data) != 56:
                raise ValueError(str(path) + ': truncated ELF')
            segment = struct.unpack('<IIQQQQQQ', data)
            kind, flags, file_offset, address, physical, length, memory, alignment = segment
            if kind in (1, 2, 3) and (file_offset > file_size or length > file_size - file_offset):
                raise ValueError(str(path) + ': ELF segment exceeds file bounds')
            if kind == 1 and (memory < length or memory == 0):
                raise ValueError(str(path) + ': invalid ELF load segment')
            segments.append(segment)
        loads = [segment for segment in segments if segment[0] == 1]
        executable_loads = [segment for segment in loads if segment[1] & 1]
        if not loads:
            raise ValueError(str(path) + ': ELF has no loadable program segments')
        def entry_in_segment(segment, file_backed):
            end = segment[3] + (segment[5] if file_backed else segment[6])
            return segment[3] <= entry_point < end

        if executable and (not executable_loads or not entry_point or not any(
                entry_in_segment(segment, file_backed=True) for segment in executable_loads)):
            raise ValueError(str(path) + ': ELF executable entry is not in an executable load segment')
        if entry_point and not any(entry_in_segment(segment, file_backed=False)
                                   for segment in executable_loads):
            raise ValueError(str(path) + ': ELF entry point is outside executable load segments')
        interpreter, needed = None, []
        dynamic = []
        for kind, flags, file_offset, address, physical, length, memory, alignment in segments:
            if kind == 3:
                if interpreter is not None or length < 2 or length > 4096:
                    raise ValueError(str(path) + ': invalid ELF interpreter segment')
                source.seek(file_offset)
                raw_interpreter = source.read(length)
                if len(raw_interpreter) != length or not raw_interpreter.endswith(b'\0') or b'\0' in raw_interpreter[:-1]:
                    raise ValueError(str(path) + ': invalid ELF interpreter string')
                interpreter = raw_interpreter[:-1].decode()
            elif kind == 2:
                if not length or length % 16:
                    raise ValueError(str(path) + ': invalid ELF dynamic table')
                source.seek(file_offset)
                terminated = False
                for _ in range(length // 16):
                    entry = source.read(16)
                    if len(entry) != 16:
                        raise ValueError(str(path) + ': truncated ELF dynamic table')
                    tag, value = struct.unpack('<QQ', entry)
                    if tag == 0:
                        terminated = True
                        break
                    dynamic.append((tag, value))
                if not terminated:
                    raise ValueError(str(path) + ': unterminated ELF dynamic table')
        if any(tag in (1, 15, 29) for tag, _ in dynamic):
            string_address = next((value for tag, value in dynamic if tag == 5), None)
            string_size = next((value for tag, value in dynamic if tag == 10), None)
            if string_address is None or string_size is None or string_size <= 0:
                raise ValueError(str(path) + ': ELF dependencies have no valid string table')
            string_offset = next((s[2] + string_address - s[3] for s in loads
                                  if s[3] <= string_address < s[3] + s[5]
                                  and string_size <= s[5] - (string_address - s[3])), None)
            if string_offset is None:
                raise ValueError(str(path) + ': invalid ELF string table')
            for tag, value in dynamic:
                if tag in (1, 15, 29):
                    if value >= string_size:
                        raise ValueError(str(path) + ': invalid ELF dependency string offset')
                    source.seek(string_offset + value)
                    name = source.read(min(4096, string_size - value)).split(b'\0', 1)[0].decode()
                    if not name:
                        raise ValueError(str(path) + ': empty ELF dependency name')
                    if tag == 1:
                        needed.append(name)
                    elif search_paths is not None and (tag == 29 or not any(t == 29 for t, _ in dynamic)):
                        search_paths.extend(name.split(':'))
        return interpreter, needed


def validate_tree(root, abi, required_paths=None):
    root = pathlib.Path(root)
    try:
        from tools.build_runtime_rootfs import REQUIRED_PATHS, RECIPE, GUEST_SCRIPTS, validate_node_pin
    except ModuleNotFoundError:
        from build_runtime_rootfs import REQUIRED_PATHS, RECIPE, GUEST_SCRIPTS, validate_node_pin
    for relative in required_paths or REQUIRED_PATHS:
        path = resolve_guest(root, relative)
        if not path.is_file() or not path.stat().st_size:
            raise ValueError('missing or empty component: ' + relative)
        if relative in GUEST_SCRIPTS:
            try:
                compile(path.read_bytes(), relative, 'exec')
            except SyntaxError as error:
                raise ValueError('invalid guest script: ' + relative) from error
        if relative.startswith('usr/bin/'):
            if not path.stat().st_mode & 0o111:
                raise ValueError(relative + ': tool is not executable')
            if relative in ('usr/bin/npm', 'usr/bin/npx'):
                name = relative.split('/')[-1]
                target = f'lib/node_modules/npm/bin/{name}-cli.js'
                link = root / relative
                script = path.read_bytes()
                marker = b"require('../lib/cli.js')(process)" if name == 'npm' else b"process.argv.splice(2, 0, 'exec')"
                if (not link.is_symlink() or str(link.readlink()) != '../' + target
                        or path != root / 'usr' / target or not script.startswith(b'#!/usr/bin/env node\n')
                        or b"require('../lib/cli.js')" not in script or marker not in script):
                    raise ValueError('invalid npm entrypoint: ' + relative)
                continue
            if elf_dependencies(path, ARCH[abi][1], executable=True) is None:
                raise ValueError(relative + ': expected executable ELF')
    ca_bundle = resolve_guest(root, 'etc/ssl/certs/ca-certificates.crt')
    try:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        context.load_verify_locations(cafile=str(ca_bundle))
        if not context.get_ca_certs():
            raise ValueError('ca-certificates bundle contains no parseable certificates')
    except (OSError, ssl.SSLError) as error:
        raise ValueError('ca-certificates bundle cannot be parsed: ' + str(error)) from None
    package_manifest = json.loads((root / 'usr/share/coding-sachet/packages.json').read_text())
    if package_manifest.get('recipeVersion') != RECIPE:
        raise ValueError('unexpected configured rootfs recipe')
    validate_node_pin(package_manifest.get('node'), abi)
    npm = json.loads(resolve_guest(root, 'usr/lib/node_modules/npm/package.json').read_text())
    if npm.get('name') != 'npm' or npm.get('version') != package_manifest['node']['npmVersion']:
        raise ValueError('npm version mismatch')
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
        search_paths = []
        dependencies = elf_dependencies(path, ARCH[abi][1], search_paths=search_paths)
        if dependencies is None:
            continue
        interpreter, needed = dependencies
        if interpreter and not resolve_guest(root, interpreter).is_file():
            raise ValueError(str(path.relative_to(root)) + ': missing interpreter ' + interpreter)
        for name in needed:
            # Restrict search to loader library locations, not arbitrary matching filenames.
            library = None
            origin = '/' + path.parent.relative_to(root).as_posix()
            parents = []
            for entry in search_paths:
                expanded = entry.replace('${ORIGIN}', origin).replace('$ORIGIN', origin)
                if expanded.startswith('/') and '$' not in expanded:
                    parents.append(expanded)
            parents += ['usr/lib', 'lib', 'usr/lib/' + ARCH[abi][0] + '-linux-gnu',
                        'lib/' + ARCH[abi][0] + '-linux-gnu']
            for parent in parents:
                resolved = resolve_guest(root, parent + '/' + name)
                if resolved.is_file():
                    library = resolved
                    break
            if library is None:
                raise ValueError(str(path.relative_to(root)) + ': missing dependency ' + name)
            if elf_dependencies(library, ARCH[abi][1]) is None:
                raise ValueError(str(path.relative_to(root)) + ': dependency is not an ELF shared library: ' + name)


def validate_v2(root, abi, assets, native, manifest, distribution='standalone'):
    try:
        from tools.prepare_runtime import bundle_id, expanded_size
        from tools.build_runtime_rootfs import extract_rootfs, REQUIRED_PATHS, ANDROID_SYSTEM_LIBRARIES, RECIPE
    except ModuleNotFoundError:
        from prepare_runtime import bundle_id, expanded_size
        from build_runtime_rootfs import extract_rootfs, REQUIRED_PATHS, ANDROID_SYSTEM_LIBRARIES, RECIPE
    arch, machine = ARCH[abi]
    if manifest.get('schemaVersion') != 2:
        raise ValueError('runtime schemaVersion must be 2')
    if manifest.get('recipeVersion') != RECIPE:
        raise ValueError('unsupported runtime recipe')
    if distribution not in ('standalone', 'minimal'):
        raise ValueError('unknown runtime distribution')
    if manifest['abi'] != abi or manifest['codexBinary'] != f'codex-{arch}-unknown-linux-musl':
        raise ValueError('manifest ABI or Codex binary does not match runtimeAbi')
    if manifest['bundleId'] != bundle_id(manifest):
        raise ValueError('bundleId mismatch')
    if sorted(manifest['requiredPaths']) != sorted(REQUIRED_PATHS):
        raise ValueError('manifest requiredPaths incomplete')
    resources, libraries = manifest['resources'], manifest['nativeLibraries']
    native_names = {entry['name'] for entry in libraries}
    native_dependencies = {}
    if len(resources) != 3 or {r['name'] for r in resources} != {'rootfs.bin', 'codex.bin', 'code-mode-host.bin'}:
        raise ValueError('manifest resources incomplete')
    if len(libraries) != len(NATIVE) or {r['name'] for r in libraries} != set(NATIVE):
        raise ValueError('manifest nativeLibraries incomplete')
    for entry in resources + libraries:
        name = entry['name']
        path = (native if name in NATIVE else assets) / name
        if not re.fullmatch('[0-9a-f]{64}', entry['sha256']):
            raise ValueError('invalid SHA256: ' + name)
        if name not in NATIVE:
            expected_url = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                            + manifest['bundleId'] + '-' + abi + '/' + name)
            if entry['url'] != expected_url:
                raise ValueError('unexpected resource URL: ' + name)
            if any(type(entry.get(key)) is not int or entry[key] <= 0 for key in ('sizeBytes', 'expandedBytes')):
                raise ValueError('invalid resource size: ' + name)
            if distribution == 'minimal':
                if path.exists():
                    raise ValueError('minimal contains runtime payload: ' + name)
                continue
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
            native_dependencies[name] = dependencies[1]
        else:
            if path.stat().st_size != entry['sizeBytes'] or expanded_size(path) != entry['expandedBytes']:
                raise ValueError('resource size mismatch: ' + name)
    for name, needed in native_dependencies.items():
        for dependency in needed:
            # ProotRuntime.launch copies the APK-safe filename to its ELF
            # dependency name in the private linker directory before exec.
            provider = {'libtalloc.so.2': 'libtalloc.so'}.get(dependency, dependency)
            if provider in native_names or dependency in ANDROID_SYSTEM_LIBRARIES:
                continue
            raise ValueError(name + ': unresolved native dependency ' + dependency)
    if distribution == 'standalone':
        with tempfile.TemporaryDirectory(prefix='validate-runtime-') as temporary:
            tree = pathlib.Path(temporary)
            extract_rootfs(assets / 'rootfs.bin', tree)
            validate_tree(tree, abi, manifest['requiredPaths'])

NATIVE = ('libproot.so', 'libproot-loader.so', 'libtalloc.so', 'libandroid-shmem.so')
ARCH = {'arm64-v8a': ('aarch64', 183), 'x86_64': ('x86_64', 62)}


def validate(root, abi, distribution=None):
    root = pathlib.Path(root)
    if distribution is not None:
        generated = root / 'app/build/generated/runtime' / abi
        shared = generated / 'shared/assets/runtime'
        native = generated / 'shared/jniLibs' / abi
        manifest = json.loads((shared / 'manifest.json').read_text())
        if manifest.get('schemaVersion') != 2:
            raise ValueError('runtime schemaVersion must be 2')
        if manifest != json.loads((generated / 'verified-bundle.json').read_text()):
            raise ValueError('descriptor differs from verified bundle metadata')
        if any((shared / entry['name']).exists() for entry in manifest['resources']):
            raise ValueError('minimal/shared assets contain runtime payload')
        assets = generated / 'standalone/assets/runtime' if distribution == 'standalone' else shared
        validate_v2(root, abi, assets, native, manifest, distribution)
        return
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
    parser.add_argument('--distribution', choices=('standalone', 'minimal'), default='standalone')
    args = parser.parse_args()
    try:
        validate(args.root, args.abi, args.distribution)
    except (OSError, ValueError, KeyError, TypeError, tarfile.TarError) as error:
        parser.exit(1, f'Runtime assets invalid: {error}\nRun python3 tools/prepare_runtime.py --abi {args.abi} before building an APK.\n')
    print('PASS prepared runtime asset contract: ' + args.abi)


if __name__ == '__main__':
    main()
