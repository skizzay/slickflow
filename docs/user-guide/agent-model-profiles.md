# Agent model profiles and inference boundary

Tracks [#183](https://github.com/skizzay/slickflow/issues/183), after merged
[#180](https://github.com/skizzay/slickflow/issues/180) and
[#182](https://github.com/skizzay/slickflow/issues/182), under Epic #178.
The agent loads trusted immutable llama.cpp profiles and provides a bounded
internal inference port. It remains usable independently of SlickFlow; a workflow
adapter supplies an authorized profile identity rather than an inference URL.
The [authenticated metadata/submission API](agent-api.md) is separately gated
under #184. The [turn dispatcher](agent-dispatch.md) uses these profiles for
text turns. Live model selection and qualification remain pending.
See the [architecture](../architecture/durable-agent.md#model-registry-and-inference)
and [operating gates](../requirements/agent-operating-contract.md).

## Default and activation boundary

The shared [application YAML](../../agent-service/src/main/resources/application.yaml)
keeps models disabled. Startup exposes health and the existing storage foundation
without reading a model registry, resolving inference secrets or contacting a model.
An absent/unavailable model cannot trigger fallback to another profile or runtime.

The explicit service settings are `slickflow.agent.models.enabled`,
`slickflow.agent.models.registry-path` and
`slickflow.agent.models.allow-http-loopback`. The registry path also accepts
`SLICKFLOW_AGENT_MODEL_REGISTRY`. Enabling the registry requires a trusted local
file and a validated DML-only database identity. Startup imports its revisions
only after schema/privilege validation, without making inference or qualification
calls. Registry edits take effect on restart with a newly validated snapshot and new
immutable revisions; this foundation has no hot or remote reload endpoint.
Configuration does not authorize hosting, inference budgets or production use;
the owner's operating decisions remain necessary.

## Trusted registry and immutable identities

The [exact shared test fixture](../../agent-service/src/test/resources/model/trusted-registry-fixture.yaml)
is parsed by registry tests and the operator utility tests. It illustrates the
schema with synthetic identities and no deployment approvals. It is not a usable
model selection, deployment recipe or qualification record. No executable YAML
example is copied separately from that tested source.

The registry has exactly three sections:

| Section | Responsibility |
|---|---|
| `endpoints` | Administrator alias-to-origin URI map. HTTPS by default; explicit loopback development permits HTTP only for literal localhost IP addresses. Credentials, query strings, fragments and non-root paths are rejected. |
| `profiles` | Unique UUID/key/revision records containing an endpoint alias, artifact/build/template pins, generation settings, capability flags, finite limits and a symbolic secret reference. URLs, model file paths, launch arguments and secret values are not profile fields. |
| `deployments` | Profile-specific trusted attestations binding profile fingerprint, endpoint fingerprint, exact deployment identity, capabilities, approval and an evidence reference. Missing or unapproved records block inference. |

Parsing rejects unknown/missing fields, duplicate YAML keys, collection aliases,
unsafe tags, malformed types, duplicate profile identities/revisions, malformed
version fields and oversized/deep input. The concrete llama.cpp adapter rejects
unsupported protocol-binding versions before activation/import or inference; the
framework-free agent core does not select a backend from that string. Import is an atomic batch: an identical
reimport is idempotent; changing an existing UUID or key/revision conflicts and
rolls back the batch. Historical rows remain readable and cannot be updated by
the runtime role. A legacy foundation-only metadata row is not silently promoted
to a qualified profile or rewritten.

The profile fingerprint uses a versioned, length-framed encoding of its complete
identity, settings, limits, capabilities and secret reference. It does not hash
or persist secret material. A changed pin or setting requires a new revision;
old runs retain their existing profile UUID. Retain definitions and matching
approvals needed by unfinished runs; removing them makes those selections
unavailable rather than substituting a newer model. The endpoint fingerprint binds the
exact configured origin URI, including its explicit port/trailing-slash spelling.
Changing routing therefore requires a matching reviewed attestation. Approved
manifests must match the full profile, not merely the served model name.

## Qualification and evidence

The build produces a separate `qualify` JAR whose entry point is `ModelQualifier`.
It starts no HTTP service, accesses no agent database and changes no registry or
approval state. JUnit tests cover the argument contract and fixture behavior. Packaging verification
checks the distinct entry point, including inspection with networking disabled.

Inspection mode uses the `--inspect` flag, followed by the `--registry` file option
and `--profile` UUID option. It validates the trusted registry and prints the
selected profile/endpoint fingerprints with approval false, without network calls.
There is no default profile selection. An operator can use these identifiers to
prepare an unapproved deployment manifest after independently verifying the
selected GGUF, adapters, runtime build and template.

Probe mode requires the explicit `--acknowledge-live-inference` flag in place of
inspection, with the same registry and profile options. It requires an exact
matching manifest but permits that record to remain unapproved. It calls only
the selected deployment with synthetic conversation, tool and JSON-object probes
for the capabilities declared by that profile. Loopback HTTP also requires the
operator utility's `SLICKFLOW_AGENT_MODELS_ALLOW_HTTP_LOOPBACK` opt-in. Real probes
consume model capacity and must wait for the owner's selected deployment and
operating authorization. They are never run by ordinary CI or startup.

A successful probe prints a capability report bound to profile and endpoint
fingerprints. It never sets approval, edits the registry or qualifies another
profile. An operator must review representative task/tool behavior and independently
attest the actual artifact/runtime/template deployment before recording an approved
manifest with an evidence reference. Probe success and a matching response model
identifier are compatibility evidence, not proof of remote GGUF bytes or deployment
integrity. The trusted deployment boundary and its approval remain operator-owned.

All automated positive probes use isolated HTTP fixtures with synthetic manifest
stubs. They verify our protocol and validation behavior, and do not establish live
llama.cpp/model qualification. Live qualification is **not executed** because the
owner-selected model/hardware/build/template and hosting inputs remain unresolved.

## Bounded provider contract

The agent uses the framework-free `InferenceGateway` port; this story wires only
its llama.cpp HTTP implementation. Profile identity fields describe the initial
llama.cpp binding. Future backends require explicitly qualified, versioned bindings
and must not reinterpret those artifact/model identities as portable identifiers.

The HTTP adapter uses the selected administrator origin and fixed chat-completion
path. The upstream [llama.cpp server documentation](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md)
describes its chat, tool-call and JSON response interfaces; compatibility remains
specific to the owner-pinned build/model/template. This adapter supports text-only
non-streaming messages, at most one returned tool call, flat closed primitive tool
arguments and JSON-object responses. Nested/general JSON Schema, multimodal data,
tool-result conversation history, token streaming and model loading/router behavior
are outside this story.

It sends the pinned served-model identity, output cap and generation parameters,
with no caller-controlled URL, model-path or arbitrary provider parameters. It
validates the matching approved manifest and endpoint fingerprint before credential
lookup or network activity. Secret references are empty or inference-specific
environment-variable names under `SLICKFLOW_AGENT_INFERENCE_`; unrelated process
credentials cannot be selected. Tokens become bearer headers only and are absent
from prompts, stored profiles, returned failures and qualification reports.

Request/response bytes, message/tool counts, nesting, output tokens and total HTTP
deadline are bounded. The deadline covers response-body stalls; exceeding the body
cap cancels consumption. Redirects and automatic retries are disabled. Concurrent
HTTP requests share a bounded semaphore per canonical origin, so aliases cannot
partition the same local capacity limit. Conflicting limits for one origin fail
explicitly. These are local HTTP request limits, not proof that a timed-out remote
executor stopped. #185 retains service-wide admission for uncertain execution.
#186 owns verified recovery.

Responses require the pinned model identity, one complete assistant choice, valid
usage within the profile's output/context caps, and a valid finish reason. Tool
names/arguments must match the requested allowlist and closed schema; truncated,
duplicate, malformed or wrongly typed results fail. Private reasoning fields are
never copied into the domain response or persisted by this adapter. No tool is
executed here. Returned usage is checked after inference. The dispatcher
bounds its history and persists the exact request messages. Preflight prompt
tokenization and later context reconstruction remain separate work.

Failures expose stable model error codes without provider bodies, prompts,
credentials or raw transport/SQL exceptions. An unavailable or incompatible profile
fails explicitly; it cannot silently change the pinned selection.

## Verification

The existing [isolated foundation verification](agent-persistence.md#isolated-verification)
includes these JUnit 5 tests. Domain/application and configuration tests use
Arrange/Act/Assert sections and MockitoExtension annotations where collaborators
are mocked. Real disposable PostgreSQL tests exercise atomic imports, immutable
history, conflicts, corruption detection and concurrent reimports. Separate
loopback HTTP tests cover manifests, request/response limits, timeout, capacity,
redirect refusal, malformed tool output, reasoning-field exclusion and probe
reports. Architecture tests keep core/ports framework-free and forbid dependencies
on the control plane or Flowable. Test fixtures never use real credentials or models.
