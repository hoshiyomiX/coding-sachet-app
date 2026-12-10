"""Exercise the local build gate with small, independent runtime fixtures."""
import hashlib
import json
import pathlib
import struct
import tempfile
import unittest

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


if __name__ == '__main__':
    unittest.main()
