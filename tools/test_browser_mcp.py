import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import unittest
import uuid


SCRIPT = Path(__file__).with_name('runtime_mcp') / 'browser.py'


class BrowserMcpTest(unittest.TestCase):
    def setUp(self):
        self.server = socket.socket(socket.AF_UNIX)
        self.addCleanup(self.server.close)
        name = 'preview-' + uuid.uuid4().hex
        self.server.bind('\0' + name)
        self.server.listen()
        self.server.settimeout(2)
        self.proc = subprocess.Popen([sys.executable, '-I', str(SCRIPT)], env={
            **os.environ, 'SACHET_BROWSER_SOCKET': name, 'SACHET_BROWSER_TOKEN': 'test-secret'
        }, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True)
        self.addCleanup(self.proc.communicate, timeout=3)

    def send(self, method, params=None, ident=1):
        request = dict(jsonrpc='2.0', method=method, params=params or {})
        if ident is not None:
            request['id'] = ident
        self.proc.stdin.write(json.dumps(request) + '\n')
        self.proc.stdin.flush()

    def receive(self):
        line = self.proc.stdout.readline()
        self.assertTrue(line, 'stdio server exited')
        self.assertNotIn('test-secret', line)
        return json.loads(line)['result']

    def test_offline_discovery(self):
        self.send('initialize', {'protocolVersion': '2025-06-18'})
        self.assertIn('tools', self.receive()['capabilities'])
        self.send('notifications/initialized', ident=None)
        self.send('tools/list')
        self.assertEqual({t['name'] for t in self.receive()['tools']},
                         {'browser_' + s for s in 'open snapshot click fill wait_for screenshot close'.split()})

    def test_private_channel_and_image(self):
        self.send('tools/call', dict(name='browser_screenshot'))
        with self.server.accept()[0] as peer:
            request = json.loads(peer.recv(4096))
            self.assertEqual(request['token'], 'test-secret')
            self.assertEqual(request['name'], 'browser_screenshot')
            peer.sendall(b'{"title":"Example","image":"aW1hZ2U="}\n')
        result = self.receive()
        self.assertEqual(result['content'][1], dict(type='image', mimeType='image/png', data='aW1hZ2U='))
        self.assertEqual(json.loads(result['content'][0]['text']), {'title': 'Example'})

    def test_dev_target_is_a_session_alias(self):
        self.send('tools/call', dict(name='browser_open', arguments={'url': 'dev/'}))
        with self.server.accept()[0] as peer:
            self.assertEqual(json.loads(peer.recv(4096))['arguments'], {'url': 'dev/'})
            peer.sendall(b'{"error":"dev_unavailable"}\n')
        self.assertTrue(self.receive()['isError'])

    def test_cancel_disconnects_pending_wait(self):
        self.send('tools/call', dict(name='browser_wait_for', arguments={'text': 'ready'}))
        with self.server.accept()[0] as peer:
            peer.settimeout(2)
            self.assertTrue(peer.recv(4096))
            self.send('notifications/cancelled', {'requestId': 1}, None)
            self.assertEqual(peer.recv(1), b'')
        self.send('ping', ident=2)
        self.assertEqual(self.receive(), {})

    def test_timeout_and_unavailable(self):
        self.send('tools/call', dict(name='browser_wait_for', arguments={'text': 'ready', 'timeout_ms': 100}))
        with self.server.accept()[0]:
            self.assertIn('timeout', self.receive()['content'][0]['text'])
        self.server.close()
        self.send('tools/call', dict(name='browser_snapshot'))
        self.assertIn('unavailable', self.receive()['content'][0]['text'])

    def test_invalid_argument_never_reaches_bridge(self):
        for name, args in [('click', {}), ('open', {'url': 'file:///etc'}), ('fill', {'ref': 'r'}),
                           ('wait_for', {}), ('snapshot', {'script': 'x'})]:
            self.send('tools/call', dict(name='browser_' + name, arguments=args))
            self.assertIn('invalid_arguments', self.receive()['content'][0]['text'])
