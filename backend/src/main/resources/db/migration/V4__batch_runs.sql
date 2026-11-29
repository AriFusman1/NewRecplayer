-- Batch runs ("Play in batches"): each pod publishes its own, so every pod can list them and answer scripts.
create table batch_runs (
    id      text        primary key,
    pod     text        not null,
    view    text        not null,
    updated timestamptz not null default now()
);
