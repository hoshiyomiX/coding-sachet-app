"""Behavioral build-contract tests; fixtures are intentionally not runnable tools."""
import hashlib
import io
import os
import pathlib
import tarfile
import tempfile
import unittest
import subprocess
import sys
import json
import concurrent.futures
from unittest.mock import patch

from tools import prepare_runtime as prepare


class PreparationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = pathlib.Path(self.temp.name)

    def builder(self):
        import importlib.util
        self.assertIsNotNone(importlib.util.find_spec('tools.build_runtime_rootfs'),
                             'configured rootfs builder is missing')
        from tools import build_runtime_rootfs
        return build_runtime_rootfs

    def runtime_lock(self):
        return json.loads((pathlib.Path(__file__).resolve().parents[1] / 'runtime-tools-lock.json').read_text())

    def test_locked_host_python_identity_is_enforced(self):
        build = self.builder()
        lock = self.runtime_lock()
        lock['toolchain']['executor']['hostPython']['version'] = '0.0.0'
        self.assertTrue(callable(getattr(build, 'validate_executor', None)), 'locked executor validation is missing')
        with self.assertRaisesRegex(ValueError, 'host Python.*version'):
            build.validate_executor(lock, 'arm64-v8a')

    def test_locked_proot_digest_is_enforced(self):
        build = self.builder()
        lock = self.runtime_lock()
        lock['toolchain']['executor']['proot']['sha256'] = '0' * 64
        self.assertTrue(callable(getattr(build, 'validate_executor', None)), 'locked executor validation is missing')
        with self.assertRaisesRegex(ValueError, 'PRoot.*SHA-256'):
            build.validate_executor(lock, 'arm64-v8a')

    def test_qemu_override_is_rejected_when_lock_disables_qemu(self):
        build = self.builder()
        lock = self.runtime_lock()
        self.assertTrue(callable(getattr(build, 'validate_executor', None)), 'locked executor validation is missing')
        with patch.dict(os.environ, {'RUNTIME_QEMU': '/tmp/unlocked-qemu'}):
            with self.assertRaisesRegex(ValueError, 'QEMU.*disabled'):
                build.validate_executor(lock, 'arm64-v8a')

    def test_optional_qemu_must_match_locked_version_and_digest(self):
        build = self.builder()
        self.assertTrue(callable(getattr(build, 'validate_executor', None)), 'locked executor validation is missing')
        lock = self.runtime_lock()
        qemu = self.root / 'qemu-aarch64'
        qemu.write_text(f'#!{sys.executable}\nprint("qemu-aarch64 version 8.2.0")\n')
        qemu.chmod(0o755)
        pin = lock['toolchain']['executor']['qemu']
        pin.update({'policy': 'optional-pinned', 'version': '8.2.0',
                    'sha256': hashlib.sha256(qemu.read_bytes()).hexdigest()})
        with patch.dict(os.environ, {'RUNTIME_QEMU': str(qemu)}):
            self.assertEqual(build.validate_executor(lock, 'arm64-v8a')['qemu'], str(qemu.resolve()))
            pin['sha256'] = '0' * 64
            with self.assertRaisesRegex(ValueError, 'QEMU SHA-256'):
                build.validate_executor(lock, 'arm64-v8a')

    def test_archive_is_stable_despite_source_time_and_order(self):
        build = self.builder()
        tree = self.root / 'tree'; tree.mkdir()
        (tree / 'z').write_text('last')
        (tree / 'a').write_text('first')
        (tree / 'link').symlink_to('a')
        first = build.archive_rootfs(tree, self.root / 'one.bin')
        os.utime(tree / 'a', (12345, 12345))
        second = build.archive_rootfs(tree, self.root / 'two.bin')
        self.assertEqual(first.read_bytes(), second.read_bytes())
        with tarfile.open(first) as archive:
            self.assertEqual(archive.getnames(), ['a', 'link', 'z'])
            self.assertEqual(archive.getmember('a').uid, 0)
            self.assertEqual(archive.getmember('a').mtime, 0)

    def test_archive_traversal_and_escaping_links_rejected(self):
        build = self.builder()
        for name, link in [('../escape', ''), ('/escape', ''), ('link', '../../escape')]:
            path = self.root / 'bad.tar'
            with tarfile.open(path, 'w') as archive:
                member = tarfile.TarInfo(name)
                if link:
                    member.type = tarfile.SYMTYPE; member.linkname = link
                archive.addfile(member, io.BytesIO())
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, 'archive'):
                build.extract_rootfs(path, self.root / 'out')
        self.assertFalse((self.root / 'escape').exists())

    def test_package_checksum_is_verified_before_extract(self):
        build = self.builder()
        package = self.root / 'package.deb'; package.write_bytes(b'corrupt')
        with self.assertRaisesRegex(ValueError, 'checksum.*git'):
            build.verify_file(package, {'name': 'git', 'sha256': '0' * 64, 'sizeBytes': 7})

    def test_lock_rejects_unpinned_or_wrong_architecture_packages(self):
        build = self.builder()
        lock = {'abi': 'arm64-v8a', 'recipeVersion': 'configured-rootfs-v1',
                'snapshot': 'https://snapshot.ubuntu.com/ubuntu/20261201T000000Z/',
                'baseSha256': '1' * 64, 'toolchain': {'proot': '5.1.0'},
                'packages': [{'name': 'git', 'architecture': 'amd64', 'version': '1',
                              'url': 'https://snapshot.ubuntu.com/ubuntu/20261201T000000Z/package.deb',
                              'sha256': '2' * 64, 'sizeBytes': 1}]}
        with self.assertRaisesRegex(ValueError, 'architecture.*git'):
            build.validate_lock(lock, 'arm64-v8a')
        lock['packages'][0]['architecture'] = 'arm64'
        del lock['packages'][0]['sha256']
        with self.assertRaisesRegex(ValueError, 'git'):
            build.validate_lock(lock, 'arm64-v8a')

    def test_manifest_hashes_outputs_and_identity_ignores_urls(self):
        self.assertTrue(callable(getattr(prepare, 'resource_manifest', None)),
                        'manifest v2 output builder is missing')
        resources = {}
        for name in ('rootfs.bin', 'codex.bin', 'code-mode-host.bin'):
            path = self.root / name; path.write_bytes(name.encode())
            resources[name] = (path, 123)
        native = self.root / 'libproot.so'; native.write_bytes(b'native')
        manifest = prepare.resource_manifest('arm64-v8a', 'recipe-1', resources,
                                             {'libproot.so': native}, ['usr/bin/git'])
        self.assertEqual(manifest['schemaVersion'], 2)
        self.assertEqual(manifest['resources'][0]['sizeBytes'], 10)
        self.assertEqual(manifest['resources'][0]['sha256'], hashlib.sha256(b'rootfs.bin').hexdigest())
        before = manifest['bundleId']
        manifest['resources'][0]['url'] = 'https://other.example/rootfs.bin'
        self.assertEqual(prepare.bundle_id(manifest), before)
        manifest['nativeLibraries'][0]['sha256'] = '0' * 64
        self.assertNotEqual(prepare.bundle_id(manifest), before)

    def test_offline_runner_denies_network_syscalls(self):
        build = self.builder()
        result = subprocess.run([sys.executable, '-c',
                                 'import socket; socket.socket()'],
                                preexec_fn=build.deny_network, capture_output=True, text=True)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn('Operation not permitted', result.stderr)

    def test_offline_filter_blocks_io_uring_network_entrypoints(self):
        build = self.builder()
        for machine in ('aarch64', 'x86_64'):
            with self.subTest(machine=machine):
                self.assertTrue({425, 426, 427}.issubset(set(build.network_syscalls(machine))))

    def test_payload_smoke_rejects_wrong_codex_version(self):
        build = self.builder()
        self.assertTrue(callable(getattr(build, 'smoke_payloads', None)), 'Codex/helper smoke contract missing')
        from unittest.mock import patch
        # Only the slow target execution boundary is replaced; archive unpacking
        # and the version decision use real production code.
        archives = {}
        for name in ('codex', 'code-mode-host'):
            path = self.root / (name + '.tar.gz')
            with tarfile.open(path, 'w:gz') as archive:
                member = tarfile.TarInfo(('codex' if name == 'codex' else 'codex-code-mode-host') + '-aarch64-unknown-linux-musl')
                member.size = 4; member.mode = 0o755
                archive.addfile(member, io.BytesIO(b'ELF!'))
            archives[name] = path
        with patch.object(build, 'run_target', return_value='codex-cli 0.1.0\n'):
            with self.assertRaisesRegex(ValueError, 'Codex.*version'):
                build.smoke_payloads(self.root, 'arm64-v8a', archives, '0.174.0', self.runtime_lock())

    def test_concurrent_package_fetches_use_independent_partials(self):
        build = self.builder()
        data = b'package bytes'
        entry = {'name': 'git', 'url': 'https://snapshot.ubuntu.com/package.deb',
                 'sha256': hashlib.sha256(data).hexdigest(), 'sizeBytes': len(data)}

        def fake_curl(command, check):
            pathlib.Path(command[-1]).write_bytes(data)

        with patch.object(build.subprocess, 'run', side_effect=fake_curl):
            with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
                paths = list(pool.map(lambda _: build.fetch_package(entry, self.root), range(2)))
        self.assertEqual(paths[0].read_bytes(), data)
        self.assertEqual(list(self.root.glob('*.partial')), [])

    def test_packages_are_unpacked_then_configured_offline(self):
        build = self.builder()
        self.assertTrue(callable(getattr(build, 'configure_packages', None)),
                        'offline package configuration is missing')
        package_paths = ['/packages/libc6.deb', '/packages/git.deb']
        lock = self.runtime_lock()
        with patch.object(build, 'run_target') as run_target:
            build.configure_packages(self.root, package_paths, lock)
        self.assertEqual(run_target.call_args_list, [
            unittest.mock.call(self.root, ['dpkg', '--unpack', *package_paths], lock=lock, offline=True),
            unittest.mock.call(self.root, ['dpkg', '--configure', '-a'], lock=lock, offline=True),
        ])

    def test_target_executor_does_not_inherit_caller_secrets(self):
        build = self.builder()
        lock = self.runtime_lock()
        with patch.dict(os.environ, {'TASK1_PRIVATE_TEST_VALUE': 'must-not-cross-boundary'}), \
                patch.object(build, 'validate_executor', return_value={'proot': '/locked/proot', 'qemu': '/locked/qemu'}), \
                patch.object(build.subprocess, 'run') as run:
            build.run_target(self.root, ['/bin/true'], lock=lock, offline=False)
        target_call = next(call for call in run.call_args_list if call.args[0][1:2] == ['-0'])
        self.assertEqual(target_call.args[0][0], '/locked/proot')
        self.assertIn('-q', target_call.args[0])
        self.assertIn('/locked/qemu', target_call.args[0])
        child_environment = target_call.kwargs['env']
        self.assertNotIn('TASK1_PRIVATE_TEST_VALUE', child_environment)
        self.assertNotIn('LD_PRELOAD', child_environment)


if __name__ == '__main__':
    unittest.main()
