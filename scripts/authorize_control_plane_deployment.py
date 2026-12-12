"""Authorization contract for the existing protected maintenance broker.

The broker authenticates approval, enrollment, dispatch and host readbacks.
This module reads provider evidence, binds it to those readbacks, and returns
no execution authority beyond the broker's existing approved operation.
"""

from base64 import b64decode
from datetime import datetime, timedelta, timezone
import json

from control_plane_registry import BINDING_FIELD, DIGEST, Registry, RegistryError
from verify_release_candidate import (
    API, OWNER_ID, REF, REPOSITORY, REPOSITORY_ID, ROOT, SHA, Rejected, digest,
    expect, github, identifier, instant, json_object, matches, require,
    verified_file, verify_candidate, verify_workflow_run,
)


WORKFLOW = ".github/workflows/deploy-control-plane.yaml"
WORKFLOW_NAME = "Control-plane protected maintenance"
WORKFLOW_REF = f"{REPOSITORY}/{WORKFLOW}@{REF}"
ENVIRONMENT = "control-plane-production"
RELEASE = r"[0-9a-f]{32}"
MAX_RECORD = 32_768
MAX_READINESS_AGE = timedelta(minutes=1)
RECIPES = {
    "runtime_recipe_sha256": "compose.yaml",
    "migration_recipe_sha256": "compose.migration.yaml",
    "receipt_overlay_sha256": "compose.webhook.yaml",
}
POLICY_DIGESTS = (
    "candidate_sha256", "integration_receipt_sha256", "workflow_sha256",
    "previous_registration_sha256", "configuration_sha256", "runtime_recipe_sha256",
    "migration_recipe_sha256", "receipt_overlay_sha256", "bootstrap_plan_sha256", BINDING_FIELD,
)


def pinned_record(data, pin):
    require(
        isinstance(data, bytes) and len(data) <= MAX_RECORD and matches(pin, DIGEST) and digest(data) == pin,
        "Deployment evidence differs from its independently approved pin.",
    )
    try:
        return json_object(data)
    except (ValueError, RecursionError):
        raise Rejected("Deployment evidence is malformed.") from None


def verify_enrollment(revision, workflow_digest):
    """Read back the actual main revision and deployment workflow bytes."""
    require(matches(revision, SHA) and matches(workflow_digest, DIGEST),
            "Deployment workflow enrollment requires an exact revision and workflow digest.")
    require(digest((ROOT / WORKFLOW).read_bytes()) == workflow_digest,
            "The deployment workflow differs from the approved workflow digest.")
    verified_file(WORKFLOW, revision)
    verify_main_revision(revision)
    workflow = github(f"{API}/actions/workflows/deploy-control-plane.yaml")
    expect(workflow, {"path": WORKFLOW, "name": WORKFLOW_NAME, "state": "active"},
           "GitHub deployment workflow identity is unavailable or inconsistent.")
    return identifier(workflow.get("id"), "GitHub did not identify the deployment workflow.")


def verify_workflow_source(source_revision, workflow_revision):
    """Permit a later main workflow only with the release's exact workflow bytes."""
    if source_revision == workflow_revision:
        return
    verified_file(WORKFLOW, source_revision)
    comparison = github(f"{API}/compare/{source_revision}...{workflow_revision}?per_page=1")
    message = "The approved artifact source is not an ancestor of the pinned deployment workflow."
    require(comparison.get("status") == "ahead", message)
    expect(comparison.get("base_commit"), {"sha": source_revision}, message)
    expect(comparison.get("merge_base_commit"), {"sha": source_revision}, message)


def verify_main_revision(revision):
    reference = github(f"{API}/git/ref/heads/main")
    message = "The deployment workflow pin is not the current exact main revision."
    expect(reference, {"ref": REF}, message)
    expect(reference.get("object"), {"sha": revision, "type": "commit"}, message)


def verify_recipes(policy):
    revision = policy["configuration_revision"]
    for key, name in RECIPES.items():
        path = f"deployment/control-plane/{name}"
        entry = github(f"{API}/contents/{path}?ref={revision}")
        expect(entry, {"path": path, "type": "file", "encoding": "base64"},
               "The approved configuration recipe is unavailable at its exact revision.")
        content = b64decode("".join(entry["content"].splitlines()), validate=True)
        require(len(content) <= MAX_RECORD and digest(content) == policy[key],
                "The immutable configuration recipe differs from the deployment policy.")


def verify_dispatch(dispatch, revision, workflow_id):
    """Compare the authenticated broker context to the current GitHub dispatch."""
    expect(dispatch, {
        "repository": REPOSITORY,
        "repository_id": REPOSITORY_ID,
        "repository_owner_id": OWNER_ID,
        "ref": REF,
        "event_name": "workflow_dispatch",
        "environment": ENVIRONMENT,
        "workflow_ref": WORKFLOW_REF,
        "workflow_sha": revision,
    }, "Protected dispatch identity differs from the approved deployment workflow.")
    run_id = identifier(dispatch.get("run_id"), "Protected dispatch run ID is unavailable.")
    attempt = identifier(dispatch.get("run_attempt"), "Protected dispatch attempt is unavailable.")
    run = github(f"{API}/actions/runs/{run_id}")
    expect(run, {
        "id": run_id, "run_attempt": attempt, "workflow_id": workflow_id, "path": WORKFLOW,
        "event": "workflow_dispatch", "head_branch": "main", "head_sha": revision, "status": "in_progress",
    }, "The protected dispatch is not the current exact main deployment attempt.")
    for key in ("repository", "head_repository"):
        expect(run.get(key), {"id": REPOSITORY_ID, "full_name": REPOSITORY},
               "The protected dispatch repository identity differs.")


def comparable_candidate(record):
    """Verification times change on reread; all stable evidence must agree."""
    record = record.copy()
    record.pop("verified_at")
    integration = record["integration"].copy()
    integration.pop("protection_verified_at")
    record["integration"] = integration
    return json.dumps(record, sort_keys=True, allow_nan=False)


def authorize(release_id, policy_bytes, candidate_bytes, receipt_path, registry_binding, broker, *,
              verify_release=verify_candidate, now=lambda: datetime.now(timezone.utc)):
    """Check one initialized-service release under active broker serialization.

    Broker methods approval, enrollment, dispatch and readiness must read trusted
    stores or systems independently of the policy and candidate. Dispatch is
    available only for a current owner-approved, admitted run/attempt bound to
    this release. Readiness is available only while both maintenance locks are held.
    An unavailable check must deny the operation.
    """
    try:
        return _authorize(release_id, policy_bytes, candidate_bytes, receipt_path, registry_binding, broker,
                          verify_release, now)
    except (Rejected, RegistryError):
        raise
    except (AttributeError, KeyError, OSError, RecursionError, TypeError, ValueError):
        raise Rejected("Deployment evidence is unavailable or malformed. Keep the operation fenced.") from None


def _authorize(release_id, policy_bytes, candidate_bytes, receipt_path, registry_binding, broker, verify_release, now):
    require(matches(release_id, RELEASE), "An opaque approved release ID is required.")
    approval = broker.approval(release_id)
    expect(approval, {"release_id": release_id, "approved_by_owner_id": OWNER_ID, "revoked": False},
           "Release approval is unavailable or revoked.")
    pin = approval.get("policy_sha256")
    policy = pinned_record(policy_bytes, pin)
    expect(policy, {
        "schema_version": 3, "release": release_id, "transition": "preserve-initialized-remove-bootstrap-v1",
        "environment": ENVIRONMENT, "backup_status": "owner-deferred-123",
    }, "The release policy does not approve the initialized preserving transition.")
    require(all(matches(policy.get(key), DIGEST) for key in POLICY_DIGESTS),
            "Required deployment policy digests are unavailable.")
    require(all(matches(policy.get(key), SHA) for key in
                ("source_revision", "configuration_revision", "workflow_revision")),
            "Deployment policy requires exact source, configuration and workflow revisions.")
    revision = policy["source_revision"]
    workflow_revision = policy["workflow_revision"]
    check_approval(approval, pin, policy, now())

    registry = Registry.parse(registry_binding)
    registry.require_pin(policy[BINDING_FIELD])
    candidate = pinned_record(candidate_bytes, policy["candidate_sha256"])
    run_id = identifier(policy.get("publication_run_id"), "An approved publication run is required.")
    attempt = identifier(policy.get("publication_run_attempt"), "An approved publication attempt is required.")
    expect(candidate, {
        "schema_version": 2, "repository": REPOSITORY, "ref": REF, "source_revision": revision,
        "configuration_revision": policy["configuration_revision"], "run_id": run_id, "run_attempt": attempt,
        BINDING_FIELD: registry.binding_sha256,
    }, "The release candidate differs from the approved main source, run, configuration or registry.")
    expect(candidate.get("integration"), {"trusted_receipt_digest": policy["integration_receipt_sha256"]},
           "The release candidate does not bind the approved integration evidence.")
    fresh = verify_release(
        run_id, revision, policy["configuration_revision"], receipt_path, policy["integration_receipt_sha256"],
    )
    require(comparable_candidate(candidate) == comparable_candidate(fresh),
            "The release candidate differs from independently verified current evidence.")

    verify_recipes(policy)
    images = {
        "runtime": registry.reference("runtime", fresh["platforms"]["linux/arm64"]["runtime"]),
        "migration": registry.reference("migration", fresh["platforms"]["linux/amd64"]["migration"]),
    }
    expect(policy, {"images": images}, "The policy must bind the exact native Forgejo image references.")

    expect(broker.enrollment(), {
        "repository": REPOSITORY, "repository_id": REPOSITORY_ID, "repository_owner_id": OWNER_ID,
        "workflow_ref": WORKFLOW_REF, "workflow_sha": workflow_revision, "workflow_sha256": policy["workflow_sha256"],
        "environment": ENVIRONMENT,
    }, "The installed deployment enrollment does not match the exact reviewed main workflow.")
    workflow_id = verify_enrollment(workflow_revision, policy["workflow_sha256"])
    verify_workflow_source(revision, workflow_revision)

    readiness = broker.readiness(release_id)
    expect(readiness, {
        "compatibility": "compatible-initialized", "ingress": "closed", "old_runtime": "stopped-and-fenced",
        "locks": "database-and-pi", "consumer_pulls": images,
        "target_configuration": "receipt-only-execution-disabled",
        **{key: policy[key] for key in (
            "previous_registration_sha256", "configuration_sha256", "runtime_recipe_sha256",
            "migration_recipe_sha256", "receipt_overlay_sha256", "bootstrap_plan_sha256",
        )},
    }, "Host, previous runtime, configuration or maintenance readiness differs from the approved transition.")
    previous = policy.get("previous_runtime")
    require(isinstance(previous, dict) and set(previous) == {"image", "source_revision", "configuration_revision"}
            and matches(previous["source_revision"], SHA) and matches(previous["configuration_revision"], SHA)
            and matches(previous["image"], rf"[^\s@]+@{DIGEST}"),
            "A previous immutable runtime and configuration identity is required.")
    expect(readiness, {"previous_runtime": previous}, "The observed previous runtime differs from the approved identity.")

    # Read current run, main and approval state before the broker advances.
    verify_dispatch(broker.dispatch(release_id), workflow_revision, workflow_id)
    latest = github(f"{API}/actions/runs/{run_id}")
    require(verify_workflow_run(latest, run_id, fresh["workflow_id"], revision, "main", (fresh["event"],)) == attempt,
            "The approved publication attempt changed during deployment authorization.")
    verify_main_revision(workflow_revision)
    checked_at = now()
    observed_at = instant(readiness.get("observed_at"))
    require(timedelta() <= checked_at - observed_at <= MAX_READINESS_AGE,
            "Maintenance readiness is stale or has an invalid observation time.")
    check_approval(broker.approval(release_id), pin, policy, checked_at)
    return pin


def check_approval(approval, pin, policy, now):
    expect(approval, {
        "release_id": policy["release"], "approved_by_owner_id": OWNER_ID,
        "revoked": False, "policy_sha256": pin,
    }, "Release approval changed, was revoked or lacks owner authorization.")
    require(
        instant(approval.get("approved_at")) <= now < instant(approval.get("expires_at"))
        and now < instant(policy.get("expires_at")),
        "Release approval or policy is stale, expired or not yet valid.",
    )


def reconcile_removal(policy_pin, plan_pin, snapshot, journal):
    """Choose the next removal step using a fenced readback and durable broker journal.

    The broker records the original snapshot before mutation and loads the
    journal scoped to the same supervised operation. It keeps ingress
    closed and the old runtime fenced when any evidence is missing or differs.
    """
    require(matches(policy_pin, DIGEST) and matches(plan_pin, DIGEST)
            and isinstance(snapshot, dict) and matches(snapshot.get("preservation_sha256"), DIGEST),
            "Preservation evidence is unavailable.")
    state = snapshot.get("state")
    require(state in ("original", "target"), "The bootstrap transition state is unknown.")
    if journal is None:
        require(state == "original", "A target readback requires a matching recorded original state.")
        return "record-original"
    expect(journal, {
        "policy_sha256": policy_pin, "plan_sha256": plan_pin,
        "original_preservation_sha256": snapshot["preservation_sha256"],
    }, "Reconciliation evidence differs from the recorded approved transition.")
    return "remove" if state == "original" else "continue-with-workflow-free-runtime"
