-- Several pods sharing the catalog. A pod is alive while its heartbeat is recent; the rows of a pod that stopped
-- (crash, OOM, node loss) are ignored and then deleted by the others.

-- The running pods and where the others reach them (POD_IP:port).
create table pods (
    id         text        primary key,
    address    text        not null,
    started_at timestamptz not null default now(),
    heartbeat  timestamptz not null default now()
);

-- One row per running replay in the cluster: the global limit (replay.max-active-replays) counts them.
create table replay_slots (
    token text primary key,
    pod   text not null
);

-- Targets in use ("ip:port", or "listen:port" for TCP clients): two replays never use the same one.
create table replay_targets (
    target_key text primary key,
    session_id text not null,
    pod        text not null,
    started_by text
);

-- What each pod is playing, for Now Playing on every pod.
create table live_sessions (
    session_id text        primary key,
    pod        text        not null,
    view       text        not null,
    updated    timestamptz not null default now()
);

-- A random secret the pods use between themselves (internal calls), made by the first pod.
create table cluster_secret (
    id     int  primary key,
    secret text not null
);
