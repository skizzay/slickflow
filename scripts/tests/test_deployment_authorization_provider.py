"""Exercise #138 using the real #136 verifier with provider fixtures."""
from base64 import b64encode
import hashlib
import json
import unittest
from unittest.mock import patch

import test_deployment_authorization as contract
import test_release_candidate as provider


authorization = contract.authorization


class DeploymentProviderTest(unittest.TestCase):
    def test_default_verifier_checks_actual_main_build_recipe_enrollment_and_dispatch(self):
        fixture = provider.ReleaseCandidateTest()
        self.addCleanup(fixture.doCleanups)
        fixture.setUp()
        github = fixture.github_responses
        main_path = f"{provider.API}/git/ref/heads/main"
        github[main_path]["object"]["sha"] = provider.SOURCE
        github[f"{provider.API}/compare/{provider.SOURCE}...{provider.SOURCE}?per_page=1"] = {
            "status": "identical", "merge_base_commit": {"sha": provider.SOURCE},
            "base_commit": {"sha": provider.SOURCE},
        }
        status, output, error = fixture.cli()
        self.assertEqual((status, error), (0, ""))
        record = json.loads(output)
        raw_candidate = output.encode()
        workflow = (provider.ROOT / authorization.WORKFLOW).read_bytes()
        raw_workflow_sha = hashlib.sha1(f"blob {len(workflow)}\0".encode() + workflow).hexdigest()
        workflow_path = f"{provider.API}/contents/{authorization.WORKFLOW}?ref={provider.SOURCE}"
        github[workflow_path] = {"path": authorization.WORKFLOW, "type": "file", "sha": raw_workflow_sha}
        github[f"{provider.API}/actions/workflows/deploy-control-plane.yaml"] = {
            "id": 77, "path": authorization.WORKFLOW, "name": authorization.WORKFLOW_NAME, "state": "active",
        }
        dispatch_run = {
            "id": 300, "run_attempt": 1, "workflow_id": 77, "path": authorization.WORKFLOW,
            "event": "workflow_dispatch", "head_branch": "main", "head_sha": provider.SOURCE,
            "status": "in_progress", "repository": provider.REPO, "head_repository": provider.REPO,
        }
        github[f"{provider.API}/actions/runs/300"] = dispatch_run
        recipes = {}
        for key, name in authorization.RECIPES.items():
            path = f"deployment/control-plane/{name}"
            body = (provider.ROOT / path).read_bytes()
            github[f"{provider.API}/contents/{path}?ref={provider.CONFIGURATION}"] = {
                "type": "file", "path": path, "encoding": "base64", "content": b64encode(body).decode(),
            }
            recipes[key] = authorization.digest(body)
        policy = contract.policy(record) | {
            "candidate_sha256": authorization.digest(raw_candidate), "configuration_revision": provider.CONFIGURATION,
            "source_revision": provider.SOURCE, "workflow_revision": provider.SOURCE,
            "workflow_sha256": authorization.digest(workflow),
            "publication_run_id": provider.RUN_ID, "publication_run_attempt": provider.ATTEMPT,
            "registry_binding_sha256": provider.PIN, **recipes,
            "images": {
                "runtime": provider.REGISTRY.reference("runtime", record["platforms"]["linux/arm64"]["runtime"]),
                "migration": provider.REGISTRY.reference("migration", record["platforms"]["linux/amd64"]["migration"]),
            },
        }
        raw_policy = json.dumps(policy).encode()
        broker = contract.Broker(raw_policy)
        broker.policy_record = policy

        def authorize():
            return authorization.authorize(
                contract.RELEASE, raw_policy, raw_candidate, fixture.receipt_path, provider.BINDING,
                broker, now=lambda: contract.NOW,
            )

        enrollment = broker.enrollment() | {
            "workflow_sha": provider.SOURCE, "workflow_sha256": policy["workflow_sha256"],
        }
        dispatch = broker.dispatch(contract.RELEASE) | {"workflow_sha": provider.SOURCE}
        with patch.object(broker, "enrollment", return_value=enrollment), \
                patch.object(broker, "dispatch", return_value=dispatch):
            self.assertEqual(authorize(), broker.pin)
            for record, field, value in (
                (github[provider.RUN_PATH], "head_branch", "epic/128"),
                (github[provider.RUN_PATH], "run_attempt", provider.ATTEMPT + 1),
                (dispatch_run, "run_attempt", 2),
                (dispatch, "workflow_ref", authorization.WORKFLOW_REF.replace("/heads/main", "/heads/*")),
                (github[workflow_path], "sha", provider.HEAD),
                (github[main_path]["object"], "sha", provider.CURRENT_MAIN),
            ):
                with self.subTest(field=field, value=value), patch.dict(record, {field: value}):
                    with self.assertRaises(authorization.Rejected):
                        authorize()
