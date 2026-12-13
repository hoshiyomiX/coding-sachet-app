import importlib.util
import pathlib
import tempfile
import unittest


class OwnershipBuildTest(unittest.TestCase):
    def test_missing_compiler_fails_before_creating_native_payload(self):
        path = pathlib.Path(__file__).with_name('build_ownership_helper.py')
        self.assertTrue(path.is_file(), 'App helper build tool is missing')
        spec = importlib.util.spec_from_file_location('ownership_build', path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        with tempfile.TemporaryDirectory() as tmp:
            output = pathlib.Path(tmp) / 'native'
            with self.assertRaisesRegex(ValueError, 'compiler'):
                module.build('x86_64', output, compiler='/missing/compiler')
            self.assertFalse(output.exists())


if __name__ == '__main__':
    unittest.main()
