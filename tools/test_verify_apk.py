"""Real compiled-manifest fixtures. Requires Android SDK platform 36 and aapt2."""
import contextlib
import hashlib
import io
import json
import os
import pathlib
import struct
import subprocess
import tarfile
import tempfile
import unittest
import zipfile

import verify_apk


class ApkVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = pathlib.Path(self.temporary.name)
        sdk = pathlib.Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', '')))
        self.aapt2 = os.environ.get('AAPT2', str(sdk / 'build-tools/35.0.0/aapt2'))
        self.android_jar = sdk / 'platforms/android-36/android.jar'

    def fixture(self, abi='arm64-v8a', code=9, name='0.1.0-dev.9', metadata_code=9, metadata_name='0.1.0-dev.9'):
        manifest = self.root / 'AndroidManifest.xml'
        manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="app.codingsachet" android:versionCode="{code}" android:versionName="{name}">
            <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="28"/><application/></manifest>''')
        apk = self.root / (abi + '.apk')
        subprocess.run([self.aapt2, 'link', '--manifest', str(manifest), '-I', str(self.android_jar), '-o', str(apk)],
                       check=True, capture_output=True, timeout=30)
        elf = bytearray(20); elf[:6] = b'\x7fELF\x02\x01'; struct.pack_into('<H', elf, 18, 183 if abi == 'arm64-v8a' else 62)

        def archive(path):
            output = io.BytesIO()
            with tarfile.open(fileobj=output, mode='w:gz') as tar:
                entry = tarfile.TarInfo(path); entry.size = len(elf); entry.mode = 0o755; tar.addfile(entry, io.BytesIO(elf))
            return output.getvalue()

        assets = {'libproot.so': bytes(elf), 'codex.bin': archive('codex-test'), 'rootfs.bin': archive('usr/bin/dash'),
                  'code-mode-host.bin': archive('codex-code-mode-host-test')}
        runtime = {'_abi': abi, '_codexBinary': 'codex-test', **{n: hashlib.sha256(b).hexdigest() for n, b in assets.items()}}
        with zipfile.ZipFile(apk, 'a') as target:
            target.writestr('assets/runtime/manifest.json', json.dumps(runtime))
            for filename, data in assets.items():
                target.writestr(f'lib/{abi}/{filename}' if filename.endswith('.so') else 'assets/runtime/' + filename, data)
        (self.root / 'output-metadata.json').write_text(json.dumps({'elements': [{
            'outputFile': apk.name, 'versionCode': metadata_code, 'versionName': metadata_name}]}))
        return apk

    def rewrite(self, apk, replacements):
        with zipfile.ZipFile(apk) as source:
            entries = {item.filename: source.read(item) for item in source.infolist()}
        entries.update(replacements)
        with zipfile.ZipFile(apk, 'w') as target:
            for name, data in entries.items():
                if data is not None: target.writestr(name, data)

    def verify(self, apk, abi='arm64-v8a'):
        with contextlib.redirect_stdout(io.StringIO()): verify_apk.verify(apk, abi, 9)

    def test_both_abi_fixtures_have_matching_real_manifest_and_metadata(self):
        for abi in ('arm64-v8a', 'x86_64'):
            with self.subTest(abi=abi): self.verify(self.fixture(abi=abi), abi)

    def test_manifest_version_code_cannot_be_hidden_by_correct_metadata(self):
        with self.assertRaises(AssertionError): self.verify(self.fixture(code=8))

    def test_manifest_version_name_cannot_be_hidden_by_correct_metadata(self):
        with self.assertRaises(AssertionError): self.verify(self.fixture(name='0.1.0-dev.8'))

    def test_metadata_version_code_still_must_match(self):
        with self.assertRaises(AssertionError): self.verify(self.fixture(metadata_code=8))

    def test_metadata_version_name_still_must_match(self):
        with self.assertRaises(AssertionError): self.verify(self.fixture(metadata_name='0.1.0-dev.8'))

    def test_malformed_binary_manifest_is_rejected(self):
        apk = self.fixture(); self.rewrite(apk, {'AndroidManifest.xml': b'not compiled XML'})
        with self.assertRaises(AssertionError): self.verify(apk)

    def test_missing_manifest_is_rejected(self):
        apk = self.fixture(); self.rewrite(apk, {'AndroidManifest.xml': None})
        with self.assertRaises(AssertionError): self.verify(apk)

    def test_manifest_input_size_is_bounded(self):
        apk = self.fixture(); self.rewrite(apk, {'AndroidManifest.xml': b'x' * (2 * 1024 * 1024 + 1)})
        with self.assertRaises(AssertionError): self.verify(apk)

    def test_duplicate_manifest_is_rejected_before_parser_ambiguity(self):
        import warnings
        apk = self.fixture()
        with warnings.catch_warnings():
            warnings.simplefilter('ignore', UserWarning)
            with zipfile.ZipFile(apk, 'a') as target: target.writestr('AndroidManifest.xml', b'ambiguous')
        with self.assertRaises(AssertionError): self.verify(apk)

    def test_native_checksum_mismatch_is_rejected(self):
        apk = self.fixture(); self.rewrite(apk, {'lib/arm64-v8a/libproot.so': b'tampered'})
        with self.assertRaises(AssertionError): self.verify(apk)

    def test_missing_helper_manifest_entry_is_rejected(self):
        apk = self.fixture()
        with zipfile.ZipFile(apk) as source:
            runtime = json.loads(source.read('assets/runtime/manifest.json'))
        del runtime['code-mode-host.bin']
        self.rewrite(apk, {'assets/runtime/manifest.json': json.dumps(runtime)})
        with self.assertRaisesRegex(AssertionError, 'Code Mode host'):
            self.verify(apk)

    def test_corrupt_helper_is_rejected(self):
        apk = self.fixture()
        self.rewrite(apk, {'assets/runtime/code-mode-host.bin': b'corrupt'})
        with self.assertRaisesRegex(AssertionError, 'Checksum mismatch: code-mode-host'):
            self.verify(apk)

    def test_wrong_helper_abi_with_matching_checksum_is_rejected(self):
        apk = self.fixture()
        with zipfile.ZipFile(apk) as source:
            runtime = json.loads(source.read('assets/runtime/manifest.json'))
            with tarfile.open(fileobj=io.BytesIO(source.read('assets/runtime/code-mode-host.bin'))) as tar:
                entry = tar.next(); data = bytearray(tar.extractfile(entry).read())
        struct.pack_into('<H', data, 18, 62)
        output = io.BytesIO()
        with tarfile.open(fileobj=output, mode='w:gz') as tar:
            tar.addfile(entry, io.BytesIO(data))
        payload = output.getvalue()
        runtime['code-mode-host.bin'] = hashlib.sha256(payload).hexdigest()
        self.rewrite(apk, {'assets/runtime/manifest.json': json.dumps(runtime), 'assets/runtime/code-mode-host.bin': payload})
        with self.assertRaisesRegex(AssertionError, 'Wrong runtime ABI'):
            self.verify(apk)


if __name__ == '__main__': unittest.main()
