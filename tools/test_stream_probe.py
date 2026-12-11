import http.client
import json
import threading
import unittest

from tools import stream_probe as probe


class StreamingFixtureTest(unittest.TestCase):
    def test_provider_releases_three_distinct_chunks_only_after_observer_acknowledges(self):
        barrier = probe.StreamBarrier()
        server = probe.http.server.ThreadingHTTPServer(('127.0.0.1', 0), probe.Fixture)
        server.stream_barrier = barrier
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        connection = http.client.HTTPConnection('127.0.0.1', server.server_port, timeout=5)
        try:
            connection.request('POST', '/responses', json.dumps({'model': 'fixture', 'stream': True}),
                               {'Content-Type': 'application/json'})
            response = connection.getresponse()
            self.assertEqual(200, response.status)
            chunks = []
            def next_event():
                while True:
                    line = response.readline().decode()
                    self.assertTrue(line, 'fixture closed early')
                    if line.startswith('data: '): return json.loads(line[6:])
            for index in range(3):
                event = next_event()
                while event['type'] != 'response.output_text.delta': event = next_event()
                chunks.append(event['delta'])
                self.assertFalse(barrier.final_sent.is_set())
                self.assertEqual(index + 1, len(barrier.sent_at))
                barrier.release(index + 1)
            event = next_event()
            while event['type'] != 'response.completed': event = next_event()
            self.assertEqual(['SACHET_', 'STREAM_', 'OK'], chunks)
            self.assertEqual(''.join(chunks), event['response']['output'][0]['content'][0]['text'])
            self.assertLessEqual(barrier.sent_at[0], barrier.sent_at[1])
        finally:
            barrier.release_all()
            connection.close()
            server.shutdown(); server.server_close(); thread.join(5)


if __name__ == '__main__': unittest.main()
