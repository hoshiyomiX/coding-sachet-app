#!/usr/bin/env python3
"""Decode CI signing material into a private runner-temporary file."""
import argparse
import base64
import binascii
import os
import pathlib
import sys


def prepare(output):
    names = ('ANDROID_KEYSTORE_BASE64', 'ANDROID_KEYSTORE_PASSWORD',
             'ANDROID_KEY_ALIAS', 'ANDROID_KEY_PASSWORD')
    missing = [name for name in names if not os.environ.get(name)]
    if missing:
        raise ValueError('Missing required signing secrets: ' + ', '.join(missing))
    try:
        data = base64.b64decode(''.join(os.environ['ANDROID_KEYSTORE_BASE64'].split()), validate=True)
    except (ValueError, binascii.Error):
        raise ValueError('Invalid base64 release keystore') from None
    if not data:
        raise ValueError('Release keystore is empty')
    descriptor = os.open(output, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    try:
        with os.fdopen(descriptor, 'wb') as target:
            target.write(data)
    except BaseException:
        output.unlink(missing_ok=True)
        raise


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--output', type=pathlib.Path, required=True)
    args = parser.parse_args()
    try:
        prepare(args.output)
    except (ValueError, OSError) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1)
