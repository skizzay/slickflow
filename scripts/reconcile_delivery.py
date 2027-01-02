#!/usr/bin/env python3
"""Validate GitHub delivery against caller-supplied project policy and reconcile closure."""

import argparse
from dataclasses import dataclass
import json
import re
import subprocess
import sys


QUERY = """
query($owner: String!, $repository: String!, $number: Int!) {
  repository(owner: $owner, name: $repository) {
    pullRequest(number: $number) {
      number state isDraft headRefName headRefOid baseRefName baseRefOid
      headRepository { nameWithOwner }
      baseRepository { nameWithOwner }
      mergedAt mergedBy { __typename login }
      mergeCommit { oid parents(first: 3) { nodes { oid } totalCount } }
      closingIssuesReferences(first: 2, userLinkedOnly: true) {
        totalCount
        nodes {
          id number state stateReason repository { nameWithOwner }
          parent { number repository { nameWithOwner } }
        }
      }
    }
  }
}
"""


@dataclass(frozen=True)
class DeliveryPolicy:
    repository: str
    base_branch_template: str
    head_branch_templates: tuple[str, ...] = ()
    require_user_merger: bool = False
    allow_fork_head: bool = False

    @property
    def needs_parent(self):
        return any("{parent}" in template for template in
                   (self.base_branch_template, *self.head_branch_templates))


def validate_policy(policy):
    if not isinstance(policy, DeliveryPolicy):
        raise ValueError("delivery policy is required")
    if (not isinstance(policy.repository, str)
            or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9-]*/[A-Za-z0-9_.-]+", policy.repository)):
        raise ValueError("repository must be an owner/name identifier")
    if policy.repository.split("/")[1] in {".", ".."}:
        raise ValueError("invalid repository name")
    if type(policy.require_user_merger) is not bool or type(policy.allow_fork_head) is not bool:
        raise ValueError("policy switches must be booleans")
    if not isinstance(policy.head_branch_templates, tuple):
        raise ValueError("head branch templates must be immutable")
    for template in (policy.base_branch_template, *policy.head_branch_templates):
        if not isinstance(template, str) or not template or len(template) > 255:
            raise ValueError("invalid branch template")
        literal = template.replace("{issue}", "1").replace("{parent}", "1")
        if any(char in literal for char in ("{", "}", "\x00", "\r", "\n")):
            raise ValueError("branch templates support only issue and parent placeholders")


def render_branch(template, issue):
    rendered = template.replace("{issue}", str(issue["number"]))
    if "{parent}" in rendered:
        rendered = rendered.replace("{parent}", str(issue["parent"]["number"]))
    return rendered


def github_api(*args):
    result = subprocess.run(
        ["gh", "api", "--hostname", "github.com", *args],
        capture_output=True, text=True, check=True, timeout=25,
    )
    return json.loads(result.stdout)


def read_pull_request(number, policy, api):
    owner, repository = policy.repository.split("/")
    result = api("graphql", "-f", f"query={QUERY}", "-f", f"owner={owner}",
                 "-f", f"repository={repository}", "-F", f"number={number}")
    if result.get("errors"):
        raise ValueError("GitHub could not verify native PR relationships")
    pr = result["data"]["repository"]["pullRequest"]
    if not pr or pr["number"] != number:
        raise ValueError("PR identity is unavailable")
    return pr


def validate(pr, policy):
    if (pr["baseRepository"]["nameWithOwner"] != policy.repository
            or not pr["headRepository"]
            or (not policy.allow_fork_head
                and pr["headRepository"]["nameWithOwner"] != policy.repository)):
        raise ValueError("PR repositories do not match configured project policy")
    links = pr["closingIssuesReferences"]
    if links["totalCount"] != 1 or len(links["nodes"]) != 1:
        raise ValueError("exactly one native Development issue link is required")
    issue = links["nodes"][0]
    parent = issue["parent"]
    if issue["repository"]["nameWithOwner"] != policy.repository:
        raise ValueError("linked issue must belong to the configured repository")
    if (parent and parent["repository"]["nameWithOwner"] == policy.repository
            and issue["number"] == parent["number"]):
        raise ValueError("an issue cannot be its own parent")
    if policy.needs_parent and (not parent or parent["repository"]["nameWithOwner"] != policy.repository):
        raise ValueError("configured branch templates require a native parent in this repository")
    if pr["baseRefName"] != render_branch(policy.base_branch_template, issue):
        raise ValueError("PR target does not match the configured branch template")
    if (policy.head_branch_templates and pr["headRefName"] not in
            {render_branch(template, issue) for template in policy.head_branch_templates}):
        raise ValueError("PR head does not match a configured branch template")
    if pr["state"] not in {"OPEN", "CLOSED", "MERGED"}:
        raise ValueError("unknown PR state")
    if pr["state"] != "MERGED" and issue["state"] != "OPEN":
        raise ValueError("unmerged linked issue must remain open")
    return issue


def reconcile(number, policy, *, close=False, accepted_head=None, accepted_base=None,
              expected_head=None, expected_base=None, api=github_api):
    validate_policy(policy)
    if type(number) is not int or number <= 0:
        raise ValueError("PR number must be a positive integer")
    if close:
        if not all(re.fullmatch(r"[0-9a-f]{40}", value or "")
                   for value in (accepted_head, accepted_base)):
            raise ValueError("closure needs exact accepted head and pre-merge base commit IDs")
    elif accepted_head is not None or accepted_base is not None:
        raise ValueError("acceptance pins are only valid with explicit closure")
    if expected_head is not None or expected_base is not None:
        if close or not all(re.fullmatch(r"[0-9a-f]{40}", value or "")
                            for value in (expected_head, expected_base)):
            raise ValueError("read-only validation needs both exact expected head/base pins")
    pr = read_pull_request(number, policy, api)
    issue = validate(pr, policy)
    if expected_head is not None:
        if (pr["state"] != "OPEN" or pr["isDraft"] or pr["headRefOid"] != expected_head
                or pr["baseRefOid"] != expected_base):
            raise ValueError("ready PR does not match the expected pre-merge head/base pins")
    result = {
        "repository": policy.repository,
        "parent_issue": issue["parent"]["number"] if policy.needs_parent else None,
        "issue": issue["number"],
        "pr": number, "head": pr["headRefOid"], "base": pr["baseRefName"],
        "base_commit": pr["baseRefOid"],
        "state": pr["state"], "action": "validated",
        "assurance": "pins_matched" if expected_head is not None else "metadata_diagnostic",
    }
    if not close:
        return result
    merge = pr["mergeCommit"]
    if pr["state"] != "MERGED" or pr["isDraft"] or not pr["mergedAt"] or not merge:
        raise ValueError("closure requires a verified merged, non-draft PR")
    if policy.require_user_merger and (not pr["mergedBy"] or pr["mergedBy"]["__typename"] != "User"):
        raise ValueError("configured policy requires a user-account merger")
    parents = merge["parents"]
    if (parents["totalCount"] not in {1, 2}
            or len(parents["nodes"]) != parents["totalCount"]
            or parents["nodes"][0]["oid"] != accepted_base
            or pr["headRefOid"] != accepted_head
            or (parents["totalCount"] == 2 and parents["nodes"][1]["oid"] != accepted_head)):
        raise ValueError("merged delivery does not match accepted head/base pins")
    result["assurance"] = "delivery_pins_matched"
    if issue["state"] == "CLOSED":
        if issue["stateReason"] != "COMPLETED":
            raise ValueError("issue was closed without completed delivery")
        result["action"] = "already_completed"
        return result
    # Re-read before the only mutation: a stale event or changed association grants nothing.
    latest = read_pull_request(number, policy, api)
    validate(latest, policy)
    if latest != pr:
        raise ValueError("PR evidence changed; revalidate delivery before closure")
    response = api(
        f"repos/{policy.repository}/issues/{issue['number']}", "--method", "PATCH",
        "-f", "state=closed", "-f", "state_reason=completed",
    )
    if (response["number"] != issue["number"] or response["state"] != "closed"
            or response["state_reason"] != "completed"):
        raise ValueError("GitHub did not confirm completed issue closure; reconcile again")
    result["action"] = "closed"
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pr", type=int)
    parser.add_argument("--repository", required=True, help="trusted project owner/name on GitHub.com")
    parser.add_argument("--base-branch-template", required=True,
                        help="literal target branch with optional {issue} and {parent} placeholders")
    parser.add_argument("--head-branch-template", action="append", default=[],
                        help="allowed head template; repeat for alternatives, omit for no naming constraint")
    parser.add_argument("--require-user-merger", action="store_true")
    parser.add_argument("--allow-fork-head", action="store_true")
    parser.add_argument("--close", action="store_true",
                        help="attest project-approved delivery and reconcile merged closure")
    parser.add_argument("--accepted-head")
    parser.add_argument("--accepted-base")
    parser.add_argument("--expected-head", help="read-only check of the reviewed candidate head")
    parser.add_argument("--expected-base", help="read-only check of the reviewed target base")
    args = parser.parse_args(argv)
    try:
        policy = DeliveryPolicy(args.repository, args.base_branch_template,
                                tuple(args.head_branch_template), args.require_user_merger,
                                args.allow_fork_head)
        print(json.dumps(reconcile(args.pr, policy, close=args.close, accepted_head=args.accepted_head,
                                   accepted_base=args.accepted_base,
                                   expected_head=args.expected_head,
                                   expected_base=args.expected_base), sort_keys=True))
        return 0
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError):
        # gh stderr and API payloads may contain private material; never echo them.
        print("Delivery reconciliation failed; verify project policy, linkage and delivery pins.",
              file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
