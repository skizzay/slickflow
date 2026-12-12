"""Fixture tests for the #138 release and bootstrap-preservation contract."""

from datetime import datetime, timedelta, timezone
import hashlib
import json
import sys
import unittest
from unittest.mock import patch

ROOT = __import__("pathlib").Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "scripts"))
import authorize_control_plane_deployment as authorization
import verify_release_candidate as verifier
from test_release_candidate import github_run


NOW = datetime(2026, 11, 29, 20, 0, tzinfo=timezone.utc)
SHA = "a" * 40
CONFIG = "b" * 40
RELEASE = "c" * 32
REGISTRY = "registry.example.invalid/slickflow"
PIN = "sha256:" + hashlib.sha256(REGISTRY.encode()).hexdigest()


def digest(label):
    return "sha256:" + hashlib.sha256(label.encode()).hexdigest()


def stamp(value):
    return value.isoformat().replace("+00:00", "Z")


def candidate():
    return {
        "schema_version": 2,
        "registry_binding_sha256": PIN,
        "repository": verifier.REPOSITORY,
        "source_revision": SHA,
        "configuration_revision": CONFIG,
        "ref": verifier.REF,
        "event": "push",
        "workflow": ".github/workflows/control-plane.yaml",
        "workflow_id": 41,
        "run_id": 200,
        "run_url": f"{verifier.WEB}/actions/runs/200",
        "run_attempt": 1,
        "job_ids": {"Check publication source": 1},
        "platforms": {
            "linux/amd64": {"provenance_artifact_id": 11, "runtime": "sha256:" + "1" * 64,
                             "migration": "sha256:" + "2" * 64},
            "linux/arm64": {"provenance_artifact_id": 12, "runtime": "sha256:" + "3" * 64,
                             "migration": "sha256:" + "4" * 64},
        },
        "integration": {
            "pull_request": f"{verifier.WEB}/pull/149", "head_sha": "d" * 40, "base_sha": "e" * 40,
            "owner_id": verifier.OWNER_ID, "approved_at": stamp(NOW - timedelta(minutes=10)),
            "merged_at": stamp(NOW - timedelta(minutes=9)), "native_run_id": 199,
            "native_run_attempt": 1, "policy_revision": "f" * 40,
            "trusted_receipt_digest": digest("integration receipt"),
            "premerge_protection_verified_at": stamp(NOW - timedelta(minutes=12)),
            "postmerge_protection_verified_at": stamp(NOW - timedelta(minutes=8)),
            "protection_verified_at": stamp(NOW - timedelta(minutes=1)),
        },
        "verified_at": stamp(NOW - timedelta(seconds=30)),
    }


def policy(record):
    images = {
        "runtime": f"registry.example.invalid/slickflow/slickflow-runtime@{record['platforms']['linux/arm64']['runtime']}",
        "migration": f"registry.example.invalid/slickflow/slickflow-migration@{record['platforms']['linux/amd64']['migration']}",
    }
    return {
        "schema_version": 3, "release": RELEASE,
        "transition": "preserve-initialized-remove-bootstrap-v1",
        "environment": authorization.ENVIRONMENT, "backup_status": "owner-deferred-123",
        "candidate_sha256": digest("candidate bytes"),
        "integration_receipt_sha256": record["integration"]["trusted_receipt_digest"],
        "workflow_sha256": digest("workflow"), "previous_registration_sha256": digest("registration"),
        "configuration_sha256": digest("configuration"), "runtime_recipe_sha256": digest("runtime recipe"),
        "migration_recipe_sha256": digest("migration recipe"), "receipt_overlay_sha256": digest("overlay"),
        "bootstrap_plan_sha256": digest("bootstrap plan"), "registry_binding_sha256": PIN,
        "source_revision": SHA, "configuration_revision": CONFIG, "workflow_revision": SHA,
        "publication_run_id": 200, "publication_run_attempt": 1, "images": images,
        "previous_runtime": {"image": f"registry.example.invalid/slickflow/slickflow-runtime@sha256:{'5' * 64}",
                             "source_revision": "6" * 40, "configuration_revision": "7" * 40},
        "expires_at": stamp(NOW + timedelta(minutes=30)),
    }


class Broker:
    def __init__(self, policy_bytes):
        self.pin = "sha256:" + hashlib.sha256(policy_bytes).hexdigest()

    def approval(self, _release):
        return {"release_id": RELEASE, "approved_by_owner_id": verifier.OWNER_ID,
                "revoked": False, "policy_sha256": self.pin,
                "approved_at": stamp(NOW - timedelta(minutes=2)),
                "expires_at": stamp(NOW + timedelta(minutes=30))}

    def enrollment(self):
        return {"repository": verifier.REPOSITORY, "repository_id": verifier.REPOSITORY_ID,
                "repository_owner_id": verifier.OWNER_ID,
                "workflow_ref": authorization.WORKFLOW_REF, "workflow_sha": SHA,
                "workflow_sha256": digest("workflow"), "environment": authorization.ENVIRONMENT}

    def dispatch(self, _release):
        return {"repository": verifier.REPOSITORY, "repository_id": verifier.REPOSITORY_ID,
                "repository_owner_id": verifier.OWNER_ID, "ref": verifier.REF,
                "event_name": "workflow_dispatch", "environment": authorization.ENVIRONMENT,
                "workflow_ref": authorization.WORKFLOW_REF, "workflow_sha": SHA,
                "run_id": 300, "run_attempt": 1}

    def readiness(self, _release):
        policy_record = self.policy_record
        return {"compatibility": "compatible-initialized", "ingress": "closed",
                "old_runtime": "stopped-and-fenced", "locks": "database-and-pi",
                "consumer_pulls": policy_record["images"], "target_configuration": "receipt-only-execution-disabled",
                **{key: policy_record[key] for key in ("previous_registration_sha256", "configuration_sha256",
                    "runtime_recipe_sha256", "migration_recipe_sha256", "receipt_overlay_sha256",
                    "bootstrap_plan_sha256")}, "previous_runtime": policy_record["previous_runtime"],
                "observed_at": stamp(NOW - timedelta(seconds=15))}


class DeploymentAuthorizationTest(unittest.TestCase):
    def setUp(self):
        self.candidate = candidate()
        self.candidate_bytes = json.dumps(self.candidate, sort_keys=True).encode()
        self.policy = policy(self.candidate)
        self.policy["candidate_sha256"] = "sha256:" + hashlib.sha256(self.candidate_bytes).hexdigest()
        self.policy_bytes = json.dumps(self.policy, sort_keys=True).encode()
        self.broker = Broker(self.policy_bytes)
        self.broker.policy_record = self.policy
        run = github_run(200, SHA, "push", "main", 1, stamp(NOW)) | {"workflow_id": 41}
        self.publication_readback = self.enterContext(patch.object(authorization, "github", return_value=run))

    def execute(self, *, candidate_bytes=None, policy_bytes=None, broker=None, fresh=None, registry=REGISTRY):
        return authorization.authorize(
            RELEASE, policy_bytes or self.policy_bytes, candidate_bytes or self.candidate_bytes,
            "fixture-receipt.json", registry, broker or self.broker,
            verify_release=fresh or (lambda *_args: self.candidate), now=lambda: NOW,
        )

    def patches(self):
        return (
            patch.object(authorization, "verify_recipes"),
            patch.object(authorization, "verify_enrollment", return_value=77),
            patch.object(authorization, "verify_dispatch"),
            patch.object(authorization, "verify_main_revision"),
        )

    def test_exact_main_candidate_and_preserving_readbacks_authorize(self):
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            self.assertEqual(self.execute(), self.broker.pin)

    def test_separate_workflow_pin_keeps_artifact_and_dispatch_identities_distinct(self):
        workflow = "9" * 40
        self.policy["workflow_revision"] = workflow
        raw = json.dumps(self.policy, sort_keys=True).encode()
        broker = Broker(raw)
        broker.policy_record = self.policy
        broker.enrollment = lambda: Broker.enrollment(self.broker) | {"workflow_sha": workflow}
        broker.dispatch = lambda release: Broker.dispatch(self.broker, release) | {"workflow_sha": workflow}
        with self.patches()[0], self.patches()[1] as enrollment, self.patches()[2] as dispatch, \
                self.patches()[3] as main, patch.object(authorization, "verify_workflow_source") as source:
            self.assertEqual(self.execute(policy_bytes=raw, broker=broker), broker.pin)
            enrollment.assert_called_once_with(workflow, self.policy["workflow_sha256"])
            source.assert_called_once_with(SHA, workflow)
            dispatch.assert_called_once_with(broker.dispatch(RELEASE), workflow, 77)
            main.assert_called_once_with(workflow)
            self.assertEqual(self.publication_readback.return_value["head_sha"], SHA)

    def test_later_workflow_requires_release_workflow_bytes_and_source_ancestry(self):
        workflow = "9" * 40
        comparison = {"status": "ahead", "base_commit": {"sha": SHA}, "merge_base_commit": {"sha": SHA}}
        with patch.object(authorization, "verified_file") as file, \
                patch.object(authorization, "github", return_value=comparison) as github:
            authorization.verify_workflow_source(SHA, workflow)
            file.assert_called_once_with(authorization.WORKFLOW, SHA)
            github.assert_called_once_with(f"{verifier.API}/compare/{SHA}...{workflow}?per_page=1")
        for change in ({"status": "diverged"}, {"status": "behind"},
                       {"base_commit": {"sha": workflow}}, {"merge_base_commit": {"sha": workflow}}):
            with self.subTest(change=change), patch.object(authorization, "verified_file"), \
                    patch.object(authorization, "github", return_value=comparison | change):
                with self.assertRaisesRegex(verifier.Rejected, "not an ancestor"):
                    authorization.verify_workflow_source(SHA, workflow)
        with patch.object(authorization, "verified_file", side_effect=verifier.Rejected("changed workflow")), \
                patch.object(authorization, "github") as github:
            with self.assertRaisesRegex(verifier.Rejected, "changed workflow"):
                authorization.verify_workflow_source(SHA, workflow)
            github.assert_not_called()

    def test_dispatch_and_main_reject_artifact_revision_as_workflow_pin(self):
        workflow = "9" * 40
        with patch.object(authorization, "github", return_value={
                "ref": verifier.REF, "object": {"sha": SHA, "type": "commit"}}):
            with self.assertRaisesRegex(verifier.Rejected, "not the current exact main"):
                authorization.verify_main_revision(workflow)
        with self.assertRaisesRegex(verifier.Rejected, "dispatch identity differs"):
            authorization.verify_dispatch(self.broker.dispatch(RELEASE), workflow, 77)

    def test_main_readback_accepts_provider_metadata_but_requires_exact_commit(self):
        response = {"ref": verifier.REF, "url": "https://api.github.com/synthetic/ref",
                    "object": {"sha": SHA, "type": "commit", "url": "https://api.github.com/synthetic/commit"}}
        with patch.object(authorization, "github", return_value=response):
            authorization.verify_main_revision(SHA)
        for field, value in (("sha", "9" * 40), ("type", "tag")):
            with self.subTest(field=field), patch.object(authorization, "github", return_value={
                    **response, "object": response["object"] | {field: value}}):
                with self.assertRaisesRegex(verifier.Rejected, "not the current exact main"):
                    authorization.verify_main_revision(SHA)

    def test_new_publication_attempt_after_reverification_denies(self):
        self.publication_readback.return_value["run_attempt"] = 2
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            with self.assertRaisesRegex(verifier.Rejected, "publication attempt changed"):
                self.execute()

    def test_candidate_digest_branch_attempt_registry_or_image_mismatch_denies(self):
        for change in ("ref", "run_attempt", "registry_binding_sha256"):
            with self.subTest(change=change), self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
                changed = dict(self.candidate)
                changed[change] = "refs/heads/feature/branch" if change == "ref" else 99
                raw = json.dumps(changed, sort_keys=True).encode()
                with self.assertRaises(verifier.Rejected):
                    self.execute(candidate_bytes=raw)

    def test_current_candidate_reverification_and_exact_policy_image_pair_are_required(self):
        changed = dict(self.candidate)
        changed["source_revision"] = "8" * 40
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            with self.assertRaises(verifier.Rejected):
                self.execute(fresh=changed)
        changed_policy = dict(self.policy)
        changed_policy["images"] = {**self.policy["images"], "runtime": "ghcr.io/skizzay/slickflow-runtime:latest"}
        raw = json.dumps(changed_policy, sort_keys=True).encode()
        broker = Broker(raw)
        broker.policy_record = changed_policy
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            with self.assertRaises(verifier.Rejected):
                self.execute(policy_bytes=raw, broker=broker)

    def test_revocation_stale_approval_stale_readiness_and_registry_change_deny(self):
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            with self.assertRaises(authorization.RegistryError):
                self.execute(registry="other.example.invalid/slickflow")
            revoked = Broker(self.policy_bytes)
            revoked.policy_record = self.policy
            revoked.approval = lambda _release: {"revoked": True, "policy_sha256": revoked.pin}
            with self.assertRaisesRegex(verifier.Rejected, "approval is unavailable or revoked"):
                self.execute(broker=revoked)
            other_owner = Broker(self.policy_bytes)
            other_owner.policy_record = self.policy
            other_owner.approval = lambda release: self.broker.approval(release) | {"approved_by_owner_id": 0}
            with self.assertRaisesRegex(verifier.Rejected, "approval is unavailable or revoked"):
                self.execute(broker=other_owner)
            stale = Broker(self.policy_bytes)
            stale.policy_record = self.policy
            for observed_at in (NOW - timedelta(minutes=2), NOW + timedelta(seconds=1)):
                with self.subTest(observed_at=observed_at):
                    snapshot = self.broker.readiness(RELEASE) | {"observed_at": stamp(observed_at)}
                    stale.readiness = lambda _release: snapshot
                    with self.assertRaisesRegex(verifier.Rejected, "readiness is stale or has an invalid observation time"):
                        self.execute(broker=stale)

    def test_approval_must_name_owner_and_current_release_and_enrollment_must_match(self):
        bad_owner = Broker(self.policy_bytes)
        bad_owner.policy_record = self.policy
        bad_owner.approval = lambda _release: {
            "release_id": RELEASE, "approved_by_owner_id": verifier.OWNER_ID + 1,
            "revoked": False, "policy_sha256": bad_owner.pin,
            "approved_at": stamp(NOW - timedelta(minutes=2)),
            "expires_at": stamp(NOW + timedelta(minutes=30)),
        }
        bad_enrollment = Broker(self.policy_bytes)
        bad_enrollment.policy_record = self.policy
        bad_enrollment.enrollment = lambda: {**Broker.enrollment(self.broker), "workflow_sha": "9" * 40}
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            with self.assertRaises(verifier.Rejected):
                self.execute(broker=bad_owner)
            with self.assertRaises(verifier.Rejected):
                self.execute(broker=bad_enrollment)

    def test_expired_or_wrong_release_approval_denies(self):
        expired = Broker(self.policy_bytes)
        expired.policy_record = self.policy
        expired.approval = lambda _release: {
            "release_id": RELEASE, "approved_by_owner_id": verifier.OWNER_ID,
            "revoked": False, "policy_sha256": expired.pin,
            "approved_at": stamp(NOW - timedelta(minutes=10)),
            "expires_at": stamp(NOW - timedelta(seconds=1)),
        }
        wrong_release = Broker(self.policy_bytes)
        wrong_release.policy_record = self.policy
        wrong_release.approval = lambda _release: {
            "release_id": "0" * 32, "approved_by_owner_id": verifier.OWNER_ID,
            "revoked": False, "policy_sha256": wrong_release.pin,
            "approved_at": stamp(NOW - timedelta(minutes=2)),
            "expires_at": stamp(NOW + timedelta(minutes=30)),
        }
        with self.patches()[0], self.patches()[1], self.patches()[2], self.patches()[3]:
            for broker in (expired, wrong_release):
                with self.subTest(broker=broker), self.assertRaises(verifier.Rejected):
                    self.execute(broker=broker)

    def test_bootstrap_reconciliation_requires_original_snapshot_and_matching_journal(self):
        snap = {"state": "original", "preservation_sha256": digest("preservation")}
        self.assertEqual(authorization.reconcile_removal(self.broker.pin, self.policy["bootstrap_plan_sha256"], snap, None),
                         "record-original")
        journal = {"policy_sha256": self.broker.pin, "plan_sha256": self.policy["bootstrap_plan_sha256"],
                   "original_preservation_sha256": snap["preservation_sha256"]}
        self.assertEqual(authorization.reconcile_removal(self.broker.pin, self.policy["bootstrap_plan_sha256"], snap, journal),
                         "remove")
        self.assertEqual(authorization.reconcile_removal(self.broker.pin, self.policy["bootstrap_plan_sha256"],
                         {"state": "target", "preservation_sha256": snap["preservation_sha256"]}, journal),
                         "continue-with-workflow-free-runtime")
        with self.assertRaises(verifier.Rejected):
            authorization.reconcile_removal(self.broker.pin, self.policy["bootstrap_plan_sha256"],
                                             {"state": "target", "preservation_sha256": snap["preservation_sha256"]}, None)


if __name__ == "__main__":
    unittest.main()
