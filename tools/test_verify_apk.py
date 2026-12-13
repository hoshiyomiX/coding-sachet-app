"""Real compiled-manifest fixtures. Requires Android SDK platform 36 and aapt2."""
import contextlib
import hashlib
import gzip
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

try:
    from tools import verify_apk
except ModuleNotFoundError:
    import verify_apk
from tools import test_validate_runtime as fixtures
from tools import prepare_runtime, validate_runtime


class ApkVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = pathlib.Path(self.temporary.name)
        sdk = pathlib.Path(os.environ.get('ANDROID_HOME', os.environ.get('ANDROID_SDK_ROOT', '')))
        self.aapt2 = os.environ.get('AAPT2', str(sdk / 'build-tools/35.0.0/aapt2'))
        self.android_jar = sdk / 'platforms/android-36/android.jar'

    def fixture(self, abi='arm64-v8a', code=9, name='0.1.0-dev.9', metadata_code=9, metadata_name='0.1.0-dev.9', distribution='standalone'):
        manifest = self.root / 'AndroidManifest.xml'
        manifest.write_text(f'''<manifest xmlns:android="http://schemas.android.com/apk/res/android"
            package="app.codingsachet" android:versionCode="{code}" android:versionName="{name}">
            <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="28"/><application>
            <meta-data android:name="app.codingsachet.RUNTIME_DISTRIBUTION" android:value="{distribution}"/>
            </application></manifest>''')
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

    def distribution_fixture(self, distribution='standalone'):
        apk = self.fixture(distribution=distribution)
        helper = fixtures.RuntimeContractTest(); helper.root = self.root
        assets, native, old = helper.v2_fixture()
        resources = {}
        for filename, binary in [('codex.bin', 'codex-aarch64-unknown-linux-musl'),
                                 ('code-mode-host.bin', 'codex-code-mode-host-aarch64-unknown-linux-musl')]:
            with (assets / filename).open('wb') as output:
                with gzip.GzipFile(filename='', fileobj=output, mode='wb', mtime=0) as zipped:
                    with tarfile.open(fileobj=zipped, mode='w') as archive:
                        data = fixtures.minimal_elf(183)
                        entry = tarfile.TarInfo(binary); entry.size = len(data); entry.mode = 0o755
                        archive.addfile(entry, io.BytesIO(data))
        for filename in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin'):
            path = assets / filename
            resources[filename] = (path, prepare_runtime.expanded_size(path))
        manifest = prepare_runtime.resource_manifest('arm64-v8a', old['recipeVersion'], resources,
                    {name: native / name for name in validate_runtime.NATIVE}, old['requiredPaths'])
        entries = {'assets/runtime/manifest.json': json.dumps(manifest).encode()}
        entries.update({f'lib/arm64-v8a/{p.name}': p.read_bytes() for p in native.iterdir()})
        entries['lib/arm64-v8a/libsachet_ownership.so'] = fixtures.minimal_elf(183)
        if distribution == 'standalone':
            entries.update({'assets/runtime/' + n: p.read_bytes() for n, (p, _) in resources.items()})
        with zipfile.ZipFile(apk) as source:
            entries['AndroidManifest.xml'] = source.read('AndroidManifest.xml')
        with zipfile.ZipFile(apk, 'w') as target:
            for name, data in entries.items(): target.writestr(name, data)
        metadata = json.loads((self.root / 'output-metadata.json').read_text())
        metadata['variantName'] = distribution + 'Debug'
        (self.root / 'output-metadata.json').write_text(json.dumps(metadata))
        return apk

    def verify_distribution(self, apk, distribution):
        with contextlib.redirect_stdout(io.StringIO()):
            verify_apk.verify(apk, 'arm64-v8a', 9, distribution=distribution)

    def test_valid_distribution_pair_has_identical_manifest_and_native(self):
        snapshots = []
        for distribution in ('standalone', 'minimal'):
            apk = self.distribution_fixture(distribution)
            self.verify_distribution(apk, distribution)
            with zipfile.ZipFile(apk) as source:
                snapshots.append({n: source.read(n) for n in source.namelist()
                                  if n.startswith('lib/') or n == 'assets/runtime/manifest.json'})
        self.assertEqual(snapshots[0], snapshots[1])

    def test_minimal_rejects_old_recipe_even_with_consistent_digest(self):
        apk = self.distribution_fixture('minimal')
        with zipfile.ZipFile(apk) as source:
            manifest = json.loads(source.read('assets/runtime/manifest.json'))
        manifest['recipeVersion'] = 'configured-rootfs-v1'
        manifest['bundleId'] = prepare_runtime.bundle_id(manifest)
        self.rewrite(apk, {'assets/runtime/manifest.json': json.dumps(manifest).encode()})
        with self.assertRaisesRegex(ValueError, 'recipe'):
            self.verify_distribution(apk, 'minimal')

    def test_standalone_missing_resource_rejected(self):
        apk = self.distribution_fixture()
        self.rewrite(apk, {'assets/runtime/code-mode-host.bin': None})
        with self.assertRaisesRegex((AssertionError, ValueError), 'missing|Missing'):
            self.verify_distribution(apk, 'standalone')

    def test_ownership_helper_missing_or_wrong_abi_rejected(self):
        for replacement in (None, bytes(fixtures.minimal_elf(62)), b'corrupt'):
            apk = self.distribution_fixture('minimal')
            self.rewrite(apk, {'lib/arm64-v8a/libsachet_ownership.so': replacement})
            with self.subTest(replacement=replacement), self.assertRaisesRegex(AssertionError, 'ownership helper'):
                self.verify_distribution(apk, 'minimal')

    def test_minimal_any_runtime_payload_rejected(self):
        for name in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin'):
            apk = self.distribution_fixture('minimal')
            self.rewrite(apk, {'assets/runtime/' + name: b'leak'})
            with self.subTest(name=name), self.assertRaisesRegex((AssertionError, ValueError), 'minimal.*payload'):
                self.verify_distribution(apk, 'minimal')

    def test_distribution_rejects_v1_and_wrong_flavor_metadata(self):
        apk = self.fixture()
        with self.assertRaisesRegex((AssertionError, ValueError), 'schema'):
            self.verify_distribution(apk, 'standalone')
        apk = self.distribution_fixture('minimal')
        metadata_path = self.root / 'output-metadata.json'
        metadata = json.loads(metadata_path.read_text())
        metadata['variantName'] = 'standaloneDebug'
        metadata_path.write_text(json.dumps(metadata))
        with self.assertRaisesRegex(AssertionError, 'flavor'):
            self.verify_distribution(apk, 'minimal')

    def test_binary_flavor_cannot_be_hidden_by_matching_output_metadata(self):
        standalone = self.fixture(distribution='standalone')
        with zipfile.ZipFile(standalone) as source: binary_manifest = source.read('AndroidManifest.xml')
        apk = self.distribution_fixture('minimal')
        self.rewrite(apk, {'AndroidManifest.xml': binary_manifest})
        with self.assertRaisesRegex(AssertionError, 'distribution'):
            self.verify_distribution(apk, 'minimal')

    def test_distribution_missing_native_wrong_abi_and_checksum_rejected(self):
        for replacement in (None, bytes(fixtures.minimal_elf(62)), b'corrupt'):
            apk = self.distribution_fixture('minimal')
            self.rewrite(apk, {'lib/arm64-v8a/libtalloc.so': replacement})
            with self.subTest(replacement=replacement), self.assertRaises((AssertionError, ValueError)):
                self.verify_distribution(apk, 'minimal')


if __name__ == '__main__': unittest.main()
