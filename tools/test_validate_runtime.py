"""Exercise the local build gate with small, independent runtime fixtures."""
import hashlib
import json
import pathlib
import struct
import tempfile
import unittest
import io
import tarfile

from tools import prepare_runtime
from tools import build_runtime_rootfs

try:
    from tools import validate_runtime as validator
except ModuleNotFoundError:
    import validate_runtime as validator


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
            data = bytearray(32)
            data[:6] = b'\x7fELF\x02\x01'
            struct.pack_into('<H', data, 18, machine)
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
        elf = bytearray(64); elf[:6] = b'\x7fELF\x02\x01'; struct.pack_into('<H', elf, 18, 183)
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
        rootfs = build_runtime_rootfs.archive_rootfs(tree, assets / 'rootfs.bin')
        resources = {}
        for name in ('codex.bin', 'code-mode-host.bin'):
            path = assets / name
            with tarfile.open(path, 'w:gz') as archive:
                member = tarfile.TarInfo(name[:-4]); data = name.encode()
                member.size = len(data); archive.addfile(member, io.BytesIO(data))
            resources[name] = (path, len(name))
        resources['rootfs.bin'] = (rootfs, sum(p.stat().st_size for p in tree.rglob('*') if p.is_file()))
        for name in validator.NATIVE:
            (native / name).write_bytes(elf)
        manifest = prepare_runtime.resource_manifest('arm64-v8a', 'configured-rootfs-v1', resources,
                                                     {name: native / name for name in validator.NATIVE},
                                                     build_runtime_rootfs.REQUIRED_PATHS)
        (assets / 'manifest.json').write_text(json.dumps(manifest))
        return assets, native, manifest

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
        data = bytearray(64); data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<H', data, 18, 183)
        for name in ('git', 'curl', 'python3', 'rg', 'patch', 'bwrap'):
            binary = self.root / 'usr/bin' / name
            binary.write_bytes(data); binary.chmod(0o755)
        (self.root / 'usr/share/coding-sachet/packages.json').write_text(json.dumps({
            'packages': [{'name': 'git', 'version': '1', 'architecture': 'arm64'}]}))
        (self.root / 'var/lib/dpkg/status').write_text(
            'Package: git\nVersion: 1\nArchitecture: arm64\nStatus: install ok installed\n\n')

    def validate(self):
        self.assertTrue(callable(getattr(validator, 'validate_tree', None)),
                        'configured rootfs validation is missing')
        validator.validate_tree(self.root, 'arm64-v8a')

    def test_complete_fixture(self):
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

    def test_wrong_elf_abi(self):
        data = bytearray(64); data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<H', data, 18, 62)
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*ABI'):
            self.validate()

    def test_missing_elf_interpreter(self):
        data = bytearray(160); data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<H', data, 18, 183)
        struct.pack_into('<Q', data, 32, 64)
        struct.pack_into('<HH', data, 54, 56, 1)
        interpreter = b'/lib/ld-missing.so\0'
        struct.pack_into('<IIQQQQQQ', data, 64, 3, 0, 120, 0, 0, len(interpreter), len(interpreter), 1)
        data[120:120+len(interpreter)] = interpreter
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*ld-missing'):
            self.validate()

    def test_missing_shared_dependency(self):
        data = bytearray(280); data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<H', data, 18, 183)
        struct.pack_into('<Q', data, 32, 64)
        struct.pack_into('<HH', data, 54, 56, 2)
        struct.pack_into('<IIQQQQQQ', data, 64, 1, 0, 0, 0, 0, 280, 280, 1)
        struct.pack_into('<IIQQQQQQ', data, 120, 2, 0, 176, 176, 176, 48, 48, 1)
        struct.pack_into('<QQQQQQ', data, 176, 5, 224, 1, 0, 0, 0)
        data[224:239] = b'libmissing.so\0\0'
        (self.root / 'usr/bin/git').write_bytes(data)
        with self.assertRaisesRegex(ValueError, 'git.*libmissing.so'):
            self.validate()

    def test_non_elf_shared_dependency_is_rejected(self):
        data = bytearray(280); data[:6] = b'\x7fELF\x02\x01'
        struct.pack_into('<H', data, 18, 183)
        struct.pack_into('<Q', data, 32, 64)
        struct.pack_into('<HH', data, 54, 56, 2)
        struct.pack_into('<IIQQQQQQ', data, 64, 1, 0, 0, 0, 0, 280, 280, 1)
        struct.pack_into('<IIQQQQQQ', data, 120, 2, 0, 176, 176, 176, 48, 48, 1)
        struct.pack_into('<QQQQQQ', data, 176, 5, 224, 1, 0, 0, 0)
        data[224:239] = b'libmissing.so\0\0'
        (self.root / 'usr/bin/git').write_bytes(data)
        library = self.root / 'usr/lib/libmissing.so'
        library.parent.mkdir(parents=True, exist_ok=True)
        library.write_text('not an ELF shared object')
        with self.assertRaisesRegex(ValueError, 'git.*ELF.*libmissing.so'):
            self.validate()


if __name__ == '__main__':
    unittest.main()
