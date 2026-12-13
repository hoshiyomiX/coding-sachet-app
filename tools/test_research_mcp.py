import io
import json
from pathlib import Path
import socket
import subprocess
import sys
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name('runtime_mcp') / 'research.py'
URL = 'https://source.example/article'


def rpc(method, **params):
    return {'jsonrpc': '2.0', 'id': 1, 'method': method, 'params': params}


def response(body=b'', mime='text/html', status=200, location=None):
    headers = f'HTTP/1.1 {status} Fixture\r\nContent-Type: {mime}\r\n'
    if location:
        headers += f'Location: {location}\r\n'
    return headers.encode() + b'\r\n' + body


class ResearchTests(unittest.TestCase):
    def test_standalone_stdio_without_search(self):
        messages = [rpc('initialize', protocolVersion='2025-06-18'),
                    {'jsonrpc': '2.0', 'method': 'notifications/initialized'},
                    rpc('tools/list'), rpc('tools/call', name='search_web', arguments={'query': 'fixture'}),
                    rpc('ping')]
        process = subprocess.run([sys.executable, '-IB', str(SCRIPT)], env={}, timeout=5,
                                 input=''.join(json.dumps(m) + '\n' for m in messages),
                                 capture_output=True, text=True)
        self.assertEqual(process.returncode, 0, process.stderr)
        self.assertEqual(process.stderr, '')
        init, listing, search, ping = [json.loads(line)['result'] for line in process.stdout.splitlines()]
        self.assertEqual(init['protocolVersion'], '2025-06-18')
        self.assertIn('tools', init['capabilities'])
        self.assertEqual({tool['name'] for tool in listing['tools']}, {'read_page', 'search_web'})
        self.assertTrue(search['isError'])
        self.assertIn('Pencarian belum dikonfigurasi', search['content'][0]['text'])
        self.assertEqual(ping, {})

    def setUp(self):
        self.responses = []
        self.requests = []
        self.addresses = ['93.184.216.34']
        self.connect_error = None

    def call(self, name='read_page', error=None, **args):
        from runtime_mcp import research

        records = [(socket.AF_INET, socket.SOCK_STREAM, 6, '', (ip, 443)) for ip in self.addresses]
        with patch.object(research.os, 'environ', {'BRAVE_API_KEY': 'synthetic'} if name == 'search_web' else {}), \
                patch('socket.getaddrinfo', return_value=records), patch('socket.socket') as sock, \
                patch('ssl.create_default_context') as context:
            sock.return_value.connect.side_effect = self.connect_error
            tls = context.return_value.wrap_socket.return_value
            tls.makefile.side_effect = lambda *a, **kw: io.BytesIO(self.responses.pop(0))
            tls.sendall.side_effect = self.requests.append
            reply = research.dispatch(rpc('tools/call', name=name, arguments=args))['result']
            for connect in sock.return_value.connect.call_args_list:
                self.assertEqual(connect.args[0], ('93.184.216.34', 443))
            if self.requests and name == 'read_page' and not error:
                self.assertEqual(context.return_value.wrap_socket.call_args.kwargs['server_hostname'], 'source.example')
        self.assertEqual(reply['isError'], bool(error), reply)
        text = reply['content'][0]['text']
        self.assertLessEqual(len(text), 16000)
        self.assertNotIn('synthetic', text)
        payload = json.loads(text)
        self.assertEqual(payload.get('error'), error)
        return payload

    def test_search_then_read_two_distinct_sources(self):
        first = {'url': URL, 'title': 'One', 'description': '<strong>Snippet</strong> only'}
        second = dict(first, url=URL + '2', title='Two')
        body = {'web': {'results': [first, dict(first, url=URL + '#top'), second]}}
        self.responses = [response(json.dumps(body).encode(), 'application/json'),
                          response(status=302, location='/final'),
                          response(b'<title>A &amp; B</title><style>bad</style><p>Real <b>quote</b>.</p><script>bad</script>'),
                          response(b'Second quote.', 'text/plain')]
        hits = self.call('search_web', query='a & b', limit=2)['results']
        self.assertEqual([hit['url'] for hit in hits], [URL, URL + '2'])
        self.assertEqual(hits[0]['snippet'], 'Snippet only')
        self.assertIn(b'q=a+%26+b', self.requests[0])
        self.assertIn(b'X-Subscription-Token: synthetic', self.requests[0])
        one, two = [self.call(url=hit['url']) for hit in hits]
        self.assertEqual(one['url'], 'https://source.example/final')
        self.assertEqual(one['title'], 'A & B')
        self.assertEqual(one['text'], 'Real quote.')
        self.assertEqual(two['text'], 'Second quote.')
        self.assertRegex(two['fetched_at'], r'^\d{4}-\d\d-\d\dT')
        self.assertNotIn(b'synthetic', b''.join(self.requests[1:]))

    def test_empty_distinct_from_absent_or_null(self):
        for web in ({}, {'results': None}, {'results': []}):
            self.responses = [response(json.dumps({'web': web}).encode(), 'application/json')]
            result = self.call('search_web', query='example', error='results_unavailable' if web.get('results') is None else None)
            self.assertEqual(result.get('results'), web.get('results'))

    def test_invalid_input_prevents_requests(self):
        for limit in (0, 6, True, '1'):
            self.call('search_web', query='example', limit=limit, error='invalid_arguments')
        for url in ('http://source.example', 'https://user@source.example', 'file:///tmp/a'):
            self.call(url=url, error='unsafe_url')
        self.addresses.append('127.0.0.1')
        self.call(url=URL, error='unsafe_url')
        self.assertFalse(self.requests)

    def test_redirect_revalidation_and_limits(self):
        self.responses = [response(status=301, location='https://[::1]/')]
        self.call(url=URL, error='unsafe_url')
        self.responses = [response(status=302, location='/loop')] * 4
        self.call(url=URL, error='redirect_limit')
        self.responses = [response(status=302, location=URL)]
        self.call('search_web', query='example', error='provider_redirect')
        self.assertEqual(len(self.requests), 6)

    def test_read_failures_and_bounds(self):
        for raw, error in [(response(status=403), 'forbidden'), (response(status=429), 'rate_limited'),
                           (response(status=500), 'http_error'), (response(mime='image/png'), 'unsupported_content'),
                           (response(b'<script>render()</script>'), 'javascript_required'),
                           (response(b'x' * 1100000), 'too_large')]:
            self.responses = [raw]
            self.call(url=URL, error=error)
        self.responses = [response(b'x' * 25000)]
        self.assertTrue(self.call(url=URL)['truncated'])


    def test_timeout_is_sanitized(self):
        self.connect_error = TimeoutError('synthetic')
        self.call(url=URL, error='timeout')

    def test_search_quota_and_rejection(self):
        for status, code in ((429, 'rate_limited'), (403, 'forbidden')):
            self.responses = [response(b'synthetic', status=status)]
            result = self.call('search_web', query='example', error=code)
            self.assertEqual(result['status'], status)
