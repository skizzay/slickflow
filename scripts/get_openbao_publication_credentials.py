"""Exchange the approved Actions identity for one OpenBao publication handoff."""

import base64
from contextlib import closing
from datetime import datetime
from http.client import HTTPException, HTTPSConnection
import json
import os
from pathlib import Path
import re
import ssl
import stat
import subprocess
import sys
from tempfile import NamedTemporaryFile
from urllib.parse import parse_qsl, urlencode, urlsplit

from control_plane_registry import BINDING_FIELD, DNS_LABEL, PIN_KEY, RegistryError, is_digest
from publish_control_plane import check_source, publication_run, unique_fields, validate_credentials


MAX_RESPONSE = 32_768
TIMEOUT = 10
MAX_BAO_LEASE = 300
CONFIG_KEY = "SLICKFLOW_OPENBAO_CONFIG"
HANDOFF_KEY = "SLICKFLOW_REGISTRY_AUTH_FILE"
HANDOFF_NAME = "slickflow-forgejo-publication.json"
REPOSITORY = "skizzay/slickflow"
REF = "refs/heads/main"
WORKFLOW_REF = f"{REPOSITORY}/.github/workflows/control-plane.yaml@{REF}"
ENVIRONMENT = "control-plane-publication"
OIDC_ISSUER = "https://token.actions.githubusercontent.com"
COMPONENT = r"[a-zA-Z0-9][a-zA-Z0-9_-]{0,127}"
CONFIG_ERROR = "Approved OpenBao publication connection metadata is required."
CONTEXT_ERROR = "OpenBao publication requires the exact reviewed Actions workflow and run context."
HANDOFF_ERROR = "A protected, empty Actions publication handoff location is required."
LOGIN_ERROR = "OpenBao publication login failed. Check the approved issuer, role and TLS path."
READ_ERROR = "OpenBao publication credential read failed. Check the approved path and policy."
REVOKE_ERROR = "OpenBao publication token revocation was not confirmed. Reconcile the lease before retrying."


def require(condition, message):
    if not condition:
        raise RegistryError(message)


def matches(value, pattern):
    return isinstance(value, str) and re.fullmatch(pattern, value) is not None


def json_record(value):
    record = json.loads(value, object_pairs_hook=unique_fields)
    if not isinstance(record, dict):
        raise ValueError("JSON object required")
    return record


def context():
    check_source()
    run, attempt = publication_run()
    env = os.environ
    revision = env["GITHUB_SHA"]
    require(
        env.get("GITHUB_ACTIONS") == "true"
        and env.get("GITHUB_SERVER_URL") == "https://github.com"
        and env.get("GITHUB_REPOSITORY_ID") == "1416953123"
        and env.get("GITHUB_REPOSITORY_OWNER_ID") == "972461"
        and env.get("GITHUB_REF_TYPE") == "branch"
        and env.get("GITHUB_REF_PROTECTED") == "true"
        and env.get("GITHUB_WORKFLOW_REF") == WORKFLOW_REF
        and env.get("GITHUB_WORKFLOW_SHA") == revision,
        CONTEXT_ERROR,
    )
    return {
        "iss": OIDC_ISSUER, "repository": REPOSITORY,
        "repository_id": "1416953123", "repository_owner_id": "972461",
        "environment": ENVIRONMENT, "ref": REF, "ref_type": "branch", "ref_protected": "true", "sha": revision,
        "workflow_ref": WORKFLOW_REF, "workflow_sha": revision,
        "run_id": run, "run_attempt": attempt, "event_name": env["GITHUB_EVENT_NAME"],
    }


def https_url(value, message):
    require(matches(value, r"[!-~]{1,4096}"), message)
    try:
        url = urlsplit(value)
        require(
            value.startswith("https://")
            and matches(url.netloc, rf"(?:{DNS_LABEL}\.)+{DNS_LABEL}")
            and re.search(r"[a-z]", url.netloc.rsplit(".", 1)[-1])
            and all(not part.startswith("xn--") for part in url.netloc.split("."))
            and "#" not in value,
            message,
        )
    except RegistryError:
        raise
    except ValueError:
        raise RegistryError(message) from None
    return url


def configuration():
    raw = os.environ.get(CONFIG_KEY, "")
    pin = os.environ.get(PIN_KEY)
    require(len(raw) <= 8192 and is_digest(pin), CONFIG_ERROR)
    try:
        config = json_record(raw)
    except (ValueError, RecursionError):
        raise RegistryError(CONFIG_ERROR) from None
    require(
        config.keys() == {"origin", "jwt_mount", "role", "kv_mount", "publisher_path", "audience", "policy"},
        CONFIG_ERROR,
    )
    origin = https_url(config["origin"], CONFIG_ERROR)
    require(config["origin"] == f"https://{origin.netloc}", CONFIG_ERROR)
    require(all(matches(config[key], COMPONENT) for key in ("jwt_mount", "role", "kv_mount", "policy")), CONFIG_ERROR)
    path = config["publisher_path"]
    require(isinstance(path, str) and len(path) <= 512 and all(matches(part, COMPONENT) for part in path.split("/")),
            CONFIG_ERROR)
    require(matches(config["audience"], r"[!-~]{1,256}"), CONFIG_ERROR)
    return origin.netloc, config, pin


def request(host, method, path, message, *, headers=None, body=None, expected_status=200):
    # HTTPSConnection sends only to this TLS-verified authority and never follows redirects.
    request_headers = {"Accept": "application/json", "User-Agent": "SlickFlow-Publication/1", **(headers or {})}
    if body is not None:
        request_headers["Content-Type"] = "application/json"
    try:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        tls.load_default_certs()
        transport = HTTPSConnection(host, context=tls, timeout=TIMEOUT)
        with closing(transport):
            transport.request(method, path, body=body, headers=request_headers)
            with transport.getresponse() as result:
                require(result.status == expected_status, message)
                if expected_status == 204:
                    return None
                require(result.headers.get_content_type() == "application/json", message)
                value = result.read(MAX_RESPONSE + 1)
                require(len(value) <= MAX_RESPONSE, message)
                return json_record(value)
    except RegistryError:
        raise
    except (OSError, HTTPException, ValueError, RecursionError):
        raise RegistryError(message) from None


def github_jwt(audience, expected_claims):
    message = "The Actions OIDC request or run-identity check failed."
    url = https_url(os.environ.get("ACTIONS_ID_TOKEN_REQUEST_URL"), message)
    request_token = os.environ.get("ACTIONS_ID_TOKEN_REQUEST_TOKEN")
    require(
        url.netloc.endswith(".actions.githubusercontent.com")
        and url.path.startswith("/") and not url.path.startswith("//")
        and matches(request_token, r"[!-~]{1,8192}"),
        message,
    )
    try:
        query = parse_qsl(url.query, keep_blank_values=True, max_num_fields=16)
    except ValueError:
        raise RegistryError(message) from None
    require(all(key.lower() != "audience" for key, _ in query), message)
    audience_query = urlencode({"audience": audience})
    path = url.path + "?" + (f"{url.query}&{audience_query}" if url.query else audience_query)
    response = request(url.netloc, "GET", path, message, headers={"Authorization": f"Bearer {request_token}"})
    jwt = response.get("value")
    require(matches(jwt, r"[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+"), message)
    encoded_claims = jwt.split(".")[1]
    try:
        claims = json_record(base64.urlsafe_b64decode(encoded_claims + "=" * (-len(encoded_claims) % 4)))
    except (ValueError, RecursionError):
        raise RegistryError(message) from None
    # This is a consistency check. OpenBao verifies the issuer, signature and bound claims.
    require(all(claims.get(key) == value for key, value in (expected_claims | {"aud": audience}).items()), message)
    return jwt


def publication_handoff(host, config, pin, expected_claims):
    jwt = github_jwt(config["audience"], expected_claims)
    login = request(
        host, "POST", f"/v1/auth/{config['jwt_mount']}/login", LOGIN_ERROR,
        body=json.dumps({"jwt": jwt, "role": config["role"]}),
    )
    auth = login.get("auth")
    require(isinstance(auth, dict) and matches(auth.get("client_token"), r"[!-~]{1,2048}"), LOGIN_ERROR)
    headers = {"X-Vault-Token": auth["client_token"]}
    try:
        lease = auth.get("lease_duration")
        # The enrolled policy denies renewal regardless of the service-token flag.
        require(
            type(lease) is int and 0 < lease <= MAX_BAO_LEASE
            and type(auth.get("renewable")) is bool and auth.get("token_type") == "service"
            and auth.get("policies") == [config["policy"]] and auth.get("token_policies") == [config["policy"]]
            and auth.get("identity_policies", []) == [],
            LOGIN_ERROR,
        )
        response = request(
            host, "GET", f"/v1/{config['kv_mount']}/data/{config['publisher_path']}", READ_ERROR, headers=headers,
        )
        return read_handoff(response, pin)
    finally:
        request(host, "POST", "/v1/auth/token/revoke-self", REVOKE_ERROR, headers=headers, expected_status=204)


def read_handoff(response, pin):
    try:
        version = response["data"]
        metadata = version["metadata"]
        require(
            isinstance(metadata, dict) and metadata.get("destroyed") is False
            and metadata.get("deletion_time") == "" and type(metadata.get("version")) is int
            and metadata["version"] > 0,
            READ_ERROR,
        )
        record = version["data"]
        require(isinstance(record, dict), READ_ERROR)
        fields = {"registry", BINDING_FIELD, "username", "token"}
        require(record.keys() == fields | {"scope", "created_at"} and record["scope"] == "write:package",
                READ_ERROR)
        created_at = record["created_at"]
        require(matches(created_at, r"\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d{1,6})?(?:Z|\+00:00)"), READ_ERROR)
        datetime.fromisoformat(created_at.replace("Z", "+00:00"))
        handoff = {field: record[field] for field in fields}
    except RegistryError:
        raise
    except (KeyError, TypeError, ValueError):
        raise RegistryError(READ_ERROR) from None
    validate_credentials(handoff, pin)
    return handoff


def handoff_location():
    directory = Path(os.environ.get("RUNNER_TEMP", ""))
    path = directory / HANDOFF_NAME
    require(
        directory.is_absolute() and directory.resolve(strict=True) == directory
        and os.environ.get(HANDOFF_KEY) == str(path),
        HANDOFF_ERROR,
    )
    info = directory.stat()
    require(
        stat.S_ISDIR(info.st_mode) and info.st_uid == os.geteuid() and not (info.st_mode & 0o022)
        and not os.path.lexists(path),
        HANDOFF_ERROR,
    )
    return path


def write_handoff(path, handoff):
    # Link a complete 0600 file into place without overwriting any existing path.
    installed = None
    try:
        with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent) as temporary:
            os.fchmod(temporary.fileno(), 0o600)
            json.dump(handoff, temporary)
            temporary.flush()
            info = os.fstat(temporary.fileno())
            os.link(temporary.name, path, follow_symlinks=False)
            installed = info
    except BaseException:
        if installed is not None:
            try:
                current = path.lstat()
            except FileNotFoundError:
                pass
            else:
                if (current.st_dev, current.st_ino) == (installed.st_dev, installed.st_ino):
                    path.unlink()
        raise


def main():
    try:
        os.chdir(Path(__file__).resolve().parents[1])
        require(len(sys.argv) == 1, CONTEXT_ERROR)
        expected_claims = context()
        host, config, pin = configuration()
        path = handoff_location()
        handoff = publication_handoff(host, config, pin, expected_claims)
        write_handoff(path, handoff)
    except RegistryError as error:
        print(error, file=sys.stderr)
        return 1
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError):
        print("OpenBao publication handoff failed. Check the protected inputs and runner.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
