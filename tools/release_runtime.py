#!/usr/bin/env python3
"""Publish immutable runtime assets, then verify their anonymous HTTPS bytes."""
import argparse
import hashlib
import json
import pathlib
import re
import ssl
import subprocess
import tempfile
import urllib.parse
import urllib.request
import urllib.error

NAMES = {'rootfs.bin', 'codex.bin', 'code-mode-host.bin'}


def release_tag(manifest, repository):
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', repository): raise ValueError('invalid repository')
    if manifest.get('schemaVersion') != 2 or manifest.get('abi') not in ('arm64-v8a', 'x86_64'):
        raise ValueError('invalid runtime schema/ABI')
    if not re.fullmatch('[0-9a-f]{64}', manifest.get('bundleId', '')): raise ValueError('invalid bundleId')
    tag = 'runtime-' + manifest['bundleId'] + '-' + manifest['abi']
    entries = manifest.get('resources', [])
    if len(entries) != 3 or {e['name'] for e in entries} != NAMES: raise ValueError('invalid resource names')
    for entry in entries:
        if (not re.fullmatch('[0-9a-f]{64}', entry.get('sha256', '')) or type(entry.get('sizeBytes')) is not int
                or entry['sizeBytes'] <= 0): raise ValueError('invalid resource pin')
        if entry.get('url') != f'https://github.com/{repository}/releases/download/{tag}/{entry["name"]}':
            raise ValueError('resource URL does not match immutable public release')
    return tag


def verify_local(manifest, directory):
    for entry in manifest['resources']:
        path = pathlib.Path(directory) / entry['name']
        with path.open('rb') as source: digest = hashlib.file_digest(source, 'sha256').hexdigest()
        if path.stat().st_size != entry['sizeBytes'] or digest != entry['sha256']:
            raise ValueError('resource checksum/size mismatch: ' + entry['name'])


def https_url(url):
    parsed = urllib.parse.urlsplit(url)
    if parsed.scheme != 'https' or not parsed.hostname or parsed.username is not None or parsed.password is not None:
        raise ValueError('resource requires anonymous HTTPS')


class HTTPSRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, response, code, message, headers, newurl):
        try: https_url(newurl)
        except ValueError:
            response.close()
            raise
        return super().redirect_request(request, response, code, message, headers, newurl)


def anonymous_opener(context=None):
    # No GitHub token, provider client, cookie jar, netrc or environment proxy.
    return urllib.request.build_opener(urllib.request.ProxyHandler({}), HTTPSRedirect(),
                                      urllib.request.HTTPSHandler(context=context or ssl.create_default_context()))


def verify_public_resource(entry, opener=None):
    https_url(entry['url'])
    digest = hashlib.sha256(); count = 0
    request = urllib.request.Request(entry['url'], headers={'Accept-Encoding': 'identity'})
    try: response = (opener or anonymous_opener()).open(request, timeout=60)
    except urllib.error.HTTPError as error:
        error.close()
        raise
    with response:
        https_url(response.url)
        while block := response.read(65536):
            count += len(block)
            if count > entry['sizeBytes']: raise ValueError('resource exceeds pinned size: ' + entry['name'])
            digest.update(block)
    if count != entry['sizeBytes'] or digest.hexdigest() != entry['sha256']:
        raise ValueError('public resource checksum/size mismatch: ' + entry['name'])


def publish(manifest, directory, repository, target):
    tag = release_tag(manifest, repository); verify_local(manifest, directory)
    command = ['gh', 'release']
    view = subprocess.run(command + ['view', tag, '--repo', repository, '--json', 'assets,isDraft'],
                          capture_output=True, text=True)
    if view.returncode:
        if 'HTTP 404' not in view.stderr and 'release not found' not in view.stderr.lower():
            raise RuntimeError('cannot determine existing runtime release: ' + view.stderr)
        subprocess.run(command + ['create', tag, '--repo', repository, '--target', target, '--prerelease',
            '--latest=false', '--title', tag, '--notes', 'Immutable runtime resources; retained for older APKs.',
            *[str(pathlib.Path(directory) / e['name']) for e in manifest['resources']]], check=True)
    else:
        metadata = json.loads(view.stdout)
        if metadata['isDraft']: raise ValueError('existing runtime release must be public, not draft')
        names = {e['name'] for e in metadata['assets']}
        # Never replace an existing asset. Re-run may fill a partially uploaded release.
        with tempfile.TemporaryDirectory(prefix='existing-runtime-') as temporary:
            for entry in manifest['resources']:
                if entry['name'] in names:
                    subprocess.run(command + ['download', tag, '--repo', repository, '--pattern', entry['name'],
                                              '--dir', temporary], check=True)
                    verify_local({'resources': [entry]}, temporary)
            for entry in manifest['resources']:
                if entry['name'] not in names:
                    subprocess.run(command + ['upload', tag, '--repo', repository,
                                              str(pathlib.Path(directory) / entry['name'])], check=True)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('manifest', type=pathlib.Path)
    parser.add_argument('--repository', required=True)
    parser.add_argument('--publish-from', type=pathlib.Path)
    parser.add_argument('--target')
    args = parser.parse_args()
    manifest = json.loads(args.manifest.read_text()); release_tag(manifest, args.repository)
    if args.publish_from:
        if not args.target: parser.error('--target is required for publication')
        publish(manifest, args.publish_from, args.repository, args.target)
    for entry in manifest['resources']:
        verify_public_resource(entry)
        print('PASS anonymous HTTPS resource:', manifest['abi'], entry['name'], flush=True)


if __name__ == '__main__': main()
