"""Verify the Actions-to-OpenBao exchange without contacting either provider."""

import base64
from contextlib import contextmanager, redirect_stderr, redirect_stdout
from email.message import Message
import hashlib
from io import StringIO
import json
import os
from pathlib import Path
import ssl
import stat
import subprocess
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from urllib.parse import urlencode


SCRIPTS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS))
import get_openbao_publication_credentials as adapter
import publish_control_plane


GITHUB_HOST = "example.actions.githubusercontent.com"
BAO_HOST = "openbao.private.invalid"
GITHUB_PATH = "/_apis/oidc/idtoken?api-version=2.0"
BAO_LOGIN = "/v1/auth/synthetic-jwt/login"
BAO_READ = "/v1/synthetic-kv/data/synthetic/publisher"
BAO_REVOKE = "/v1/auth/token/revoke-self"
AUDIENCE = "urn:synthetic/publication"
POLICY = "synthetic-policy"
OIDC_REQUEST_TOKEN = "synthetic-oidc-request-token"
BAO_TOKEN = "synthetic-bao-service-token"
FORGEJO_PAT = "synthetic-forgejo-pat"
REGISTRY = "forgejo.private.invalid/synthetic-namespace"
USERNAME = "synthetic-publisher"
PIN = "sha256:" + hashlib.sha256(REGISTRY.encode()).hexdigest()
REVISION = "d" * 40
WORKFLOW_REF = "skizzay/slickflow/.github/workflows/control-plane.yaml@refs/heads/main"
CLAIMS = {
    "iss": "https://token.actions.githubusercontent.com", "aud": AUDIENCE,
    "sub": "synthetic-enrolled-subject",
    "repository": "skizzay/slickflow", "repository_id": "1416953123", "repository_owner_id": "972461",
    "environment": "control-plane-publication", "ref": "refs/heads/main", "ref_type": "branch",
    "ref_protected": "true", "sha": REVISION,
    "workflow_ref": WORKFLOW_REF, "workflow_sha": REVISION,
    "run_id": "123", "run_attempt": "2", "event_name": "push",
}
SECRET_RESPONSE = b"synthetic upstream diagnostic with " + REGISTRY.encode() + b" " + BAO_TOKEN.encode()


def encoded_jwt(claims):
    payload = base64.urlsafe_b64encode(json.dumps(claims).encode()).decode().rstrip("=")
    return f"header.{payload}.signature"


class Response:
    def __init__(self, status, data=None, *, content_type="application/json", location=None):
        self.status = status
        self.data = data if isinstance(data, bytes) else json.dumps(data).encode()
        self.headers = Message()
        self.headers["Content-Type"] = content_type
        if location:
            self.headers["Location"] = location

    def read(self, limit):
        return self.data[:limit]

    def __enter__(self):
        return self

    def __exit__(self, *args):
        pass


class OpenBaoPublicationTest(unittest.TestCase):
    def setUp(self):
        self.directory = Path(self.enterContext(TemporaryDirectory())).resolve()
        self.handoff = self.directory / "slickflow-forgejo-publication.json"
        self.config = {
            "origin": f"https://{BAO_HOST}", "jwt_mount": "synthetic-jwt", "role": "synthetic-role",
            "kv_mount": "synthetic-kv", "publisher_path": "synthetic/publisher",
            "audience": AUDIENCE, "policy": POLICY,
        }
        self.env = {
            "GITHUB_REPOSITORY": "skizzay/slickflow", "GITHUB_REPOSITORY_ID": "1416953123",
            "GITHUB_REPOSITORY_OWNER_ID": "972461", "GITHUB_REF": "refs/heads/main",
            "GITHUB_REF_TYPE": "branch", "GITHUB_REF_PROTECTED": "true",
            "GITHUB_SHA": REVISION, "GITHUB_EVENT_NAME": "push", "GITHUB_WORKFLOW_REF": WORKFLOW_REF,
            "GITHUB_WORKFLOW_SHA": REVISION, "GITHUB_RUN_ID": "123", "GITHUB_RUN_ATTEMPT": "2",
            "GITHUB_ACTIONS": "true", "GITHUB_SERVER_URL": "https://github.com",
            "ACTIONS_ID_TOKEN_REQUEST_URL": f"https://{GITHUB_HOST}{GITHUB_PATH}",
            "ACTIONS_ID_TOKEN_REQUEST_TOKEN": OIDC_REQUEST_TOKEN,
            "RUNNER_TEMP": str(self.directory), "SLICKFLOW_REGISTRY_AUTH_FILE": str(self.handoff),
            "SLICKFLOW_REGISTRY_BINDING_SHA256": PIN, "SLICKFLOW_OPENBAO_CONFIG": json.dumps(self.config),
        }
        self.pat = {"registry": REGISTRY, "registry_binding_sha256": PIN, "username": USERNAME,
                    "token": FORGEJO_PAT, "scope": "write:package", "created_at": "2026-11-28T12:30:00+00:00"}
        self.lease = {"client_token": BAO_TOKEN, "token_type": "service", "lease_duration": 300,
                      "policies": [POLICY], "token_policies": [POLICY], "renewable": True}
        self.metadata = {"version": 1, "destroyed": False, "deletion_time": ""}
        self.responses = {}
        self.calls = []
        self.transports = []
        self.enterContext(patch.object(adapter, "HTTPSConnection", side_effect=self.transport))
        self.checkout = self.enterContext(patch.object(adapter.subprocess, "run", return_value=subprocess.CompletedProcess(
            ["git", "rev-parse", "HEAD"], 0, stdout=REVISION.encode() + b"\n",
        )))

    def transport(self, host, *, context, timeout):
        self.assertTrue(context.check_hostname)
        self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
        self.assertEqual(timeout, 10)
        fixture = self

        class Transport:
            def request(self, method, path, *, body, headers):
                fixture.calls.append((host, method, path, body, headers))

            def getresponse(self):
                _, _, path, _, _ = fixture.calls[-1]
                response = fixture.responses[path]
                if isinstance(response, Exception):
                    raise response
                return response

            def close(self):
                fixture.transports.append(host)

        return Transport()

    @property
    def oidc_path(self):
        return f"{GITHUB_PATH}&{urlencode({'audience': AUDIENCE})}"

    def fixtures(self, claims=None):
        self.responses = {
            self.oidc_path: Response(200, {"value": encoded_jwt(CLAIMS if claims is None else claims)}),
            BAO_LOGIN: Response(200, {"auth": self.lease}),
            BAO_READ: Response(200, {"data": {"data": self.pat, "metadata": self.metadata}}),
            BAO_REVOKE: Response(204),
        }
        self.calls.clear()
        self.transports.clear()

    def run_adapter(self, **env_overrides):
        stdout, stderr = StringIO(), StringIO()
        with patch.dict(os.environ, self.env | env_overrides, clear=True), patch.object(sys, "argv", ["adapter"]), \
                redirect_stdout(stdout), redirect_stderr(stderr):
            status = adapter.main()
        self.assertEqual(stdout.getvalue(), "")
        for value in (BAO_HOST, REGISTRY, FORGEJO_PAT, USERNAME, BAO_TOKEN, OIDC_REQUEST_TOKEN, AUDIENCE,
                      encoded_jwt(CLAIMS), "synthetic upstream diagnostic"):
            self.assertNotIn(value, stderr.getvalue())
        return status, stderr.getvalue()

    def assert_rejected(self, message, paths):
        status, stderr = self.run_adapter()
        self.assertEqual(status, 1)
        self.assertIn(message, stderr)
        self.assertEqual([call[2] for call in self.calls], paths)
        self.assertEqual(list(self.directory.iterdir()), [])

    def test_exact_oidc_login_read_revoke_then_protected_file(self):
        self.fixtures()
        with patch.object(adapter, "write_handoff", wraps=adapter.write_handoff) as write:
            self.assertEqual(self.run_adapter(), (0, ""))
            write.assert_called_once()
        self.assertEqual([(host, method, path) for host, method, path, _, _ in self.calls], [
            (GITHUB_HOST, "GET", self.oidc_path), (BAO_HOST, "POST", BAO_LOGIN),
            (BAO_HOST, "GET", BAO_READ), (BAO_HOST, "POST", BAO_REVOKE),
        ])
        standard_headers = {"Accept": "application/json", "User-Agent": "SlickFlow-Publication/1"}
        self.assertEqual([headers for _, _, _, _, headers in self.calls], [
            standard_headers | {"Authorization": f"Bearer {OIDC_REQUEST_TOKEN}"},
            standard_headers | {"Content-Type": "application/json"},
            *(standard_headers | {"X-Vault-Token": BAO_TOKEN} for _ in range(2)),
        ])
        self.assertEqual(json.loads(self.calls[1][3]), {"role": self.config["role"], "jwt": encoded_jwt(CLAIMS)})
        self.assertEqual(self.transports, [GITHUB_HOST, BAO_HOST, BAO_HOST, BAO_HOST])
        self.assertEqual(list(self.directory.iterdir()), [self.handoff])
        self.assertEqual(stat.S_IMODE(self.handoff.stat().st_mode), 0o600)
        self.assertEqual(self.handoff.stat().st_uid, os.geteuid())
        self.assertEqual(json.loads(self.handoff.read_text()),
                         {key: self.pat[key] for key in ("registry", "registry_binding_sha256", "username", "token")})
        registry, username, token = publish_control_plane.read_credentials(str(self.handoff), PIN)
        self.assertEqual((registry.binding_sha256, username, token), (PIN, USERNAME, FORGEJO_PAT))

    def test_invalid_source_run_attempt_and_workflow_context_cannot_request_oidc(self):
        self.fixtures()
        for key, value in {
            "GITHUB_REPOSITORY": "other/repo", "GITHUB_REF": "refs/heads/epic/128", "GITHUB_EVENT_NAME": "pull_request",
            "GITHUB_ACTIONS": "false", "GITHUB_REPOSITORY_OWNER_ID": "999", "GITHUB_REPOSITORY_ID": "999",
            "GITHUB_REF_TYPE": "tag", "GITHUB_REF_PROTECTED": "false",
            "GITHUB_WORKFLOW_REF": "unreviewed-workflow", "GITHUB_WORKFLOW_SHA": "a" * 40,
            "GITHUB_RUN_ID": "0", "GITHUB_RUN_ATTEMPT": "2/other",
        }.items():
            with self.subTest(key=key):
                self.assertEqual(self.run_adapter(**{key: value})[0], 1)
                self.assertEqual(self.calls, [])
        self.checkout.return_value.stdout = b"bad checkout"
        self.assert_rejected("does not match the selected commit", [])

    def test_bad_oidc_claims_never_leave_github(self):
        for key in CLAIMS.keys() - {"sub"}:
            with self.subTest(key=key):
                self.fixtures(CLAIMS | {key: "unapproved"})
                self.assert_rejected("run-identity check failed", [self.oidc_path])

    def test_missing_or_unsafe_metadata_and_oidc_url_prevent_any_request(self):
        self.fixtures()
        for config in ("", "invalid", json.dumps(self.config | {"token": FORGEJO_PAT}),
                       json.dumps(self.config | {"publisher_path": "fixture/../outside"}),
                       json.dumps(self.config | {"jwt_mount": "mount?query"}),
                       *(json.dumps(self.config | {"origin": value}) for value in
                         (f"http://{BAO_HOST}", f"https://{BAO_HOST}:443", f"https://{BAO_HOST}/prefix",
                          f"https://user@{BAO_HOST}", f"https://{BAO_HOST}?query", f"https://{BAO_HOST}#"))):
            self.assertEqual(self.run_adapter(SLICKFLOW_OPENBAO_CONFIG=config)[0], 1)
        for url in (f"http://{GITHUB_HOST}{GITHUB_PATH}", f"https://unapproved.invalid{GITHUB_PATH}",
                    f"https://{GITHUB_HOST}.unapproved.invalid{GITHUB_PATH}",
                    f"https://{OIDC_REQUEST_TOKEN}@{GITHUB_HOST}{GITHUB_PATH}",
                    f"https://{GITHUB_HOST}{GITHUB_PATH}&audience=unexpected",
                    f"https://{GITHUB_HOST}:443{GITHUB_PATH}"):
            self.assertEqual(self.run_adapter(ACTIONS_ID_TOKEN_REQUEST_URL=url)[0], 1)
        self.assertEqual(self.run_adapter(SLICKFLOW_REGISTRY_BINDING_SHA256="")[0], 1)
        self.assertEqual(self.calls, [])

    def test_redirects_are_rejected_without_forwarding_credentials(self):
        for path, visited, diagnostic in (
            (self.oidc_path, [self.oidc_path], "OIDC request"),
            (BAO_LOGIN, [self.oidc_path, BAO_LOGIN], "login failed"),
            (BAO_READ, [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE], "read failed"),
            (BAO_REVOKE, [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE], "revocation was not confirmed"),
        ):
            with self.subTest(path=path):
                self.fixtures()
                self.responses[path] = Response(307, SECRET_RESPONSE, location="https://unapproved.invalid/elsewhere")
                self.assert_rejected(diagnostic, visited)
                self.assertTrue(all(call[0] in {GITHUB_HOST, BAO_HOST} for call in self.calls))

    def test_tls_timeout_malformed_json_and_oversize_responses_fail_redacted(self):
        for response in (
            ssl.SSLCertVerificationError(1, SECRET_RESPONSE.decode()), TimeoutError(SECRET_RESPONSE.decode()),
            Response(200, SECRET_RESPONSE), Response(200, b" " * (adapter.MAX_RESPONSE + 1)),
            Response(200, {"value": encoded_jwt(CLAIMS)}, content_type="text/html"),
        ):
            with self.subTest(response_type=type(response)):
                self.fixtures()
                self.responses[self.oidc_path] = response
                self.assert_rejected("OIDC request", [self.oidc_path])

    def test_unapproved_leases_are_revoked_before_any_secret_read(self):
        cases = [
            {"lease_duration": 301}, {"lease_duration": 0}, {"renewable": "unknown"}, {"token_type": "batch"},
            {"policies": [POLICY, "unexpected"]}, {"policies": ["other"]},
            {"token_policies": ["other"]}, {"identity_policies": ["unexpected"]},
        ]
        original = self.lease.copy()
        for mutation in cases:
            with self.subTest(mutation=mutation):
                self.lease = original | mutation
                self.fixtures()
                self.assert_rejected("login failed", [self.oidc_path, BAO_LOGIN, BAO_REVOKE])

    def test_wrong_scope_registry_binding_and_shape_are_rejected_after_revoking(self):
        original = self.pat.copy()
        for field, value, message in (
            ("scope", "read:package", "read failed"), ("scope", "write:package,admin", "read failed"),
            ("created_at", "unknown", "read failed"), ("extra", FORGEJO_PAT, "read failed"),
            ("registry", "unexpected.invalid/other", "approved binding"),
            ("registry_binding_sha256", "sha256:" + "1" * 64, "approved binding"),
        ):
            with self.subTest(field=field):
                self.pat = original | {field: value}
                self.fixtures()
                self.assert_rejected(message, [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE])

    def test_unusable_kv2_versions_are_rejected_after_revoking(self):
        original = self.metadata.copy()
        for mutation in ({"destroyed": True}, {"deletion_time": "some-time"}, {"version": 0}):
            with self.subTest(mutation=mutation):
                self.metadata = original | mutation
                self.fixtures()
                self.assert_rejected("read failed", [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE])

    def test_unknown_revocation_blocks_atomic_write_even_after_successful_read(self):
        self.fixtures()
        self.responses[BAO_REVOKE] = TimeoutError(SECRET_RESPONSE.decode())
        with patch.object(adapter, "write_handoff") as write:
            self.assert_rejected("revocation was not confirmed", [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE])
        write.assert_not_called()

    def test_linked_or_unapproved_handoff_paths_fail_closed(self):
        self.fixtures()
        self.assertEqual(self.run_adapter(SLICKFLOW_REGISTRY_AUTH_FILE="/tmp/other.json")[0], 1)
        self.handoff.symlink_to(self.directory / "missing")
        status, stderr = self.run_adapter()
        self.assertEqual(status, 1)
        self.assertIn("protected, empty", stderr)
        self.assertTrue(self.handoff.is_symlink())
        self.assertEqual(self.calls, [])

    def test_failed_atomic_install_exposes_no_partial_file(self):
        self.fixtures()
        with patch.object(adapter.os, "link", side_effect=OSError(SECRET_RESPONSE.decode())):
            self.assert_rejected("handoff failed", [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE])


    def test_cleanup_failure_after_link_removes_installed_handoff(self):
        self.fixtures()
        original = adapter.NamedTemporaryFile

        @contextmanager
        def fail_after_link(**options):
            with original(**options) as handle:
                yield handle
            raise OSError(SECRET_RESPONSE.decode())

        with patch.object(adapter, "NamedTemporaryFile", side_effect=fail_after_link):
            self.assert_rejected("handoff failed", [self.oidc_path, BAO_LOGIN, BAO_READ, BAO_REVOKE])

if __name__ == "__main__":
    unittest.main()
