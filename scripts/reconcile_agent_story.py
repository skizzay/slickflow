#!/usr/bin/env python3
"""Validate a story PR against its native parent epic and reconcile accepted delivery."""

import argparse
import json
import re
import subprocess
import sys


REPOSITORY = "skizzay/slickflow"
QUERY = """
query($number: Int!) {
  repository(owner: "skizzay", name: "slickflow") {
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


def github_api(*args):
    result = subprocess.run(
        ["gh", "api", "--hostname", "github.com", *args],
        capture_output=True, text=True, check=True, timeout=25,
    )
    return json.loads(result.stdout)


def read_pull_request(number, api):
    result = api("graphql", "-f", f"query={QUERY}", "-F", f"number={number}")
    if result.get("errors"):
        raise ValueError("GitHub could not verify native PR relationships")
    pr = result["data"]["repository"]["pullRequest"]
    if not pr or pr["number"] != number:
        raise ValueError("PR identity is unavailable")
    return pr


def validate(pr):
    target = re.fullmatch(r"epic/([1-9][0-9]*)", pr["baseRefName"])
    if (pr["baseRepository"]["nameWithOwner"] != REPOSITORY
            or not pr["headRepository"]
            or pr["headRepository"]["nameWithOwner"] != REPOSITORY
            or not target):
        raise ValueError("PR must originate in skizzay/slickflow and target an epic/NUMBER branch")
    links = pr["closingIssuesReferences"]
    if links["totalCount"] != 1 or len(links["nodes"]) != 1:
        raise ValueError("exactly one native Development issue link is required")
    issue = links["nodes"][0]
    parent = issue["parent"]
    if (issue["repository"]["nameWithOwner"] != REPOSITORY
            or not parent or parent["number"] != int(target[1])
            or issue["number"] == parent["number"]
            or parent["repository"]["nameWithOwner"] != REPOSITORY):
        raise ValueError("linked story's native parent must match the target epic in this repository")
    allowed_heads = {
        f"story/{issue['number']}",
        f"feature/{parent['number']}-{issue['number']}",
    }
    if pr["headRefName"] not in allowed_heads:
        raise ValueError("PR head must identify the linked story and its parent epic")
    if pr["state"] not in {"OPEN", "CLOSED", "MERGED"}:
        raise ValueError("unknown PR state")
    if pr["state"] != "MERGED" and issue["state"] != "OPEN":
        raise ValueError("unmerged story issue must remain open")
    return issue


def reconcile(number, *, close=False, accepted_head=None, accepted_base=None,
              expected_head=None, expected_base=None, api=github_api):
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
    pr = read_pull_request(number, api)
    issue = validate(pr)
    if expected_head is not None:
        if (pr["state"] != "OPEN" or pr["isDraft"] or pr["headRefOid"] != expected_head
                or pr["baseRefOid"] != expected_base):
            raise ValueError("ready PR does not match the expected pre-merge head/base pins")
    result = {
        "repository": REPOSITORY, "epic": issue["parent"]["number"], "issue": issue["number"],
        "pr": number, "head": pr["headRefOid"], "base": pr["baseRefName"],
        "base_commit": pr["baseRefOid"],
        "state": pr["state"], "action": "validated",
        "assurance": "pins_matched" if expected_head is not None else "metadata_diagnostic",
    }
    if not close:
        return result
    merge = pr["mergeCommit"]
    if (pr["state"] != "MERGED" or pr["isDraft"] or not pr["mergedAt"] or not merge
            or not pr["mergedBy"] or pr["mergedBy"]["__typename"] != "User"):
        raise ValueError("closure requires a verified human-merged, non-draft PR")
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
    latest = read_pull_request(number, api)
    validate(latest)
    if latest != pr:
        raise ValueError("PR evidence changed; revalidate delivery before closure")
    response = api(
        f"repos/{REPOSITORY}/issues/{issue['number']}", "--method", "PATCH",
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
    parser.add_argument("--close", action="store_true",
                        help="attest human-reviewed delivery and reconcile merged closure")
    parser.add_argument("--accepted-head")
    parser.add_argument("--accepted-base")
    parser.add_argument("--expected-head", help="read-only check of the reviewed candidate head")
    parser.add_argument("--expected-base", help="read-only check of the reviewed epic base")
    args = parser.parse_args(argv)
    try:
        print(json.dumps(reconcile(args.pr, close=args.close, accepted_head=args.accepted_head,
                                   accepted_base=args.accepted_base,
                                   expected_head=args.expected_head,
                                   expected_base=args.expected_base), sort_keys=True))
        return 0
    except (OSError, subprocess.SubprocessError, KeyError, TypeError, ValueError):
        # gh stderr and API payloads may contain private material; never echo them.
        print("Agent story reconciliation failed; verify linkage and delivery pins.",
              file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
