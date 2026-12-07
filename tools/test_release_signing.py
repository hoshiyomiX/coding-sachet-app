"""Exercise the CI keystore preparation boundary without production signing keys."""
import base64
import os
import pathlib
import stat
import subprocess
import sys
import tempfile
import unittest


class ReleaseSigningTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.path = pathlib.Path(temporary.name) / 'release.jks'
        self.env = {key: value for key, value in os.environ.items() if not key.startswith('ANDROID_KEY')}
        self.env.update(ANDROID_KEYSTORE_BASE64=base64.b64encode(b'test-keystore-bytes').decode(),
                        ANDROID_KEYSTORE_PASSWORD='test-store-password', ANDROID_KEY_ALIAS='test-alias',
                        ANDROID_KEY_PASSWORD='test-key-password')

    def prepare(self):
        return subprocess.run([sys.executable, str(pathlib.Path(__file__).with_name('prepare_signing.py')),
                               '--output', str(self.path)], env=self.env, capture_output=True, text=True)

    def test_preparation_preserves_bytes_and_restricts_keystore_permissions(self):
        result = self.prepare()
        self.assertEqual(0, result.returncode, result.stderr)
        self.assertEqual(b'test-keystore-bytes', self.path.read_bytes())
        self.assertEqual(0o600, stat.S_IMODE(self.path.stat().st_mode))
        self.assertNotIn('test-store-password', result.stdout + result.stderr)
        self.assertNotIn('test-key-password', result.stdout + result.stderr)

    def test_each_missing_secret_fails_before_creating_a_keystore(self):
        for name in tuple(key for key in self.env if key.startswith('ANDROID_KEY')):
            with self.subTest(secret=name):
                value = self.env.pop(name)
                result = self.prepare()
                self.env[name] = value
                self.assertNotEqual(0, result.returncode)
                self.assertIn(name, result.stderr)
                self.assertFalse(self.path.exists())

    def test_invalid_or_empty_base64_cannot_leave_a_keystore(self):
        for value in ('not valid base64!', '\n'):
            with self.subTest(value=value):
                self.env['ANDROID_KEYSTORE_BASE64'] = value
                result = self.prepare()
                self.assertNotEqual(0, result.returncode)
                self.assertIn('keystore', result.stderr.lower())
                self.assertFalse(self.path.exists())

    def test_existing_keystore_is_never_overwritten(self):
        self.path.write_bytes(b'existing-key')
        self.assertNotEqual(0, self.prepare().returncode)
        self.assertEqual(b'existing-key', self.path.read_bytes())


if __name__ == '__main__': unittest.main()
