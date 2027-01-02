create table agent_session (
    id uuid primary key,
    project_id uuid not null,
    owner_issuer text not null check (length(owner_issuer) between 1 and 2048),
    owner_subject text not null check (length(owner_subject) between 1 and 2048),
    title text not null check (length(title) between 1 and 512),
    status text not null default 'OPEN' check (status in ('OPEN', 'ARCHIVED')),
    version bigint not null default 0 check (version >= 0),
    next_event_sequence bigint not null default 1 check (next_event_sequence > 0),
    created_at timestamptz not null default current_timestamp,
    updated_at timestamptz not null default current_timestamp,
    unique (project_id, id)
);

create table artifact (
    project_id uuid not null,
    id uuid not null,
    sha256 text not null check (sha256 ~ '^[a-f0-9]{64}$'),
    size_bytes bigint not null check (size_bytes >= 0),
    created_at timestamptz not null default current_timestamp,
    primary key (project_id, id)
);

create table model_profile_revision (
    id uuid primary key,
    profile_key text not null check (length(profile_key) between 1 and 128),
    revision bigint not null check (revision > 0),
    configuration jsonb not null check (jsonb_typeof(configuration) = 'object' and octet_length(configuration::text) <= 262144),
    digest text not null check (digest ~ '^[a-f0-9]{64}$'),
    created_at timestamptz not null default current_timestamp,
    unique (profile_key, revision)
);

create table agent_run (
    id uuid primary key,
    session_id uuid not null references agent_session(id),
    profile_revision_id uuid not null references model_profile_revision(id),
    active_profile_revision_id uuid references model_profile_revision(id),
    dispatch_attempts integer not null default 0 check (dispatch_attempts between 0 and 2),
    execution_deadline timestamptz,
    check ((dispatch_attempts = 0) = (execution_deadline is null)),
    input_event_sequence bigint not null check (input_event_sequence > 0),
    checkpoint_sequence bigint not null check (checkpoint_sequence > 0),
    status text not null check (status in ('QUEUED', 'RUNNING', 'PAUSING', 'PAUSED',
        'WAITING_APPROVAL', 'RECONCILING', 'CANCELLING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    next_action text not null check (length(next_action) between 1 and 128),
    version bigint not null default 0 check (version >= 0),
    created_at timestamptz not null default current_timestamp,
    updated_at timestamptz not null default current_timestamp,
    unique (session_id, id),
    check (checkpoint_sequence >= input_event_sequence)
);

create unique index one_nonterminal_run_per_session on agent_run(session_id)
    where status not in ('SUCCEEDED', 'FAILED', 'CANCELLED');
create index agent_run_status_order on agent_run(status, created_at, id);

create table run_workspace (
    run_id uuid primary key,
    session_id uuid not null,
    project_id uuid not null,
    snapshot_id uuid not null,
    repository text not null check (length(repository) between 1 and 512),
    commit_id text not null check (commit_id ~ '^[a-f0-9]{40}([a-f0-9]{24})?$'),
    branch text not null check (length(branch) between 1 and 512),
    generation bigint not null check (generation > 0),
    foreign key (session_id, run_id) references agent_run(session_id, id),
    foreign key (project_id, session_id) references agent_session(project_id, id),
    foreign key (project_id, snapshot_id) references artifact(project_id, id)
);

create table dispatch_admission (
    singleton boolean primary key default true check (singleton),
    run_id uuid references agent_run(id),
    lease_owner uuid,
    lease_expires_at timestamptz,
    fence bigint not null default 0 check (fence >= 0),
    check (
        (run_id is null and lease_owner is null and lease_expires_at is null)
        or (run_id is not null and lease_owner is not null and lease_expires_at is not null and fence > 0)
    )
);

insert into dispatch_admission default values;

create table session_event (
    session_id uuid not null references agent_session(id),
    sequence bigint not null check (sequence > 0),
    run_id uuid,
    type text not null check (length(type) between 1 and 128),
    payload_schema_version integer not null check (payload_schema_version > 0),
    payload jsonb not null check (jsonb_typeof(payload) = 'object' and octet_length(payload::text) <= 262144),
    created_at timestamptz not null default current_timestamp,
    primary key (session_id, sequence),
    unique (session_id, sequence, run_id),
    foreign key (session_id, run_id) references agent_run(session_id, id)
        deferrable initially deferred
);

alter table agent_run add constraint agent_run_input_event
    foreign key (session_id, input_event_sequence, id) references session_event(session_id, sequence, run_id)
        deferrable initially deferred;
alter table agent_run add constraint agent_run_checkpoint_event
    foreign key (session_id, checkpoint_sequence, id) references session_event(session_id, sequence, run_id)
        deferrable initially deferred;

create table run_step (
    id uuid primary key,
    run_id uuid not null references agent_run(id),
    ordinal bigint not null check (ordinal > 0),
    attempt integer not null check (attempt > 0),
    kind text not null check (kind in ('INFERENCE', 'TOOL')),
    status text not null check (status in ('PLANNED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'RECONCILING', 'CANCELLED')),
    input_manifest text not null,
    result_reference text,
    created_at timestamptz not null default current_timestamp,
    updated_at timestamptz not null default current_timestamp,
    unique (run_id, ordinal, attempt)
);

create table context_snapshot (
    id uuid primary key,
    project_id uuid not null,
    session_id uuid not null,
    first_event_sequence bigint not null check (first_event_sequence > 0),
    covered_event_sequence bigint not null check (covered_event_sequence >= first_event_sequence),
    source_manifest jsonb not null check (jsonb_typeof(source_manifest) = 'object' and
        octet_length(source_manifest::text) <= 262144),
    artifact_id uuid not null,
    summarizer_profile_revision_id uuid not null references model_profile_revision(id),
    created_at timestamptz not null default current_timestamp,
    foreign key (project_id, session_id) references agent_session(project_id, id),
    foreign key (project_id, artifact_id) references artifact(project_id, id),
    foreign key (session_id, first_event_sequence) references session_event(session_id, sequence),
    foreign key (session_id, covered_event_sequence) references session_event(session_id, sequence)
);

create table command_receipt (
    caller_issuer text not null check (length(caller_issuer) between 1 and 2048),
    caller_subject text not null check (length(caller_subject) between 1 and 2048),
    project_id uuid not null,
    operation text not null check (length(operation) between 1 and 128),
    idempotency_key uuid not null,
    request_digest text not null check (request_digest ~ '^[a-f0-9]{64}$'),
    session_id uuid not null,
    run_id uuid,
    response_version bigint check (response_version >= 0),
    response_run_status text,
    response_status integer not null check (response_status between 200 and 599),
    check ((response_version is null) = (response_run_status is null)),
    created_at timestamptz not null default current_timestamp,
    primary key (caller_issuer, caller_subject, project_id, operation, idempotency_key),
    foreign key (project_id, session_id) references agent_session(project_id, id)
        deferrable initially deferred,
    foreign key (session_id, run_id) references agent_run(session_id, id)
        deferrable initially deferred
);

create table outbox (
    id uuid primary key,
    session_id uuid not null,
    run_id uuid,
    event_sequence bigint not null,
    event_type text not null check (length(event_type) between 1 and 128),
    payload jsonb not null check (jsonb_typeof(payload) = 'object' and octet_length(payload::text) <= 262144),
    status text not null default 'PENDING' check (status in ('PENDING', 'DELIVERED')),
    created_at timestamptz not null default current_timestamp,
    delivered_at timestamptz,
    unique (session_id, event_sequence, event_type),
    foreign key (session_id, event_sequence) references session_event(session_id, sequence)
        deferrable initially deferred,
    foreign key (session_id, run_id) references agent_run(session_id, id)
        deferrable initially deferred,
    foreign key (session_id, event_sequence, run_id) references session_event(session_id, sequence, run_id)
        deferrable initially deferred,
    check ((status = 'PENDING' and delivered_at is null) or
           (status = 'DELIVERED' and delivered_at is not null))
);
create index outbox_pending_order on outbox(created_at, id) where status = 'PENDING';

create function protect_agent_identity() returns trigger language plpgsql as $$
declare
    key text;
begin
    foreach key in array TG_ARGV loop
        if to_jsonb(new)->key is distinct from to_jsonb(old)->key then
            raise exception 'Agent identity is immutable' using errcode = '23514';
        end if;
    end loop;
    return new;
end;
$$;

create trigger agent_session_identity before update on agent_session for each row
    execute function protect_agent_identity('id', 'project_id', 'owner_issuer', 'owner_subject', 'created_at');
create trigger agent_run_identity before update on agent_run for each row
    execute function protect_agent_identity('id', 'session_id', 'profile_revision_id', 'input_event_sequence', 'created_at');
create trigger run_step_identity before update on run_step for each row
    execute function protect_agent_identity('id', 'run_id', 'ordinal', 'attempt', 'kind', 'input_manifest', 'created_at');
create trigger outbox_identity before update on outbox for each row
    execute function protect_agent_identity('id', 'session_id', 'run_id', 'event_sequence', 'event_type', 'payload', 'created_at');

create function validate_agent_run_input() returns trigger language plpgsql as $$
declare
    valid_input boolean;
begin
    execute pg_catalog.format('select exists (select 1 from %I.session_event
        where session_id = $1 and sequence = $2 and run_id = $3 and type = ''USER_INPUT'')', TG_TABLE_SCHEMA)
        into valid_input using new.session_id, new.input_event_sequence, new.id;
    if not valid_input then
        raise exception 'Agent run requires its own user input' using errcode = '23514';
    end if;
    return new;
end;
$$;

create constraint trigger agent_run_input_kind after insert on agent_run
    deferrable initially deferred for each row execute function validate_agent_run_input();
