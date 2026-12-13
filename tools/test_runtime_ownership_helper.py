"""Exercise the app-owned metadata helper without invoking su or changing UID."""
import os
import pathlib
import shutil
import subprocess
import tempfile
import threading
import unittest


class RuntimeOwnershipHelperTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.build = tempfile.TemporaryDirectory()
        cls.binary = pathlib.Path(cls.build.name) / 'ownership-helper'
        source = pathlib.Path(__file__).resolve().parents[1] / 'app/src/main/cpp/runtime_ownership.c'
        compiler = shutil.which('cc') or shutil.which('clang')
        if not compiler:
            raise unittest.SkipTest('A native C compiler is required')
        subprocess.run([compiler, '-D_GNU_SOURCE', '-Wall', '-Wextra', '-Werror', str(source), '-o', str(cls.binary)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.build.cleanup()

    def invoke(self, root):
        return subprocess.run([str(self.binary), str(os.getuid()), str(os.getgid()), str(root)],
                              capture_output=True, text=True, timeout=20)

    def test_restrictive_files_preserve_data_modes_and_outside_symlink_target(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp).resolve()
            root = base / 'managed'
            root.mkdir(mode=0o700)
            marker = root / 'marker'
            marker.write_bytes(b'unchanged\x00data')
            marker.chmod(0o600)
            outside = base / 'outside'
            outside.write_text('outside')
            before = outside.stat().st_ctime_ns
            (root / 'escape').symlink_to(outside)
            result = self.invoke(root)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(b'unchanged\x00data', marker.read_bytes())
            self.assertEqual(0o600, marker.stat().st_mode & 0o777)
            self.assertEqual(before, outside.stat().st_ctime_ns, 'Outside inode was chowned')

    def test_symlink_in_root_path_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp).resolve()
            (base / 'outside').mkdir()
            (base / 'escape').symlink_to(base / 'outside')
            self.assertNotEqual(0, self.invoke(base / 'escape').returncode)

    def test_path_swaps_never_chown_outside_inode(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp).resolve()
            root = base / 'managed'
            root.mkdir()
            outside = base / 'outside'
            outside.mkdir()
            victim = outside / 'victim'
            victim.write_text('untouched')
            before = victim.stat().st_ctime_ns
            (root / 'slot').mkdir()
            (root / 'slot' / 'inside').write_text('inside')
            stopped = threading.Event()
            def swap():
                while not stopped.is_set():
                    (root / 'slot').rename(root / 'parked')
                    (root / 'slot').symlink_to(outside)
                    (root / 'slot').unlink()
                    (root / 'parked').rename(root / 'slot')
            worker = threading.Thread(target=swap)
            worker.start()
            try:
                for _ in range(30):
                    self.invoke(root)  # Concurrent disappearance may fail closed.
            finally:
                stopped.set()
                worker.join()
            self.assertEqual(before, victim.stat().st_ctime_ns, 'Path swap escaped managed directory')

    def test_hardlink_to_outside_inode_fails_without_changing_owner_metadata(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = pathlib.Path(tmp).resolve()
            root = base / 'managed'
            root.mkdir()
            outside = base / 'outside'
            outside.write_text('untouched')
            linked = subprocess.run(['ln', str(outside), str(root / 'hardlink')], capture_output=True)
            if linked.returncode:
                self.skipTest('Host filesystem or SELinux denies creating hardlinks')
            before = outside.stat().st_ctime_ns
            self.assertNotEqual(0, self.invoke(root).returncode)
            self.assertEqual(before, outside.stat().st_ctime_ns)
