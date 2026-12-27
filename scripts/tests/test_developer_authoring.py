"""Verify exact proposed rule files and the credential-free workstation launcher."""
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest

ROOT = Path(__file__).resolve().parents[2]


class DeveloperAuthoringTest(unittest.TestCase):
    def test_rules_require_owner_review_without_bypass_and_restrict_merges(self):
        review = json.loads((ROOT / '.github/developer-owner-review-ruleset.json').read_text())
        merge = json.loads((ROOT / '.github/developer-owner-merge-ruleset.json').read_text())
        self.assertEqual([], review['bypass_actors'])
        self.assertEqual([{'actor_id': 5, 'actor_type': 'RepositoryRole', 'bypass_mode': 'always'}], merge['bypass_actors'])
        self.assertEqual('* @skizzay', (ROOT / '.github/CODEOWNERS').read_text().strip())
        for policy in (review, merge):
            self.assertEqual('active', policy['enforcement'])
        self.assertEqual(['refs/heads/epic/*'], review['conditions']['ref_name']['include'])
        self.assertEqual(['refs/heads/main', 'refs/heads/epic/*'], merge['conditions']['ref_name']['include'])
        parameters = review['rules'][0]['parameters']
        self.assertEqual(1, parameters['required_approving_review_count'])
        for flag in ('dismiss_stale_reviews_on_push', 'require_code_owner_review',
                     'require_last_push_approval', 'required_review_thread_resolution'):
            self.assertTrue(parameters[flag])
        self.assertEqual({'update'}, {r['type'] for r in merge['rules']})
        self.assertEqual({'pull_request', 'non_fast_forward', 'deletion'}, {r['type'] for r in review['rules']})

    def test_real_launcher_preserves_arguments_without_exposing_a_token(self):
        with TemporaryDirectory() as temporary:
            home = Path(temporary)
            (home / 'bin').mkdir()
            java = home / 'bin/java'
            java.write_text('#!/usr/bin/env python3\nimport json,sys\nprint(json.dumps(sys.argv[1:]))\n')
            java.chmod(0o700)
            output = subprocess.check_output(['bash', str(ROOT / 'scripts/slickflow-developer'),
                '--slickflow.authoring.operation=check'], env={**os.environ, 'JAVA_HOME': str(home)}, text=True)
            self.assertEqual(['-jar', str(ROOT / 'developer-authoring/target/developer-authoring-0.1.0-SNAPSHOT.jar'),
                             '--slickflow.authoring.operation=check'], json.loads(output))
