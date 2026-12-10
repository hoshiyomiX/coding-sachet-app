#!/usr/bin/env python3
"""Validate prepared APK inputs without downloading or changing runtime assets."""
import argparse
import hashlib
import json
import pathlib
import re
import struct

NATIVE = ('libproot.so', 'libproot-loader.so', 'libtalloc.so', 'libandroid-shmem.so')
ARCH = {'arm64-v8a': ('aarch64', 183), 'x86_64': ('x86_64', 62)}


def validate(root, abi):
    root = pathlib.Path(root)
    arch, machine = ARCH[abi]
    assets = root / 'app/src/main/assets/runtime'
    native = root / 'app/src/main/jniLibs' / abi
    manifest = json.loads((assets / 'manifest.json').read_text())
    required = {'_abi', '_codexBinary', 'rootfs.bin', 'codex.bin', 'code-mode-host.bin', *NATIVE}
    if set(manifest) != required:
        raise ValueError('manifest must contain exactly the ABI, Codex binary and seven payload checksums')
    if manifest['_abi'] != abi or manifest['_codexBinary'] != f'codex-{arch}-unknown-linux-musl':
        raise ValueError('manifest ABI or Codex binary does not match runtimeAbi')
    lock = json.loads((root / ('runtime-lock.json' if abi == 'arm64-v8a' else 'runtime-lock-x86_64.json')).read_text())
    for name in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin', *NATIVE):
        expected = manifest[name]
        if not isinstance(expected, str) or not re.fullmatch('[0-9a-f]{64}', expected):
            raise ValueError('invalid SHA256: ' + name)
        path = (native if name in NATIVE else assets) / name
        if not path.is_file() or path.stat().st_size == 0:
            raise ValueError('missing or empty runtime input: ' + str(path))
        with path.open('rb') as source:
            header = source.read(20)
            source.seek(0)
            actual = hashlib.file_digest(source, 'sha256').hexdigest()
        if actual != expected:
            raise ValueError('checksum mismatch: ' + name)
        if name in NATIVE:
            if len(header) < 20 or header[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', header, 18)[0] != machine:
                raise ValueError('wrong native ELF ABI: ' + name)
        elif expected != lock[name.removesuffix('.bin')]['sha256']:
            raise ValueError('archive differs from pinned runtime lock: ' + name)
    for name in ('rootfs.tar.gz', 'codex.tar.gz'):
        if (assets / name).exists():
            raise ValueError('obsolete compressed asset: ' + name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root', type=pathlib.Path, default=pathlib.Path(__file__).resolve().parents[1])
    parser.add_argument('--abi', choices=ARCH, required=True)
    args = parser.parse_args()
    try:
        validate(args.root, args.abi)
    except (OSError, ValueError, KeyError, TypeError) as error:
        parser.exit(1, f'Runtime assets invalid: {error}\nRun python3 tools/prepare_runtime.py --abi {args.abi} before building an APK.\n')
    print('PASS prepared runtime asset contract: ' + args.abi)


if __name__ == '__main__':
    main()
