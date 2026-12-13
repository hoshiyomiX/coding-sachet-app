import pathlib
import unittest

import execution_policy_probe as probe


class ExecutionPolicyProbeTest(unittest.TestCase):
    def test_failed_shell_is_rejected_even_when_marker_was_written(self):
        event = {'method': 'item/completed', 'params': {'item': {'type': 'commandExecution',
                 'status': 'completed', 'exitCode': 1, 'aggregatedOutput': 'POLICY_INPUT\nPOLICY_SHELL_OK'}}}
        with self.assertRaisesRegex(AssertionError, 'shell'):
            probe.validate_execution([event])

    def test_guest_command_preserves_explicit_emulator_and_mounts(self):
        command = probe.guest_command('/proot', pathlib.Path('/guest'), pathlib.Path('/work/home'),
                                      pathlib.Path('/work/project'), '/usr/bin/codex', '/qemu')
        self.assertEqual(['/proot', '--link2symlink', '-0', '-r', '/guest'], command[:5])
        self.assertIn('/work/project:/workspace', command)
        index = command.index('-q')
        self.assertEqual('/qemu', command[index + 1])
        self.assertEqual('/usr/bin/codex', command[-1])

    def test_probe_exposes_explicit_immutable_runtime_inputs(self):
        import subprocess
        script = pathlib.Path(__file__).with_name('execution_policy_probe.py')
        self.assertTrue(script.exists(), 'Execution policy probe is missing')
        result = subprocess.run(['python3', str(script), '--help'], capture_output=True, text=True)
        self.assertEqual(0, result.returncode, result.stderr)
        for field in ('--codex', '--rootfs', '--output-dir'):
            self.assertIn(field, result.stdout)
