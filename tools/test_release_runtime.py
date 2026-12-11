import hashlib
import http.server
import json
import pathlib
import ssl
import tempfile
import threading
import unittest
from unittest.mock import patch
from types import SimpleNamespace
import urllib.request
import urllib.error

from tools import release_runtime as release

# Public localhost-only fixture identity. Never used by application or release clients.
CERT = """-----BEGIN CERTIFICATE-----
MIIBLjCB1aADAgECAgEBMAoGCCqGSM49BAMCMBQxEjAQBgNVBAMMCWxvY2FsaG9z
dDAeFw0yMDAxMDEwMDAwMDBaFw00MDAxMDEwMDAwMDBaMBQxEjAQBgNVBAMMCWxv
Y2FsaG9zdDBZMBMGByqGSM49AgEGCCqGSM49AwEHA0IABMAhlyV99H46BVltC1Ie
sIcWjAd80JP6zBJnCPhYikD2NJ5dh0xr89MERo1QwlXht3dGunmlkZV1EbGQctWb
wq6jGDAWMBQGA1UdEQQNMAuCCWxvY2FsaG9zdDAKBggqhkjOPQQDAgNIADBFAiEA
ywUwrtx1YnGb86Usa21ehouoKTIUYIcQ7GzntWBXbcYCIEDszMGbR/cLhvWaF1P0
PCk4ypuB+jrGLkuGT5m6ux1i
-----END CERTIFICATE-----
"""
KEY = """-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgSQ/wl+Vyfw8L3bnm
TTbKUT3ov826aQRFfNb8NKYw4o6hRANCAATAIZclffR+OgVZbQtSHrCHFowHfNCT
+swSZwj4WIpA9jSeXYdMa/PTBEaNUMJV4bd3Rrp5pZGVdRGxkHLVm8Ku
-----END PRIVATE KEY-----
"""


class ResourceReleaseTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(); self.root = pathlib.Path(self.tmp.name)
        self.manifest = {'schemaVersion': 2, 'abi': 'arm64-v8a', 'bundleId': '1' * 64,
            'resources': [{'name': n, 'sha256': hashlib.sha256(b'payload').hexdigest(), 'sizeBytes': 7,
                'url': f'https://github.com/owner/public/releases/download/runtime-{"1" * 64}-arm64-v8a/{n}'}
                for n in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin')]}
        for entry in self.manifest['resources']: (self.root / entry['name']).write_bytes(b'payload')
    def tearDown(self): self.tmp.cleanup()

    def test_existing_assets_must_match_size_and_digest_without_replacement(self):
        release.verify_local(self.manifest, self.root)
        (self.root / 'codex.bin').write_bytes(b'changed')
        with self.assertRaisesRegex(ValueError, 'checksum'): release.verify_local(self.manifest, self.root)
        (self.root / 'codex.bin').unlink()
        with self.assertRaises(FileNotFoundError): release.verify_local(self.manifest, self.root)

    def test_manifest_urls_are_immutable_public_release_urls_for_expected_repository(self):
        self.assertEqual('runtime-' + '1' * 64 + '-arm64-v8a', release.release_tag(self.manifest, 'owner/public'))
        for url in ['http://github.com/resource', 'https://example.com/resource',
                    'https://github.com/owner/public/releases/download/latest/rootfs.bin']:
            self.manifest['resources'][0]['url'] = url
            with self.assertRaises(ValueError): release.release_tag(self.manifest, 'owner/public')

    def test_publication_refuses_changed_existing_bytes_before_uploading_anything(self):
        calls = []
        def gh(args, **kwargs):
            calls.append(args)
            if 'view' in args:
                return SimpleNamespace(returncode=0, stdout=json.dumps({'isDraft': False,
                    'assets': [{'name': 'rootfs.bin'}]}))
            if 'download' in args:
                directory = pathlib.Path(args[args.index('--dir') + 1])
                (directory / 'rootfs.bin').write_bytes(b'changed')
                return SimpleNamespace(returncode=0)
            self.fail('publication mutated release before verifying existing asset')
        with patch.object(release.subprocess, 'run', side_effect=gh):
            with self.assertRaisesRegex(ValueError, 'checksum'):
                release.publish(self.manifest, self.root, 'owner/public', 'commit')
        self.assertEqual(2, len(calls))
        self.assertFalse(any('--clobber' in call for call in calls))

    def test_anonymous_https_gate_rejects_404_wrong_hash_oversize_and_downgrade(self):
        cert = self.root / 'cert.pem'; key = self.root / 'key.pem'
        cert.write_text(CERT); key.write_text(KEY)
        requests = []; mode = ['ok']
        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, *args): pass
            def do_GET(self):
                requests.append(dict(self.headers))
                if mode[0] == '404': self.send_error(404); return
                if mode[0] == 'redirect':
                    self.send_response(302); self.send_header('Location', 'http://localhost/forbidden'); self.end_headers(); return
                self.send_response(200); self.end_headers()
                self.wfile.write({'ok': b'payload', 'hash': b'changed', 'oversize': b'payload!'}.get(mode[0], b''))
        server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER); tls.load_cert_chain(cert, key)
        server.socket = tls.wrap_socket(server.socket, server_side=True)
        thread = threading.Thread(target=server.serve_forever, daemon=True); thread.start()
        client = release.anonymous_opener(ssl.create_default_context(cafile=str(cert)))
        entry = dict(self.manifest['resources'][0], url=f'https://localhost:{server.server_port}/rootfs.bin')
        try:
            release.verify_public_resource(entry, opener=client)
            self.assertNotIn('Authorization', requests[0]); self.assertNotIn('Cookie', requests[0])
            for failure in ('404', 'hash', 'oversize', 'redirect'):
                mode[0] = failure
                with self.subTest(failure=failure), self.assertRaises((ValueError, urllib.error.HTTPError)):
                    release.verify_public_resource(entry, opener=client)
        finally: server.shutdown(); server.server_close(); thread.join(5)


if __name__ == '__main__': unittest.main()
