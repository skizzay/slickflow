"""Exercise exact agent delivery policy without contacting GitHub or closing issues."""

import contextlib
import copy
import io
import json
import os
from pathlib import Path
import re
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
    return pr


class FakeGitHub:
    def __init__(self, pr):
        self.pr = copy.deepcopy(pr)
        self.calls = []

    def __call__(self, *args):
        self.calls.append(args)
        if args[0] == "graphql":
            return {"data": {"repository": {"pullRequest": copy.deepcopy(self.pr)}}}
        if args[0] == "repos/skizzay/slickflow/issues/181":
            issue = self.pr["closingIssuesReferences"]["nodes"][0]
            issue.update(state="CLOSED", stateReason="COMPLETED")
            return {"number": 181, "state": "closed", "state_reason": "completed"}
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
        self.assertFalse(api.writes)
        self.assertIn("userLinkedOnly: true", delivery.QUERY)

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

    def test_draft_defers_review_but_cannot_close(self):
        pr = pull_request()
        pr.update(isDraft=True)
        pr["reviewRequests"]["nodes"] = []
        api = FakeGitHub(pr)
        self.assertEqual(delivery.reconcile(201, api=api)["action"], "validated")
        with self.assertRaises(ValueError):
            self.close(api)
        self.assertFalse(api.writes)

    def test_ready_pr_requires_accepted_request_or_current_head_copilot_review(self):
        pr = pull_request()
        pr["reviewRequests"]["nodes"] = []
        with self.assertRaises(ValueError):
            delivery.validate(pr)
        review = {"author": {"login": "copilot-pull-request-reviewer[bot]"},
                  "state": "COMMENTED", "commit": {"oid": "e" * 40}}
        pr["reviews"]["nodes"] = [review]
        with self.assertRaises(ValueError):
            delivery.validate(pr)
        review["commit"]["oid"] = HEAD
        self.assertEqual(delivery.validate(pr)["number"], 181)
        review["state"] = "DISMISSED"
        with self.assertRaises(ValueError):
            delivery.validate(pr)
        review["state"] = "COMMENTED"
        pr["reviews"]["pageInfo"]["hasNextPage"] = True
        with self.assertRaises(ValueError):
            delivery.validate(pr)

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
                        {"close": True, "accepted_head": "$(touch unsafe)", "accepted_base": BASE}):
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
        for argv, close in [(["201"], False), (["201", "--close", "--accepted-head", HEAD,
                                              "--accepted-base", BASE], True)]:
            with self.subTest(argv=argv), patch.object(delivery, "reconcile", return_value={}) as call:
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(delivery.main(argv), 0)
                self.assertEqual(call.call_args.kwargs["close"], close)

    def test_documented_examples_execute_exact_shared_cli_with_fake_github(self):
        guide = (ROOT / "docs/user-guide/agent-story-delivery.md").read_text()
        examples = re.findall(r"```sh\n(.*?)```", guide, re.DOTALL)
        self.assertEqual(len(examples), 2)
        import shlex
        for index, example in enumerate(examples):
            command = shlex.split(example.replace("PR_NUMBER", "201")
                                  .replace("ACCEPTED_HEAD", HEAD).replace("ACCEPTED_BASE", BASE))
            self.assertEqual(command[:2], ["python3", "scripts/reconcile_agent_story.py"])
            api = FakeGitHub(merged_pull_request() if index else pull_request())
            def invoke(number, **kwargs):
                return original(number, api=api, **kwargs)
            original = delivery.reconcile
            with patch.object(delivery, "reconcile", side_effect=invoke):
                with contextlib.redirect_stdout(io.StringIO()):
                    self.assertEqual(delivery.main(command[2:]), 0)
            self.assertEqual(len(api.writes), index)

    def test_workflow_executes_read_only_cli_without_shell_interpolation(self):
        source = (ROOT / ".github/workflows/agent-story.yaml").read_text()
        self.assertNotIn("pull_request_target", source)
        self.assertNotIn(": write", source)
        self.assertNotIn("--close", source)
        self.assertIn("persist-credentials: false", source)
        self.assertIn("  pull_request_review:\n    types: [submitted, edited, dismissed]", source)
        self.assertIn("if: github.repository == 'skizzay/slickflow' && "
                      "github.event.pull_request.base.ref == 'epic/178'", source)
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
