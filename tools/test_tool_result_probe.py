import unittest
from tool_result_probe import validate_tool_round_trip


class ToolResultProbeTest(unittest.TestCase):
    def fixture(self, text='MARKER', exit_code=0, call='call_control'):
        events = [{'method': 'item/completed', 'params': {'item': {
            'type': 'commandExecution', 'id': call, 'status': 'completed',
            'aggregatedOutput': text, 'exitCode': exit_code}}}]
        requests = [{'input': [{'type': 'function_call_output', 'call_id': call,
            'output': f'Chunk ID: example\nWall time: 0.0003 seconds\nProcess exited with code {exit_code}\nOriginal token count: 5\nOutput:\n{text}'}]}]
        return events, requests

    def test_requires_result_in_next_request_not_final_answer(self):
        events, requests = self.fixture()
        self.assertEqual('MARKER', validate_tool_round_trip(events, requests, 'MARKER', 0)['stdout'])
        with self.assertRaises(AssertionError):
            validate_tool_round_trip(events, [{'input': [{'type': 'message', 'text': 'MARKER'}]}], 'MARKER', 0)

    def test_rejects_wrong_call_id_and_missing_native_output(self):
        events, requests = self.fixture(call='other')
        events[0]['params']['item']['id'] = 'call_control'
        with self.assertRaises(AssertionError):
            validate_tool_round_trip(events, requests, 'MARKER', 0)
        events, requests = self.fixture()
        del events[0]['params']['item']['aggregatedOutput']
        with self.assertRaises(AssertionError):
            validate_tool_round_trip(events, requests, 'MARKER', 0)

    def test_empty_stdout_still_requires_explicit_provider_result(self):
        events, requests = self.fixture(text='')
        events[0]['params']['item']['aggregatedOutput'] = None
        self.assertEqual('', validate_tool_round_trip(events, requests, '', 0)['stdout'])
        requests[0]['input'][0]['output'] = 'Process exited with code 0'
        with self.assertRaises(AssertionError):
            validate_tool_round_trip(events, requests, '', 0)

    def test_nonzero_exit_is_verified_not_counted_as_success(self):
        events, requests = self.fixture(text='FAILURE', exit_code=7)
        self.assertFalse(validate_tool_round_trip(events, requests, 'FAILURE', 7)['commandSucceeded'])
        requests[0]['input'][0]['output'] = 'Process exited with code 0\nFinal output:\nFAILURE'
        with self.assertRaises(AssertionError):
            validate_tool_round_trip(events, requests, 'FAILURE', 7)
