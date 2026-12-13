"""Exercise the local build gate with small, independent runtime fixtures."""
import hashlib
import json
import pathlib
import struct
import tempfile
import unittest
import io
import tarfile
import ssl
import base64
import shutil

from tools import prepare_runtime
from tools import build_runtime_rootfs

try:
    from tools import validate_runtime as validator
except ModuleNotFoundError:
    import validate_runtime as validator


def valid_ca_certificate():
    certificates = ssl.create_default_context().get_ca_certs(binary_form=True)
    if not certificates:
        raise RuntimeError('test host has no trusted CA certificates')
    encoded = base64.b64encode(certificates[0])
    lines = [encoded[index:index + 64] for index in range(0, len(encoded), 64)]
    return b'-----BEGIN CERTIFICATE-----\n' + b'\n'.join(lines) + b'\n-----END CERTIFICATE-----\n'


def minimal_elf(machine, needed=(), interpreter=None, runpath=None):
    """Small structurally executable ELF fixture with optional DT_NEEDED entries."""
    code = (b'\x00\x00\x80\xd2\xa8\x0b\x80\xd2\x01\x00\x00\xd4'
            if machine == 183 else b'\xb8\x3c\x00\x00\x00\x31\xff\x0f\x05')
    phnum = 1 + bool(needed) + bool(interpreter)
    code_offset = 64 + phnum * 56
    dynamic_offset = (code_offset + len(code) + 7) & ~7
    names = [name.encode() + b'\0' for name in needed]
    if runpath is not None:
        names.append(runpath.encode() + b'\0')
    dynamic_count = len(needed) + 3 + (runpath is not None) if needed else 0
    strtab_offset = dynamic_offset + dynamic_count * 16
    end = strtab_offset + sum(map(len, names)) if needed else code_offset + len(code)
    interpreter_bytes = interpreter.encode() + b'\0' if interpreter else b''
    interpreter_offset = end
    size = end + len(interpreter_bytes)
    data = bytearray(size)
    data[:7] = b'\x7fELF\x02\x01\x01'
    base = 0x400000
    struct.pack_into('<HHIQQQIHHHHHH', data, 16, 2, machine, 1,
                     base + code_offset, 64, 0, 0, 64, 56, phnum, 0, 0, 0)
    data[code_offset:code_offset + len(code)] = code
    struct.pack_into('<IIQQQQQQ', data, 64, 1, 5, 0, base, base, len(data), len(data), 0x1000)
    if needed:
        entries = [(5, base + strtab_offset), (10, sum(map(len, names)))]
        offset = 0
        for name in names:
            entries.append((29 if runpath is not None and len(entries) == len(needed) + 2 else 1, offset))
            offset += len(name)
        entries.append((0, 0))
        for index, entry in enumerate(entries):
            struct.pack_into('<QQ', data, dynamic_offset + index * 16, *entry)
        cursor = strtab_offset
        for name in names:
            data[cursor:cursor + len(name)] = name; cursor += len(name)
        segment = (2, 4, dynamic_offset, base + dynamic_offset, base + dynamic_offset,
                   len(entries) * 16, len(entries) * 16, 8)
        struct.pack_into('<IIQQQQQQ', data, 120, *segment)
    if interpreter:
        index = 2 if needed else 1
        data[interpreter_offset:interpreter_offset + len(interpreter_bytes)] = interpreter_bytes
        segment = (3, 4, interpreter_offset, base + interpreter_offset, base + interpreter_offset,
                   len(interpreter_bytes), len(interpreter_bytes), 1)
        struct.pack_into('<IIQQQQQQ', data, 64 + index * 56, *segment)
    return data


class RuntimeContractTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)

    def fixture(self, abi='arm64-v8a'):
        assets = self.root / 'app/src/main/assets/runtime'
        native = self.root / 'app/src/main/jniLibs' / abi
        assets.mkdir(parents=True, exist_ok=True)
        native.mkdir(parents=True, exist_ok=True)
        arch, machine = validator.ARCH[abi]
        manifest = {'_abi': abi, '_codexBinary': f'codex-{arch}-unknown-linux-musl'}
        lock = {}
        for name in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin', *validator.NATIVE):
            data = minimal_elf(machine)
            (native if name in validator.NATIVE else assets).joinpath(name).write_bytes(data)
            manifest[name] = hashlib.sha256(data).hexdigest()
            if name.endswith('.bin'):
                lock[name[:-4]] = {'sha256': manifest[name]}
        self.manifest_path = assets / 'manifest.json'
        self.manifest_path.write_text(json.dumps(manifest))
        lock_name = 'runtime-lock.json' if abi == 'arm64-v8a' else 'runtime-lock-x86_64.json'
        (self.root / lock_name).write_text(json.dumps(lock))
        return assets, native, manifest

    def test_both_supported_abis(self):
        for abi in validator.ARCH:
            with self.subTest(abi=abi):
                self.fixture(abi)
                validator.validate(self.root, abi)

    def test_missing_code_mode_host_rejected(self):
        assets, _, _ = self.fixture()
        (assets / 'code-mode-host.bin').unlink()
        with self.assertRaisesRegex(ValueError, 'missing or empty'):
            validator.validate(self.root, 'arm64-v8a')

    def test_missing_or_corrupt_native_payload(self):
        _, native, _ = self.fixture()
        (native / 'libproot-loader.so').unlink()
        with self.assertRaisesRegex(ValueError, 'missing or empty'):
            validator.validate(self.root, 'arm64-v8a')
        (native / 'libproot-loader.so').write_bytes(b'corrupted')
        with self.assertRaisesRegex(ValueError, 'checksum mismatch'):
            validator.validate(self.root, 'arm64-v8a')

    def test_wrong_elf_even_with_matching_checksum(self):
        _, native, manifest = self.fixture()
        path = native / 'libtalloc.so'
        data = bytearray(path.read_bytes())
        struct.pack_into('<H', data, 18, 62)
        path.write_bytes(data)
        manifest[path.name] = hashlib.sha256(data).hexdigest()
        self.manifest_path.write_text(json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'wrong native ELF ABI'):
            validator.validate(self.root, 'arm64-v8a')

    def test_stale_or_incomplete_manifest(self):
        for field in ('_abi', '_codexBinary', *validator.NATIVE):
            _, _, manifest = self.fixture()
            del manifest[field]
            self.manifest_path.write_text(json.dumps(manifest))
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, 'exactly'):
                validator.validate(self.root, 'arm64-v8a')

    def test_wrong_selected_abi(self):
        self.fixture()
        with self.assertRaisesRegex(ValueError, 'does not match'):
            validator.validate(self.root, 'x86_64')

    def test_unpinned_archive(self):
        assets, _, manifest = self.fixture()
        (assets / 'rootfs.bin').write_bytes(b'replacement')
        manifest['rootfs.bin'] = hashlib.sha256(b'replacement').hexdigest()
        self.manifest_path.write_text(json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'pinned runtime lock'):
            validator.validate(self.root, 'arm64-v8a')

    def test_obsolete_asset_rejected(self):
        assets, _, _ = self.fixture()
        (assets / 'rootfs.tar.gz').write_bytes(b'old')
        with self.assertRaisesRegex(ValueError, 'obsolete'):
            validator.validate(self.root, 'arm64-v8a')

    def v2_fixture(self):
        assets, native, _ = self.fixture()
        tree = self.root / 'guest'
        for relative in build_runtime_rootfs.REQUIRED_PATHS:
            path = tree / relative; path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('fixture')
        (tree / 'etc/ssl/certs/ca-certificates.crt').write_bytes(valid_ca_certificate())
        elf = minimal_elf(183)
        for name in ('git', 'curl', 'python3', 'rg', 'patch', 'bwrap'):
            binary = tree / 'usr/bin' / name
            binary.write_bytes(elf); binary.chmod(0o755)
        for relative, text in (('ssl.py', 'ssl'), ('json/__init__.py', 'json'),
                               ('sqlite3/__init__.py', 'sqlite')):
            path = tree / 'usr/lib/python3.12' / relative; path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(text)
        for extension in ('_ssl', '_sqlite3'):
            path = tree / 'usr/lib/python3.12/lib-dynload' / (extension + '.cpython.so')
            path.parent.mkdir(parents=True, exist_ok=True); path.write_bytes(elf)
        (tree / 'usr/share/coding-sachet/packages.json').write_text(json.dumps(
            {'packages': [{'name': 'git', 'version': '1', 'architecture': 'arm64'}]}))
        (tree / 'var/lib/dpkg/status').write_text(
            'Package: git\nVersion: 1\nArchitecture: arm64\nStatus: install ok installed\n\n')
        frontend_fixture(tree)
        rootfs = build_runtime_rootfs.archive_rootfs(tree, assets / 'rootfs.bin')
        resources = {}
        for name in ('codex.bin', 'code-mode-host.bin'):
            path = assets / name
            with tarfile.open(path, 'w:gz') as archive:
                member = tarfile.TarInfo(name[:-4]); data = name.encode()
                member.size = len(data); archive.addfile(member, io.BytesIO(data))
            resources[name] = (path, len(name))
        resources['rootfs.bin'] = (rootfs, prepare_runtime.expanded_size(rootfs))
        for name in validator.NATIVE:
            (native / name).write_bytes(elf)
        manifest = prepare_runtime.resource_manifest('arm64-v8a', 'configured-rootfs-v2', resources,
                                                     {name: native / name for name in validator.NATIVE},
                                                     build_runtime_rootfs.REQUIRED_PATHS)
        (assets / 'manifest.json').write_text(json.dumps(manifest))
        return assets, native, manifest

    def generated_fixture(self):
        assets, native, manifest = self.v2_fixture()
        generated = self.root / 'app/build/generated/runtime/arm64-v8a'
        shared = generated / 'shared/assets/runtime'
        payloads = generated / 'standalone/assets/runtime'
        shared.mkdir(parents=True); payloads.mkdir(parents=True)
        for path in assets.iterdir():
            shutil.copyfile(path, (payloads if path.suffix == '.bin' else shared) / path.name)
        shutil.copytree(native, generated / 'shared/jniLibs/arm64-v8a')
        (generated / 'verified-bundle.json').write_text(json.dumps(manifest))
        return generated, shared, payloads, manifest

    def test_generated_distributions_share_descriptor_and_minimal_needs_no_archives(self):
        generated, shared, payloads, _ = self.generated_fixture()
        validator.validate(self.root, 'arm64-v8a', distribution='standalone')
        shutil.rmtree(payloads)
        validator.validate(self.root, 'arm64-v8a', distribution='minimal')

    def test_publication_separates_payloads_and_replaces_stale_outputs(self):
        assets, native, manifest = self.v2_fixture()
        notices = assets / 'notices'; notices.mkdir(); (notices / 'copyright.txt').write_text('license')
        (native / 'libstale.so').write_bytes(b'stale untracked input')
        prepared = self.root / 'app/build/generated/runtime/arm64-v8a'
        prepared.mkdir(parents=True); (prepared / 'stale.bin').write_bytes(b'stale')
        prepare_runtime.publish_prepared(self.root, 'arm64-v8a', assets, native, manifest)
        self.assertFalse((prepared / 'stale.bin').exists())
        self.assertFalse((prepared / 'shared/jniLibs/arm64-v8a/libstale.so').exists())
        shared = prepared / 'shared/assets/runtime'
        self.assertEqual((shared / 'notices/copyright.txt').read_text(), 'license')
        self.assertFalse(list(shared.glob('*.bin')))
        self.assertEqual({p.name for p in (prepared / 'standalone/assets/runtime').iterdir()},
                         {'rootfs.bin', 'codex.bin', 'code-mode-host.bin'})
        validator.validate(self.root, 'arm64-v8a', distribution='standalone')
        validator.validate(self.root, 'arm64-v8a', distribution='minimal')

    def test_minimal_rejects_payload_leaked_into_shared_assets(self):
        _, shared, payloads, _ = self.generated_fixture()
        shutil.copyfile(payloads / 'codex.bin', shared / 'codex.bin')
        with self.assertRaisesRegex(ValueError, 'minimal.*payload'):
            validator.validate(self.root, 'arm64-v8a', distribution='minimal')

    def test_minimal_rejects_descriptor_different_from_verified_bundle(self):
        _, shared, _, manifest = self.generated_fixture()
        manifest['resources'][0]['sizeBytes'] += 1
        (shared / 'manifest.json').write_text(json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'verified bundle'):
            validator.validate(self.root, 'arm64-v8a', distribution='minimal')

    def test_distributions_reject_v1_even_when_legacy_inputs_exist(self):
        _, shared, _, _ = self.generated_fixture()
        (shared / 'manifest.json').write_text(json.dumps({'_abi': 'arm64-v8a'}))
        with self.assertRaisesRegex(ValueError, 'schema'):
            validator.validate(self.root, 'arm64-v8a', distribution='minimal')

    def test_valid_manifest_v2_is_accepted(self):
        self.v2_fixture()
        validator.validate(self.root, 'arm64-v8a')

    def test_manifest_v2_wrong_native_abi_is_rejected(self):
        assets, native, manifest = self.v2_fixture()
        data = bytearray((native / 'libproot.so').read_bytes()); struct.pack_into('<H', data, 18, 62)
        (native / 'libproot.so').write_bytes(data)
        manifest['nativeLibraries'][0]['sha256'] = hashlib.sha256(data).hexdigest()
        manifest['bundleId'] = prepare_runtime.bundle_id(manifest)
        for entry in manifest['resources']:
            entry['url'] = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                            + manifest['bundleId'] + '-arm64-v8a/' + entry['name'])
        (assets / 'manifest.json').write_text(json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'wrong native ELF ABI'):
            validator.validate(self.root, 'arm64-v8a')

    def test_manifest_v2_missing_native_dependency_is_rejected(self):
        assets, native, manifest = self.v2_fixture()
        data = minimal_elf(183, ('libnotshipped.so',))
        (native / 'libproot.so').write_bytes(data)
        entry = next(item for item in manifest['nativeLibraries'] if item['name'] == 'libproot.so')
        entry['sha256'] = hashlib.sha256(data).hexdigest()
        manifest['bundleId'] = prepare_runtime.bundle_id(manifest)
        for resource in manifest['resources']:
            resource['url'] = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                               + manifest['bundleId'] + '-arm64-v8a/' + resource['name'])
        (assets / 'manifest.json').write_text(json.dumps(manifest))
        with self.assertRaisesRegex(ValueError, 'libproot.so.*libnotshipped.so'):
            validator.validate(self.root, 'arm64-v8a')

    def test_manifest_v2_accepts_packaged_and_supported_android_dependencies(self):
        for dependency in ('libtalloc.so', 'libtalloc.so.2', 'liblog.so'):
            with self.subTest(dependency=dependency):
                assets, native, manifest = self.v2_fixture()
                data = minimal_elf(183, (dependency,))
                (native / 'libproot.so').write_bytes(data)
                entry = next(item for item in manifest['nativeLibraries'] if item['name'] == 'libproot.so')
                entry['sha256'] = hashlib.sha256(data).hexdigest()
                manifest['bundleId'] = prepare_runtime.bundle_id(manifest)
                for resource in manifest['resources']:
                    resource['url'] = ('https://github.com/hoshiyomiX/coding-sachet-app/releases/download/runtime-'
                                       + manifest['bundleId'] + '-arm64-v8a/' + resource['name'])
                (assets / 'manifest.json').write_text(json.dumps(manifest))
                validator.validate(self.root, 'arm64-v8a')


def frontend_fixture(tree):
    for name in ('node', 'env'):
        path = tree / 'usr/bin' / name
        path.write_bytes(minimal_elf(183)); path.chmod(0o755)
    npm = tree / 'usr/lib/node_modules/npm'
    (npm / 'bin').mkdir(parents=True, exist_ok=True)
    for name in ('npm', 'npx'):
        cli = npm / f'bin/{name}-cli.js'
        body = "require('../lib/cli.js')(process)" if name == 'npm' else "const cli = require('../lib/cli.js')\nprocess.argv.splice(2, 0, 'exec')"
        cli.write_text('#!/usr/bin/env node\n' + body + '\n'); cli.chmod(0o755)
        link = tree / 'usr/bin' / name
        link.unlink(missing_ok=True); link.symlink_to(f'../lib/node_modules/npm/bin/{name}-cli.js')
    (npm / 'package.json').write_text('{"name":"npm","version":"11.21.3"}')
    metadata = tree / 'usr/share/coding-sachet/packages.json'
    pin = json.loads((pathlib.Path(__file__).resolve().parents[1] / 'runtime-tools-lock.json').read_text()).get('node')
    metadata.write_text(json.dumps(dict(json.loads(metadata.read_text()), node=pin, recipeVersion='configured-rootfs-v2')))
    for name in ('usr/share/doc/node/LICENSE', 'usr/lib/coding-sachet/probe.py',
                 'usr/lib/coding-sachet/mcp/browser.py', 'usr/lib/coding-sachet/mcp/research.py'):
        path = tree / name; path.parent.mkdir(parents=True, exist_ok=True); path.write_text('pass')


class ConfiguredRootfsTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)
        for name in ('usr/bin/git', 'usr/bin/curl', 'usr/bin/python3', 'usr/bin/rg',
                     'usr/bin/patch', 'usr/bin/bwrap', 'usr/lib/python3.12/ssl.py',
                     'usr/lib/python3.12/json/__init__.py', 'usr/lib/python3.12/sqlite3/__init__.py',
                     'usr/lib/python3.12/lib-dynload/_ssl.cpython-312-aarch64-linux-gnu.so',
                     'usr/lib/python3.12/lib-dynload/_sqlite3.cpython-312-aarch64-linux-gnu.so',
                     'etc/ssl/certs/ca-certificates.crt', 'usr/share/coding-sachet/packages.json',
                     'var/lib/dpkg/status'):
            path = self.root / name; path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('fixture')
        (self.root / 'etc/ssl/certs/ca-certificates.crt').write_bytes(valid_ca_certificate())
        data = minimal_elf(183)
        for name in ('git', 'curl', 'python3', 'rg', 'patch', 'bwrap'):
            binary = self.root / 'usr/bin' / name
            binary.write_bytes(data); binary.chmod(0o755)
        (self.root / 'usr/share/coding-sachet/packages.json').write_text(json.dumps({
            'packages': [{'name': 'git', 'version': '1', 'architecture': 'arm64'}]}))
        (self.root / 'var/lib/dpkg/status').write_text(
            'Package: git\nVersion: 1\nArchitecture: arm64\nStatus: install ok installed\n\n')

        frontend_fixture(self.root)

    def test_node_requires_npm_and_npx_correct_targets_and_shebang(self):
        link = self.root / 'usr/bin/npm'
        link.unlink()
        with self.assertRaisesRegex(ValueError, 'npm'):
            self.validate()
        link.symlink_to('../lib/node_modules/npm/bin/npx-cli.js')
        with self.assertRaisesRegex(ValueError, 'npm'):
            self.validate()
        link.unlink(); link.symlink_to('../lib/node_modules/npm/bin/npm-cli.js')
        link.write_text('#!/bin/sh\nexit 0')
        with self.assertRaisesRegex(ValueError, 'npm'):
            self.validate()

    def test_node_must_be_an_elf_and_adapters_must_compile(self):
        node = self.root / 'usr/bin/node'
        node.write_text('script')
        with self.assertRaisesRegex(ValueError, 'ELF'):
            self.validate()
        node.write_bytes(minimal_elf(183))
        (self.root / 'usr/lib/coding-sachet/mcp/browser.py').write_text('def (')
        with self.assertRaisesRegex(ValueError, 'browser.py'):
            self.validate()

    def test_npx_cannot_be_replaced_by_npm_cli(self):
        (self.root / 'usr/bin/npx').write_bytes((self.root / 'usr/bin/npm').read_bytes())
        with self.assertRaisesRegex(ValueError, 'npx'):
            self.validate()

    def validate(self):
        self.assertTrue(callable(getattr(validator, 'validate_tree', None)),
                        'configured rootfs validation is missing')
        validator.validate_tree(self.root, 'arm64-v8a')

    def test_complete_fixture(self):
        self.validate()

    def test_origin_runpath_resolves_sibling_library_without_global_search(self):
        directory = self.root / 'usr/lib/aarch64-linux-gnu/gconv'
        directory.mkdir(parents=True)
        (directory / 'libGB.so').write_bytes(minimal_elf(183))
        module = directory / 'EUC-CN.so'
        module.write_bytes(minimal_elf(183, ('libGB.so',), runpath='$ORIGIN'))
        self.validate()
        module.write_bytes(minimal_elf(183, ('libGB.so',)))
        with self.assertRaisesRegex(ValueError, 'missing dependency libGB.so'):
            self.validate()

    def test_elf_without_program_headers_is_rejected(self):
        path = self.root / 'usr/bin/git'
        malformed = bytearray(path.read_bytes())
        struct.pack_into('<H', malformed, 56, 0)
        path.write_bytes(malformed)
        with self.assertRaisesRegex(ValueError, 'ELF.*(type|program|load|entry)'):
            self.validate()

    def test_executable_elf_without_load_segment_is_rejected(self):
        path = self.root / 'usr/bin/git'
        malformed = bytearray(path.read_bytes())
        struct.pack_into('<I', malformed, 64, 0)
        path.write_bytes(malformed)
        with self.assertRaisesRegex(ValueError, 'ELF.*loadable'):
            self.validate()

    def test_executable_elf_entry_must_be_file_backed(self):
        path = self.root / 'usr/bin/git'
        malformed = bytearray(path.read_bytes())
        file_size = len(malformed)
        virtual_base = struct.unpack_from('<Q', malformed, 80)[0]
        struct.pack_into('<Q', malformed, 24, virtual_base + file_size + 1)
        struct.pack_into('<Q', malformed, 104, file_size + 32)
        path.write_bytes(malformed)
        with self.assertRaisesRegex(ValueError, 'ELF executable entry'):
            self.validate()

    def test_missing_tool_names_component(self):
        (self.root / 'usr/bin/git').unlink()
        with self.assertRaisesRegex(ValueError, 'git'):
            self.validate()

    def test_text_file_cannot_impersonate_tool(self):
        (self.root / 'usr/bin/git').write_text('not an executable')
        with self.assertRaisesRegex(ValueError, 'git.*ELF'):
            self.validate()

    def test_non_executable_elf_tool_is_rejected(self):
        (self.root / 'usr/bin/git').chmod(0o644)
        with self.assertRaisesRegex(ValueError, 'git.*executable'):
            self.validate()

    def test_unconfigured_package_rejected(self):
        (self.root / 'var/lib/dpkg/status').write_text(
            'Package: git\nVersion: 1\nArchitecture: arm64\nStatus: install ok unpacked\n\n')
        with self.assertRaisesRegex(ValueError, 'git.*configured'):
            self.validate()

    def test_broken_symlink_names_component(self):
        path = self.root / 'usr/bin/git'; path.unlink(); path.symlink_to('/missing/git')
        with self.assertRaisesRegex(ValueError, 'git'):
            self.validate()

    def test_python_launcher_without_stdlib(self):
        (self.root / 'usr/lib/python3.12/ssl.py').unlink()
        with self.assertRaisesRegex(ValueError, 'python3.*ssl'):
            self.validate()

    def test_empty_ca_bundle(self):
        (self.root / 'etc/ssl/certs/ca-certificates.crt').write_bytes(b'')
        with self.assertRaisesRegex(ValueError, 'ca-certificates'):
            self.validate()

    def test_nonempty_unparseable_ca_bundle_is_rejected(self):
        (self.root / 'etc/ssl/certs/ca-certificates.crt').write_text('not a PEM certificate')
        with self.assertRaisesRegex(ValueError, 'ca-certificates.*(parse|certificate|PEM)'):
            self.validate()

    def test_wrong_elf_abi(self):
        data = bytearray(minimal_elf(183))
        struct.pack_into('<H', data, 18, 62)
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*ABI'):
            self.validate()

    def test_missing_elf_interpreter(self):
        data = minimal_elf(183, interpreter='/lib/ld-missing.so')
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*ld-missing'):
            self.validate()

    def test_missing_shared_dependency(self):
        data = minimal_elf(183, ('libmissing.so',))
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*libmissing.so'):
            self.validate()

    def test_non_elf_shared_dependency_is_rejected(self):
        data = minimal_elf(183, ('libmissing.so',))
        (self.root / 'usr/bin/git').write_bytes(data)
        library = self.root / 'usr/lib/libmissing.so'
        library.parent.mkdir(parents=True, exist_ok=True)
        library.write_text('not an ELF shared object')
        with self.assertRaisesRegex(ValueError, 'git.*ELF.*libmissing.so'):
            self.validate()


if __name__ == '__main__':
    unittest.main()
