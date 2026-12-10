#!/usr/bin/env python3
"""Fail CI on mismatched APK ABI, guest runtime, or bundled native checksums."""
import argparse
import hashlib
import io
import json
import os
import pathlib
import re
import shutil
import struct
import subprocess
import tarfile
import zipfile


def manifest_version(path, aapt2=None):
    """Delegate compiled XML decoding to the Android SDK instead of a second parser."""
    if aapt2 is None:
        aapt2 = os.environ.get('AAPT2') or shutil.which('aapt2')
        if not aapt2:
            sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
            if sdk: aapt2 = str(pathlib.Path(sdk) / 'build-tools/35.0.0/aapt2')
    if not aapt2:
        raise RuntimeError('Android SDK aapt2 is required; set AAPT2 or pass --aapt2')
    try:
        result = subprocess.run([str(aapt2), 'dump', 'badging', str(path)],
                                check=True, capture_output=True, text=True, timeout=30)
    except (subprocess.CalledProcessError, subprocess.TimeoutExpired) as error:
        raise AssertionError('Cannot decode the APK binary manifest with aapt2') from error
    packages = [line for line in result.stdout.splitlines() if line.startswith('package: ')]
    assert len(packages) == 1, 'Missing or ambiguous manifest package'
    code = re.findall(r"(?:^| )versionCode='([0-9]+)'", packages[0])
    name = re.findall(r"(?:^| )versionName='([^']*)'", packages[0])
    assert len(code) == len(name) == 1, 'Missing or ambiguous manifest versions'
    return int(code[0]), name[0]


def verify(path, abi, build_number, aapt2=None):
    machine = {'arm64-v8a': 183, 'x86_64': 62}[abi]
    with zipfile.ZipFile(path) as apk:
        assert apk.namelist().count('AndroidManifest.xml') == 1, 'Missing or duplicate Android manifest'
        assert 0 < apk.getinfo('AndroidManifest.xml').file_size <= 2 * 1024 * 1024, 'Manifest exceeds 2 MiB'
        code, name = manifest_version(path, aapt2)
        assert code == int(build_number), 'APK manifest versionCode mismatch'
        assert name == '0.1.0-dev.' + str(build_number), 'APK manifest versionName mismatch'
        native = [n for n in apk.namelist() if n.startswith('lib/') and n.endswith('.so')]
        assert native and {n.split('/')[1] for n in native} == {abi}, 'Mixed or absent native ABI'
        manifest = json.loads(apk.read('assets/runtime/manifest.json'))
        assert manifest['_abi'] == abi
        assert 'code-mode-host.bin' in manifest, 'Missing Code Mode host payload'
        for name, checksum in manifest.items():
            if name.startswith('_'):
                continue
            entry = 'lib/' + abi + '/' + name if name.endswith('.so') else 'assets/runtime/' + name
            data = apk.read(entry)
            assert hashlib.sha256(data).hexdigest() == checksum, 'Checksum mismatch: ' + name
            if name.endswith('.so'):
                assert data[:4] == b'\x7fELF' and struct.unpack_from('<H', data, 18)[0] == machine, 'Wrong ELF ABI: ' + name
        for payload, executable in [('codex.bin', manifest['_codexBinary']),
                                    ('code-mode-host.bin', 'codex-code-mode-host-' + manifest['_codexBinary'].removeprefix('codex-'))]:
            with tarfile.open(fileobj=io.BytesIO(apk.read('assets/runtime/' + payload)), mode='r:gz') as archive:
                binary = next(m for m in archive if m.isfile() and m.name.split('/')[-1] == executable)
                with archive.extractfile(binary) as f:
                    header = f.read(20)
                assert binary.mode & 0o111, 'Non-executable runtime binary: ' + executable
                assert header[:6] == b'\x7fELF\x02\x01' and struct.unpack_from('<H', header, 18)[0] == machine, 'Wrong runtime ABI: ' + executable
        with tarfile.open(fileobj=io.BytesIO(apk.read('assets/runtime/rootfs.bin')), mode='r:gz') as archive:
            shell = next(m for m in archive if m.isfile() and m.name.removeprefix('./') == 'usr/bin/dash')
            with archive.extractfile(shell) as f:
                header = f.read(20)
            assert header[:4] == b'\x7fELF' and struct.unpack_from('<H', header, 18)[0] == machine, 'Wrong rootfs ABI'
    metadata = json.loads(path.with_name('output-metadata.json').read_text())
    output = next(e for e in metadata['elements'] if e['outputFile'] == path.name)
    assert output['versionCode'] == int(build_number)
    assert output['versionName'] == '0.1.0-dev.' + str(build_number)
    print(f'PASS APK native ABI, Codex ABI, runtime checksums, binary manifest and metadata versions: {abi} #{build_number}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('apk', type=pathlib.Path)
    parser.add_argument('--abi', required=True, choices=('arm64-v8a', 'x86_64'))
    parser.add_argument('--build-number', required=True, type=int)
    parser.add_argument('--aapt2', help='Android SDK aapt2 executable (defaults to AAPT2/PATH/SDK build-tools 35.0.0)')
    args = parser.parse_args()
    verify(args.apk, args.abi, args.build_number, args.aapt2)
