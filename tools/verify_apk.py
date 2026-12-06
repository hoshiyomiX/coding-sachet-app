#!/usr/bin/env python3
"""Fail CI on mismatched APK ABI, guest runtime, or bundled native checksums."""
import argparse
import hashlib
import io
import json
import struct
import tarfile
import zipfile


def verify(path, abi, build_number):
    machine = {'arm64-v8a': 183, 'x86_64': 62}[abi]
    with zipfile.ZipFile(path) as apk:
        native = [n for n in apk.namelist() if n.startswith('lib/') and n.endswith('.so')]
        assert native and {n.split('/')[1] for n in native} == {abi}, 'Mixed or absent native ABI'
        manifest = json.loads(apk.read('assets/runtime/manifest.json'))
        assert manifest['_abi'] == abi
        for name, checksum in manifest.items():
            if name.startswith('_'):
                continue
            entry = 'lib/' + abi + '/' + name if name.endswith('.so') else 'assets/runtime/' + name
            data = apk.read(entry)
            assert hashlib.sha256(data).hexdigest() == checksum, 'Checksum mismatch: ' + name
            if name.endswith('.so'):
                assert data[:4] == b'\x7fELF' and struct.unpack_from('<H', data, 18)[0] == machine, 'Wrong ELF ABI: ' + name
        with tarfile.open(fileobj=io.BytesIO(apk.read('assets/runtime/codex.tar.gz')), mode='r:gz') as archive:
            binary = next(m for m in archive if m.isfile() and m.name.split('/')[-1] == manifest['_codexBinary'])
            with archive.extractfile(binary) as f:
                header = f.read(20)
            assert header[:4] == b'\x7fELF' and struct.unpack_from('<H', header, 18)[0] == machine, 'Wrong Codex ABI'
        with tarfile.open(fileobj=io.BytesIO(apk.read('assets/runtime/rootfs.tar.gz')), mode='r:gz') as archive:
            shell = next(m for m in archive if m.isfile() and m.name.removeprefix('./') == 'usr/bin/dash')
            with archive.extractfile(shell) as f:
                header = f.read(20)
            assert header[:4] == b'\x7fELF' and struct.unpack_from('<H', header, 18)[0] == machine, 'Wrong rootfs ABI'
    metadata = json.loads(path.with_name('output-metadata.json').read_text())
    output = next(e for e in metadata['elements'] if e['outputFile'] == path.name)
    assert output['versionCode'] == int(build_number)
    assert output['versionName'] == '0.1.0-dev.' + str(build_number)
    print(f'PASS APK native ABI, Codex ABI, runtime checksums, and version: {abi} #{build_number}')


if __name__ == '__main__':
    import pathlib
    parser = argparse.ArgumentParser()
    parser.add_argument('apk', type=pathlib.Path)
    parser.add_argument('--abi', required=True, choices=('arm64-v8a', 'x86_64'))
    parser.add_argument('--build-number', required=True, type=int)
    args = parser.parse_args()
    verify(args.apk, args.abi, args.build_number)
