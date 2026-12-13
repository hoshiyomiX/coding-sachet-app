"""Validate the public app-server fields consumed by the APK; never modify executables."""
import argparse
import json
import pathlib


class ContractError(ValueError):
    pass


def check_contract(schemas):
    def document(name):
        try:
            return schemas[name]
        except KeyError as error:
            raise ContractError(f'Missing schema: {name}') from error

    def accepts(node, value, doc):
        if '$ref' in node:
            ref = node['$ref']
            if not ref.startswith('#/'):
                raise ContractError(f'Unsupported external reference: {ref}')
            target = doc
            for part in ref[2:].split('/'):
                target = target[part.replace('~1', '/').replace('~0', '~')]
            return accepts(target, value, doc)
        if 'enum' in node and value not in node['enum']:
            return False
        if 'anyOf' in node and not any(accepts(branch, value, doc) for branch in node['anyOf']):
            return False
        if 'oneOf' in node and sum(accepts(branch, value, doc) for branch in node['oneOf']) != 1:
            return False
        if 'const' in node and node['const'] != value:
            return False
        if 'allOf' in node and not all(accepts(branch, value, doc) for branch in node['allOf']):
            return False
        types = node.get('type', [])
        if isinstance(types, str):
            types = [types]
        actual = 'null' if value is None else 'boolean' if isinstance(value, bool) else 'string' if isinstance(value, str) else 'object' if isinstance(value, dict) else 'array' if isinstance(value, list) else 'integer'
        if types and actual not in types:
            return False
        if isinstance(value, dict):
            props = node.get('properties', {})
            if any(key not in value for key in node.get('required', [])):
                return False
            if node.get('additionalProperties') is False and any(key not in props for key in value):
                return False
            return all(accepts(props[key], item, doc) for key, item in value.items() if key in props)
        if isinstance(value, list) and 'items' in node:
            return all(accepts(node['items'], item, doc) for item in value)
        return True

    def field(name, key, value):
        doc = document(name)
        prop = doc.get('properties', {}).get(key)
        if prop is None or not accepts(prop, value, doc):
            raise ContractError(f'{name}: incompatible {key} for {value!r}')

    for name in ('v2/ThreadStartParams.json', 'v2/ThreadResumeParams.json'):
        field(name, 'approvalPolicy', 'never')
        field(name, 'sandbox', 'danger-full-access')
    field('v2/TurnStartParams.json', 'approvalPolicy', 'never')
    field('v2/TurnStartParams.json', 'sandboxPolicy', {'type': 'dangerFullAccess'})
    for name in ('CommandExecutionRequestApprovalResponse.json', 'FileChangeRequestApprovalResponse.json'):
        field(name, 'decision', 'accept')
    name = 'PermissionsRequestApprovalResponse.json'
    field(name, 'permissions', {'network': {'enabled': True}, 'fileSystem': {'read': ['/workspace'], 'write': ['/workspace']}})
    field(name, 'scope', 'session')
    server = document('ServerRequest.json')
    for method in ('item/commandExecution/requestApproval', 'item/fileChange/requestApproval',
                   'item/permissions/requestApproval'):
        params = {'threadId': 'thread', 'turnId': 'turn', 'itemId': 'item',
                  'startedAtMs': 1, 'cwd': '/workspace'}
        if method == 'item/permissions/requestApproval':
            params['permissions'] = {'network': {'enabled': True}}
        if not accepts(server, {'id': 1, 'method': method, 'params': params}, server):
            raise ContractError(f'ServerRequest.json: incompatible {method}')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--schema-dir', type=pathlib.Path, required=True)
    parser.add_argument('--binary-version', required=True)
    args = parser.parse_args()
    schemas = {str(p.relative_to(args.schema_dir)): json.loads(p.read_text()) for p in args.schema_dir.rglob('*.json')}
    check_contract(schemas)
    print(f'CODEX_EXECUTION_CONTRACT_OK version={args.binary_version}')


if __name__ == '__main__':
    main()
