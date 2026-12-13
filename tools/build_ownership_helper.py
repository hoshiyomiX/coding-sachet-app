"""Build the APK-owned metadata executable separately from verified runtime inputs."""
import argparse
import os
import pathlib
import shutil
import shlex
import subprocess

ROOT = pathlib.Path(__file__).resolve().parents[1]


def build(abi, output, compiler=None):
    triple = {'arm64-v8a': 'aarch64-linux-android', 'x86_64': 'x86_64-linux-android'}[abi]
    compiler = compiler or os.environ.get('OWNERSHIP_CC')
    if not compiler:
        ndk = os.environ.get('ANDROID_NDK_HOME') or os.environ.get('ANDROID_NDK_ROOT')
        if ndk:
            candidates = list(pathlib.Path(ndk).glob(f'toolchains/llvm/prebuilt/*/bin/{triple}29-clang'))
            compiler = str(candidates[0]) if candidates else None
        elif abi == 'arm64-v8a' and os.uname().machine == 'aarch64':
            compiler = shutil.which('clang')
    if not compiler or not pathlib.Path(compiler).is_file():
        raise ValueError('Android helper compiler unavailable; set ANDROID_NDK_HOME or OWNERSHIP_CC')
    flags = shlex.split(os.environ.get('OWNERSHIP_CFLAGS', ''))
    output = pathlib.Path(output) / abi
    output.mkdir(parents=True, exist_ok=True)
    target = output / 'libsachet_ownership.so'
    temporary = target.with_suffix('.tmp')
    try:
        subprocess.run([compiler, '-D_GNU_SOURCE', '-Wall', '-Wextra', '-Werror', '-O2',
                        '-fPIE', '-pie', '-Wl,-z,relro,-z,now', *flags,
                        str(ROOT / 'app/src/main/cpp/runtime_ownership.c'), '-o', str(temporary)], check=True)
        # Reject a host executable or accidental second ABI before packaging.
        header = temporary.read_bytes()[:20]
        machine = int.from_bytes(header[18:20], 'little')
        if header[:5] != b'\x7fELF\x02' or machine != {'arm64-v8a': 183, 'x86_64': 62}[abi]:
            raise ValueError('Helper compiler produced the wrong Android ABI')
        temporary.chmod(0o755)
        temporary.replace(target)
    finally:
        temporary.unlink(missing_ok=True)
    return target


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--abi', required=True, choices=['arm64-v8a', 'x86_64'])
    parser.add_argument('--output', type=pathlib.Path, required=True)
    args = parser.parse_args()
    print(build(args.abi, args.output))
