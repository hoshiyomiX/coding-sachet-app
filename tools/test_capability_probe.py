import unittest

import capability_probe as probe


class CapabilityTests(unittest.TestCase):
    def test_text_output_flattens_response_blocks_without_echoing_other_values(self):
        self.assertEqual(probe.text_output([
            {'type': 'input_text', 'text': 'Wall time: 0.01 seconds\nOutput:'},
            {'type': 'input_text', 'text': 'SHELL_KEY_ABSENT'},
        ]), 'Wall time: 0.01 seconds\nOutput:SHELL_KEY_ABSENT')

    def test_empty_catalog_is_distinct_from_error(self):
        def status(reply):
            return probe.catalog('plugin/list', lambda cursor: reply)['status']

        self.assertEqual(status({'result': {'marketplaces': []}}), 'empty')
        self.assertEqual(status({'result': {'marketplaces': [], 'marketplaceLoadErrors': [{}]}}), 'error')
        self.assertEqual(status({'error': {'code': -32601}}), 'unsupported')
        self.assertEqual(status({'error': {'code': 401}}), 'authRequired')
        self.assertEqual(status({'error': {'code': -32000}}), 'error')
        self.assertEqual(status({'result': {}}), 'error')

    def test_tool_result_matches_next_request(self):
        item = {'type': 'function_call_output', 'call_id': 'fresh', 'output': 'sample'}
        def matches(output):
            return probe.matches({'input': [output]}, 'fresh', 'sample')

        self.assertTrue(matches(item))
        timing = {'type': 'input_text', 'text': 'Wall time: 0.0149 seconds\nOutput:'}
        self.assertTrue(matches(dict(item, output=[timing, {'type': 'input_text', 'text': 'sample'}])))
        self.assertFalse(matches(dict(item, output=[timing, {'type': 'input_text', 'text': 'sample-wrong'}])))
        self.assertFalse(matches(dict(item, call_id='previous')))
        self.assertFalse(matches(dict(item, output='sample-wrong')))
        self.assertFalse(matches(dict(item, type='message', role='assistant')))
        self.assertFalse(matches({'status': 'completed', 'call_id': 'fresh'}))

    def test_missing_web_result_is_not_empty(self):
        self.assertEqual(probe.web_status({'status': 'completed'}), 'notExposed')
        self.assertEqual(probe.web_status({'results': None}), 'notExposed')
        self.assertEqual(probe.web_status({'results': []}), 'empty')
        self.assertEqual(probe.web_status({'results': [{'title': 'sample'}]}), 'present')

    def test_repeated_cursor_stops(self):
        pages = iter([{'data': [1], 'nextCursor': 'a'}, {'data': [2], 'nextCursor': 'a'}])
        report = probe.catalog('app/list', lambda cursor: {'result': next(pages)})
        self.assertEqual(report['status'], 'partial')
        self.assertEqual(report['reason'], 'repeatedCursor')
        self.assertEqual(report['count'], 2)
