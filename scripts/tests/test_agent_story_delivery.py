"""Exercise exact agent delivery policy without contacting GitHub or closing issues."""

import contextlib
import copy
import io
import json
import os
from pathlib import Path
import re
import shlex
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import reconcile_agent_story as delivery


ROOT = Path(__file__).resolve().parents[2]
HEAD = "a" * 40
BASE = "b" * 40
MERGE = "c" * 40


def pull_request():
    return {
        "number": 201, "state": "OPEN", "isDraft": False,
        "headRefName": "story/181", "headRefOid": HEAD,
        "baseRefName": "epic/178", "baseRefOid": BASE,
        "headRepository": {"nameWithOwner": delivery.REPOSITORY},
        "baseRepository": {"nameWithOwner": delivery.REPOSITORY},
        "mergedAt": None, "mergedBy": None, "mergeCommit": None,
        "closingIssuesReferences": {"totalCount": 1, "nodes": [{
            "id": "issue-181", "number": 181, "state": "OPEN", "stateReason": None,
            "repository": {"nameWithOwner": delivery.REPOSITORY},
            "parent": {"number": 178, "repository": {"nameWithOwner": delivery.REPOSITORY}},
        }]},
        "reviewRequests": {"pageInfo": {"hasNextPage": False}, "nodes": [
            {"requestedReviewer": {"login": "copilot-pull-request-reviewer"}},
        ]},
        "reviews": {"pageInfo": {"hasNextPage": False}, "nodes": []},
    }


def merged_pull_request():
    pr = pull_request()
    pr.update(state="MERGED", mergedAt="2026-12-27T23:00:00Z",
              mergedBy={"__typename": "User", "login": "maintainer"},
              mergeCommit={"oid": MERGE, "parents": {
                  "totalCount": 2, "nodes": [{"oid": BASE}, {"oid": HEAD}]}})
    # The target may have advanced after merge; closure uses the immutable merge parent.
    pr["baseRefOid"] = "d" * 40
    pr["reviewRequests"]["nodes"] = []
    pr["reviews"]["nodes"] = [{"author": {"login": "copilot-pull-request-reviewer[bot]"},
                                "state": "COMMENTED", "commit": {"oid": HEAD}}]
    return pr


class FakeGitHub:
    def __init__(self, pr):
        self.pr = copy.deepcopy(pr)
        self.calls = []

    def __call__(self, *args):
        self.calls.append(args)
        if args[0] == "graphql":
            return {"data": {"repository": {"pullRequest": copy.deepcopy(self.pr)}}}
        issue = self.pr["closingIssuesReferences"]["nodes"][0]
        if args[0] == f"repos/{delivery.REPOSITORY}/issues/{issue['number']}":
            issue.update(state="CLOSED", stateReason="COMPLETED")
            return {"number": issue["number"], "state": "closed", "state_reason": "completed"}
        raise AssertionError(f"unexpected API operation {args[0]}")

    @property
    def writes(self):
        return [call for call in self.calls if "PATCH" in call]


class AgentStoryDeliveryTest(unittest.TestCase):
    def close(self, api, **kwargs):
        return delivery.reconcile(201, close=True, accepted_head=HEAD,
                                  accepted_base=BASE, api=api, **kwargs)

    def test_native_linked_ready_pr_is_read_only_by_default(self):
        api = FakeGitHub(pull_request())
        result = delivery.reconcile(201, api=api)
        self.assertEqual(result["issue"], 181)
        self.assertEqual(result["action"], "validated")
        self.assertEqual(result["assurance"], "metadata_diagnostic")
        self.assertFalse(api.writes)
        self.assertIn("userLinkedOnly: true", delivery.QUERY)

    def test_pre_merge_operator_validation_matches_both_exact_pins(self):
        api = FakeGitHub(pull_request())
        result = delivery.reconcile(201, expected_head=HEAD, expected_base=BASE, api=api)
        self.assertEqual(result["assurance"], "pins_matched")
        self.assertEqual(result["base_commit"], BASE)
        self.assertFalse(api.writes)
        for field, value in (("headRefOid", "e" * 40), ("baseRefOid", "e" * 40),
                             ("state", "CLOSED"), ("isDraft", True)):
            with self.subTest(field=field):
                pr = pull_request()
                pr[field] = value
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    delivery.reconcile(201, expected_head=HEAD, expected_base=BASE, api=api)
                self.assertFalse(api.writes)

    def test_story_and_feature_branches_validate_and_close_for_their_native_epics(self):
        for epic, story in ((178, 181), (129, 301), (130, 302), (9001, 9002)):
            for head in (f"story/{story}", f"feature/{epic}-{story}"):
                with self.subTest(epic=epic, head=head):
                    pr = merged_pull_request()
                    pr.update(headRefName=head, baseRefName=f"epic/{epic}")
                    issue = pr["closingIssuesReferences"]["nodes"][0]
                    issue.update(id=f"issue-{story}", number=story)
                    issue["parent"]["number"] = epic
                    open_pr = copy.deepcopy(pr)
                    open_pr.update(state="OPEN", baseRefOid=BASE, mergedAt=None,
                                   mergedBy=None, mergeCommit=None)
                    ready = delivery.reconcile(201, expected_head=HEAD, expected_base=BASE,
                                               api=FakeGitHub(open_pr))
                    self.assertEqual((ready["epic"], ready["issue"]), (epic, story))
                    api = FakeGitHub(pr)
                    result = delivery.reconcile(201, api=api)
                    self.assertEqual((result["epic"], result["issue"]), (epic, story))
                    self.assertFalse(api.writes)
                    result = self.close(api)
                    self.assertEqual(result["action"], "closed")
                    self.assertEqual(api.writes[0][0], f"repos/{delivery.REPOSITORY}/issues/{story}")
                    self.assertNotEqual(story, result["epic"])

    def test_wrong_epic_malformed_targets_and_non_story_routes_cannot_close(self):
        for target in ("main", "epic/129", "epic/0", "epic/0178", "epic/text",
                       "epic/178/nested", "Epic/178", "epic/178 ", "hotfix/178", "release/178"):
            with self.subTest(target=target):
                pr = merged_pull_request()
                pr["baseRefName"] = target
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    self.close(api)
                self.assertFalse(api.writes)
        for head in ("feature/129-181", "feature/178-182", "story/181/extra", "epic/178"):
            with self.subTest(head=head):
                pr = merged_pull_request()
                pr["headRefName"] = head
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    self.close(api)
                self.assertFalse(api.writes)
        pr = merged_pull_request()
        pr.update(headRefName="story/181", baseRefName="epic/181")
        pr["closingIssuesReferences"]["nodes"][0]["parent"]["number"] = 181
        api = FakeGitHub(pr)
        with self.assertRaises(ValueError):
            self.close(api)
        self.assertFalse(api.writes)

    def test_foreign_base_head_issue_parent_and_ambiguous_links_fail_closed(self):
        mutations = [
            lambda p: p.update(baseRefName="main"),
            lambda p: p.update(headRefName="story/182"),
            lambda p: p.update(headRefName="story/178"),
            lambda p: p.update(headRepository=None),
            lambda p: p["headRepository"].update(nameWithOwner="attacker/slickflow"),
            lambda p: p["baseRepository"].update(nameWithOwner="attacker/slickflow"),
            lambda p: p["closingIssuesReferences"].update(totalCount=0, nodes=[]),
            lambda p: p["closingIssuesReferences"].update(totalCount=2),
            lambda p: p["closingIssuesReferences"]["nodes"][0].update(parent=None),
            lambda p: p["closingIssuesReferences"]["nodes"][0]["parent"].update(number=129),
            lambda p: p["closingIssuesReferences"]["nodes"][0]["parent"]["repository"].update(nameWithOwner="other/repo"),
            lambda p: p["closingIssuesReferences"]["nodes"][0]["repository"].update(nameWithOwner="other/repo"),
        ]
        for mutate in mutations:
            with self.subTest(mutation=mutate):
                pr = merged_pull_request()
                mutate(pr)
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    self.close(api)
                self.assertFalse(api.writes)

    def test_draft_diagnostic_cannot_close_or_pass_pinned_premerge_check(self):
        pr = pull_request()
        pr.update(isDraft=True)
        pr["reviewRequests"]["nodes"] = []
        api = FakeGitHub(pr)
        self.assertEqual(delivery.reconcile(201, api=api)["action"], "validated")
        with self.assertRaises(ValueError):
            self.close(api)
        with self.assertRaises(ValueError):
            delivery.reconcile(201, expected_head=HEAD, expected_base=BASE, api=api)
        self.assertFalse(api.writes)

    def test_unavailable_copilot_metadata_does_not_block_human_reviewed_delivery(self):
        pr = pull_request()
        pr.pop("reviewRequests")
        pr.pop("reviews")
        api = FakeGitHub(pr)
        result = delivery.reconcile(201, expected_head=HEAD, expected_base=BASE, api=api)
        self.assertEqual(result["assurance"], "pins_matched")
        self.assertFalse(api.writes)
        pr = merged_pull_request()
        pr.pop("reviewRequests")
        pr.pop("reviews")
        self.assertEqual(self.close(FakeGitHub(pr))["action"], "closed")
        self.assertNotIn("reviewRequests", delivery.QUERY)
        self.assertNotIn("reviews(", delivery.QUERY)

    def test_open_and_closed_unmerged_prs_never_close_issues(self):
        for state in ("OPEN", "CLOSED"):
            with self.subTest(state=state):
                pr = pull_request()
                pr["state"] = state
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    self.close(api)
                self.assertFalse(api.writes)

    def test_human_merge_and_exact_acceptance_pins_close_only_child(self):
        api = FakeGitHub(merged_pull_request())
        result = self.close(api)
        self.assertEqual(result["action"], "closed")
        self.assertEqual(api.writes, [(
            "repos/skizzay/slickflow/issues/181", "--method", "PATCH",
            "-f", "state=closed", "-f", "state_reason=completed",
        )])
        self.assertEqual(len([call for call in api.calls if call[0] == "graphql"]), 2)

    def test_copilot_state_neither_blocks_nor_replaces_explicit_delivery_acceptance(self):
        for kind in ("pending_only", "stale", "dismissed", "truncated"):
            with self.subTest(kind=kind):
                pr = merged_pull_request()
                pr["reviewRequests"]["nodes"] = [{"requestedReviewer": {"login": "Copilot"}}]
                if kind == "pending_only":
                    pr["reviews"]["nodes"] = []
                elif kind == "stale":
                    pr["reviews"]["nodes"][0]["commit"]["oid"] = "f" * 40
                elif kind == "dismissed":
                    pr["reviews"]["nodes"][0]["state"] = "DISMISSED"
                else:
                    pr["reviews"]["pageInfo"]["hasNextPage"] = True
                api = FakeGitHub(pr)
                self.assertEqual(delivery.reconcile(201, api=api)["action"], "validated")
                self.assertFalse(api.writes)
                with self.assertRaises(ValueError):
                    delivery.reconcile(201, close=True, api=api)
                self.assertFalse(api.writes)
                self.assertEqual(self.close(api)["action"], "closed")

    def test_squash_merge_with_accepted_parent_is_supported(self):
        pr = merged_pull_request()
        pr["mergeCommit"]["parents"] = {"totalCount": 1, "nodes": [{"oid": BASE}]}
        self.assertEqual(self.close(FakeGitHub(pr))["action"], "closed")

    def test_duplicate_merge_reconciliation_is_idempotent(self):
        api = FakeGitHub(merged_pull_request())
        self.close(api)
        self.assertEqual(self.close(api)["action"], "already_completed")
        self.assertEqual(len(api.writes), 1)

    def test_lost_closure_response_reconciles_without_second_mutation(self):
        api = FakeGitHub(merged_pull_request())
        def lost_response(*args):
            response = api(*args)
            if "PATCH" in args:
                raise subprocess.TimeoutExpired("gh", 25)
            return response
        with self.assertRaises(subprocess.TimeoutExpired):
            self.close(lost_response)
        self.assertEqual(self.close(api)["action"], "already_completed")
        self.assertEqual(len(api.writes), 1)

    def test_wrong_pins_bot_merge_and_not_planned_issue_cannot_close(self):
        mutations = [
            lambda p: p.update(headRefOid="f" * 40),
            lambda p: p["mergeCommit"]["parents"]["nodes"][0].update(oid="f" * 40),
            lambda p: p["mergeCommit"]["parents"]["nodes"][1].update(oid="f" * 40),
            lambda p: p.update(mergedBy={"__typename": "Bot", "login": "automation"}),
            lambda p: p.update(mergedAt=None),
            lambda p: p["closingIssuesReferences"]["nodes"][0].update(state="CLOSED", stateReason="NOT_PLANNED"),
        ]
        for mutate in mutations:
            with self.subTest(mutation=mutate):
                pr = merged_pull_request()
                mutate(pr)
                api = FakeGitHub(pr)
                with self.assertRaises(ValueError):
                    self.close(api)
                self.assertFalse(api.writes)

    def test_changed_evidence_between_reads_prevents_mutation(self):
        api = FakeGitHub(merged_pull_request())
        def changing_api(*args):
            response = api(*args)
            api.pr["closingIssuesReferences"]["nodes"][0]["id"] = "changed-issue"
            return response
        with self.assertRaises(ValueError):
            self.close(changing_api)
        self.assertFalse(api.writes)

    def test_invalid_options_are_rejected_before_network(self):
        api = FakeGitHub(pull_request())
        for options in ({"close": True}, {"accepted_head": HEAD},
                        {"close": True, "accepted_head": "$(touch unsafe)", "accepted_base": BASE},
                        {"expected_head": HEAD}, {"expected_base": BASE},
                        {"expected_head": "branch", "expected_base": BASE},
                        {"close": True, "accepted_head": HEAD, "accepted_base": BASE,
                         "expected_head": HEAD, "expected_base": BASE}):
            with self.subTest(options=options), self.assertRaises(ValueError):
                delivery.reconcile(201, api=api, **options)
        for number in (0, -1, True, "201"):
            with self.assertRaises(ValueError):
                delivery.reconcile(number, api=api)
        self.assertFalse(api.calls)

    def test_api_errors_and_cli_failures_never_echo_private_output(self):
        def fail(*args):
            raise subprocess.CalledProcessError(1, "gh", stderr="private-token-and-prompt")
        with patch.object(delivery, "reconcile", side_effect=fail), contextlib.redirect_stderr(io.StringIO()) as err:
            self.assertEqual(delivery.main(["201"]), 1)
        self.assertNotIn("private-token", err.getvalue())
        self.assertNotIn("prompt", err.getvalue())

    def test_cli_passes_explicit_acceptance_and_read_only_modes(self):
        for argv, close in [(["201"], False),
                           (["201", "--expected-head", HEAD, "--expected-base", BASE], False),
                           (["201", "--close", "--accepted-head", HEAD,
                                              "--accepted-base", BASE], True)]:
            with self.subTest(argv=argv), patch.object(delivery, "reconcile", return_value={}) as call:
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(delivery.main(argv), 0)
                self.assertEqual(call.call_args.kwargs["close"], close)

    def test_documented_operator_commands_use_reviewed_source_despite_candidate_tampering(self):
        guide = (ROOT / "docs/user-guide/agent-story-delivery.md").read_text()
        examples = re.findall(r"```sh\n(.*?)```", guide, re.DOTALL)
        self.assertEqual(len(examples), 3)
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            repo = root / "repository"
            repo.mkdir()
            trusted = root / "trusted source"
            env = {"PATH": os.defpath, "LANG": "C", "GIT_CONFIG_NOSYSTEM": "1",
                   "GIT_CONFIG_GLOBAL": os.devnull, "GIT_CONFIG_COUNT": "1",
                   "GIT_CONFIG_KEY_0": "core.hooksPath", "GIT_CONFIG_VALUE_0": os.devnull}
            def git(*args):
                return subprocess.check_output(["git", *args], cwd=repo, env=env,
                                               text=True, stderr=subprocess.PIPE).strip()
            git("init", "--initial-branch=epic/178")
            source = Path(delivery.__file__).read_text()
            script = repo / "scripts/reconcile_agent_story.py"
            script.parent.mkdir()
            script.write_text(source)
            git("add", ".")
            git("-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                "commit", "-m", "reviewed operator source")
            reviewed = git("rev-parse", "HEAD")
            candidate = root / "candidate"
            git("worktree", "add", "-b", "story/181", str(candidate), reviewed)
            candidate_script = candidate / "scripts/reconcile_agent_story.py"
            candidate_script.write_text("raise SystemExit('untrusted candidate executed')\n")
            git("-C", str(candidate), "add", ".")
            git("-C", str(candidate), "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
                "commit", "-m", "tampered candidate validator")
            state_file = root / "fake-github.json"
            state_file.write_text(json.dumps({"pr": pull_request(), "writes": []}))
            fake_bin = root / "bin"
            fake_bin.mkdir()
            gh = fake_bin / "gh"
            gh.write_text("#!" + sys.executable + "\n" + '''import json, os, sys
from pathlib import Path
p = Path(os.environ['FAKE_GITHUB_STATE'])
s = json.loads(p.read_text())
if 'graphql' in sys.argv:
    print(json.dumps({'data': {'repository': {'pullRequest': s['pr']}}}))
else:
    assert 'PATCH' in sys.argv
    assert 'repos/skizzay/slickflow/issues/181' in sys.argv
    s['writes'].append('issue-181-completed')
    s['pr']['closingIssuesReferences']['nodes'][0].update(state='CLOSED', stateReason='COMPLETED')
    p.write_text(json.dumps(s))
    print(json.dumps({'number': 181, 'state': 'closed', 'state_reason': 'completed'}))
''')
            gh.chmod(0o755)
            env.update(PATH=str(fake_bin) + ":" + os.defpath,
                       FAKE_GITHUB_STATE=str(state_file), PYTHONDONTWRITEBYTECODE="1")
            def documented(index):
                command = shlex.split(examples[index].replace("TRUSTED_DIRECTORY", str(trusted))
                                      .replace("REVIEWED_EPIC", reviewed).replace("PR_NUMBER", "201")
                                      .replace("ACCEPTED_HEAD", HEAD).replace("ACCEPTED_BASE", BASE))
                return subprocess.run(command, cwd=repo, env=env, capture_output=True, text=True)
            setup = documented(0)
            self.assertEqual(setup.returncode, 0, setup.stderr)
            self.assertEqual(git("-C", str(trusted), "rev-parse", "HEAD"), reviewed)
            self.assertEqual((trusted / "scripts/reconcile_agent_story.py").read_text(), source)
            self.assertNotEqual(candidate_script.read_text(), source)
            result = documented(1)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)["assurance"], "pins_matched")
            self.assertEqual(json.loads(state_file.read_text())["writes"], [])
            state_file.write_text(json.dumps({"pr": merged_pull_request(), "writes": []}))
            result = documented(2)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)["action"], "closed")
            result = documented(2)
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(json.loads(result.stdout)["action"], "already_completed")
            self.assertEqual(json.loads(state_file.read_text())["writes"], ["issue-181-completed"])

    def test_workflow_executes_read_only_cli_without_shell_interpolation(self):
        source = (ROOT / ".github/workflows/agent-story.yaml").read_text()
        self.assertNotIn("pull_request_target", source)
        self.assertNotIn(": write", source)
        self.assertNotIn("--close", source)
        self.assertIn("persist-credentials: false", source)
        self.assertIn("name: Story delivery advisory checks", source)
        self.assertIn("name: Advisory story diagnostics", source)
        self.assertIn("branches: ['epic/*']", source)
        self.assertNotIn("epic/178", source)
        self.assertNotIn("pull_request_review", source)
        self.assertNotIn("review_requested", source)
        self.assertNotIn("review_request_removed", source)
        self.assertIn("if: github.repository == 'skizzay/slickflow' && "
                      "startsWith(github.event.pull_request.base.ref, 'epic/')", source)
        self.assertIn("ref: ${{ github.event.pull_request.head.sha }}", source)
        commands = re.findall(r"^        run: (.*)$", source, re.MULTILINE)
        self.assertEqual(len(commands), 2)
        self.assertIn("test_agent_story_delivery.py", commands[0])
        with tempfile.TemporaryDirectory() as directory:
            shim = Path(directory) / "python3"
            shim.write_text('#!/bin/sh\nprintf "%s\\n" "$@"\n')
            shim.chmod(0o755)
            malicious_number = '201; touch unsafe; $(echo injected)'
            result = subprocess.run(["bash", "-euc", commands[1]], capture_output=True, text=True,
                                    cwd=directory, env={"PATH": directory + ":" + os.defpath,
                                                       "PR_NUMBER": malicious_number})
            self.assertEqual(result.returncode, 0, result.stderr)
            self.assertEqual(result.stdout.splitlines(),
                             ["scripts/reconcile_agent_story.py", malicious_number])
            self.assertFalse((Path(directory) / "unsafe").exists())


if __name__ == "__main__":
    unittest.main()
