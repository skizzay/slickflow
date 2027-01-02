# Agent artifacts and workspace recovery

[#188](https://github.com/skizzay/slickflow/issues/188) provides internal artifact
promotion, readback, orphan cleanup, and explicitly requested workspace recovery.
These use cases are intended for trusted agent integrations. There is no public
upload, download, or maintenance route.

## Storage and authority

Set `slickflow.agent.artifacts.directory` to an existing, service-private
directory on a local filesystem that supports atomic rename and directory
synchronization. The default is unset. Protect the directory from writes by job
containers and other users. All agent instances sharing the same schema must
use the same storage root. Recreate earlier disposable agent schemas before
using the updated pre-release V1.

The trusted caller supplies a project obtained from its authorization boundary.
The artifact use case checks that project against the key, and the workspace
foreign keys also require the run, session, and snapshot to share that project.
Storage paths use opaque UUIDs. The adapter rejects symbolic links at storage
and workspace boundaries and does not accept paths from an HTTP caller.

Artifacts are limited to 1 MiB. Promotion checks the expected SHA-256 digest and
size, writes and synchronizes a staging file, publishes it by atomic rename, then
commits its metadata. An exact retry verifies the existing bytes. Readback checks
metadata and recomputes the digest. Different bytes under a committed key fail.

If the database transaction rolls back after rename, the file is unpublished.
Trusted maintenance can reap a key or sweep a bounded page of candidate keys for
a project. Each cleanup operation locks the key and rechecks the catalog before
deleting a staging file or an unreferenced blob. Sweep cursors are exclusive.
Callers advance over examined keys even if none were removed. Committed metadata
and its blobs are kept, including snapshots referenced by workspaces. There is no
automatic retention timer or committed-artifact deletion policy.

## Workspace recovery

A queued or paused run can pin one immutable workspace identity and snapshot.
The pin records the repository, commit, branch, generation and project-scoped
snapshot key. A snapshot is a versioned manifest of required relative file paths
with exact base64-encoded bytes. It supports up to 128 files within the artifact
size limit. Path traversal, cross-project references, administrative paths and
file-directory collisions are rejected.

Explicit restoration verifies the snapshot digest and checks its workspace
identity before materializing the required files in a service-private directory
named by project and run. It publishes the recovered directory atomically and
checks its snapshot marker and file bytes. A restore into an existing recovered
directory validates it and preserves edits if it differs. The snapshot contains
the required files only. Provisioning a full checkout into a job container is
the responsibility of the later execution integration.

Before resuming a pinned run, the agent checks the stored snapshot, marker and
required files. A missing or changed workspace produces `WORKSPACE_UNVERIFIED`.
The dispatcher checks again before provider work and pauses a run with an
unverified workspace before inference. A storage outage returns
`STORAGE_UNAVAILABLE` and defers dispatch without recording a workspace
mismatch. The regular lease recovery path handles the outstanding claim.
Text-only runs without a workspace pin
continue through the existing path. Recovery uses verified file bytes rather
than conversation history.

## Verification

The [isolated agent verification](agent-persistence.md#isolated-verification)
covers the disposable database migration, artifact publication and rollback
windows, cross-project references, concurrent cleanup, checked file restoration,
and the resume error contract. The `agent-coverage` Maven profile checks the
module's line coverage. Fixtures use private temporary directories with synthetic
data, without a live repository or artifact deployment.
