import copy
import pathlib
import unittest

from check_codex_execution_contract import check_contract, ContractError


SCHEMA = pathlib.Path(__file__).resolve().parents[1] / '.runtime/task5-schema-guest/tmp/schema'


class ExecutionContractTest(unittest.TestCase):
    def setUp(self):
        approval = {'oneOf': [{'enum': ['on-request', 'never']}, {'type': 'object'}]}
        thread = {'properties': {'approvalPolicy': {'$ref': '#/definitions/AskForApproval'},
                                 'sandbox': {'enum': ['read-only', 'danger-full-access']}},
                  'definitions': {'AskForApproval': approval}}
        self.schemas = {name: copy.deepcopy(thread) for name in ('v2/ThreadStartParams.json', 'v2/ThreadResumeParams.json')}
        self.schemas['v2/TurnStartParams.json'] = {'properties': {
            'approvalPolicy': {'enum': ['never']}, 'sandboxPolicy': {'oneOf': [
                {'type': 'object', 'properties': {'type': {'enum': ['dangerFullAccess']}}, 'required': ['type']}]}}}
        for name in ('CommandExecutionRequestApprovalResponse.json', 'FileChangeRequestApprovalResponse.json'):
            self.schemas[name] = {'properties': {'decision': {'enum': ['accept', 'decline']}}}
        self.schemas['PermissionsRequestApprovalResponse.json'] = {'properties': {
            'permissions': {'type': 'object'}, 'scope': {'enum': ['turn', 'session']}}}
        self.schemas['ServerRequest.json'] = {'oneOf': [
            {'type': 'object', 'properties': {'method': {'enum': [method]},
              'id': {'type': 'integer'}, 'params': {'type': 'object'}}, 'required': ['method', 'id', 'params']}
            for method in ('item/commandExecution/requestApproval', 'item/fileChange/requestApproval',
                           'item/permissions/requestApproval')]}

    def test_removed_approval_method_is_incompatible(self):
        self.schemas['ServerRequest.json']['oneOf'].pop()
        with self.assertRaisesRegex(ContractError, 'item/permissions/requestApproval'):
            check_contract(self.schemas)

    def test_oneof_overlapping_alternatives_do_not_accept_invalid_response(self):
        self.schemas['FileChangeRequestApprovalResponse.json']['properties']['decision'] = {
            'oneOf': [{'type': 'string'}, {'enum': ['accept']}]}
        with self.assertRaisesRegex(ContractError, 'decision'):
            check_contract(self.schemas)

    def test_current_schema_and_additive_changes_pass(self):
        check_contract(self.schemas)
        changed = copy.deepcopy(self.schemas)
        changed['v2/ThreadStartParams.json']['properties']['futureOptionalField'] = {'type': 'string'}
        check_contract(changed)

    def test_missing_policy_field_names_the_failure(self):
        del self.schemas['v2/TurnStartParams.json']['properties']['sandboxPolicy']
        with self.assertRaisesRegex(ContractError, 'sandboxPolicy'):
            check_contract(self.schemas)

    def test_removed_never_enum_is_incompatible(self):
        definition = self.schemas['v2/ThreadStartParams.json']['definitions']['AskForApproval']
        for branch in definition['oneOf']:
            if 'never' in branch.get('enum', []):
                branch['enum'].remove('never')
        with self.assertRaisesRegex(ContractError, 'never'):
            check_contract(self.schemas)

    def test_removed_full_access_enum_is_incompatible(self):
        self.schemas['v2/ThreadResumeParams.json']['properties']['sandbox']['enum'].remove('danger-full-access')
        with self.assertRaisesRegex(ContractError, 'sandbox'):
            check_contract(self.schemas)

    def test_permission_response_must_accept_requested_profile(self):
        del self.schemas['PermissionsRequestApprovalResponse.json']['properties']['permissions']
        with self.assertRaisesRegex(ContractError, 'permissions'):
            check_contract(self.schemas)


if __name__ == '__main__':
    unittest.main()
