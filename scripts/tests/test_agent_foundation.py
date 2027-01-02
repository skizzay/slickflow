"""Execute the exact documented verification command with an isolated Docker double."""
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class AgentFoundationCommandsTest(unittest.TestCase):
    def test_documented_command_uses_disposable_project_and_always_removes_volumes(self):
        guide = (ROOT / 'docs/user-guide/agent-persistence.md').read_text()
        examples = re.findall(r'```sh\n(.*?)```', guide, re.DOTALL)
        self.assertEqual(len(examples), 1)
        for status in (0, 17):
            with self.subTest(status=status), tempfile.TemporaryDirectory() as directory:
                sandbox = Path(directory)
                docker = sandbox / 'docker'
                docker.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >> "$CALL_LOG"\n'
                                  'case "$*" in *" run "*) exit "$BUILD_STATUS";; esac\n')
                docker.chmod(0o755)
                log = sandbox / 'calls'
                env = dict(os.environ, PATH=f'{sandbox}:/usr/bin:/bin', CALL_LOG=str(log), BUILD_STATUS=str(status))
                result = subprocess.run(['bash', '-euc', examples[0]], cwd=ROOT, env=env, capture_output=True)
                self.assertEqual(result.returncode, status, result.stderr)
                calls = log.read_text().splitlines()
                self.assertEqual(len(calls), 2)
                project = calls[0].split()[2]
                self.assertRegex(project, r'^slickflow-agent-verify-\d+-\d+$')
                self.assertEqual(calls[0], f'compose -p {project} run --rm build mvn -B -pl agent-service -am verify')
                self.assertEqual(calls[1], f'compose -p {project} down --volumes --remove-orphans')
