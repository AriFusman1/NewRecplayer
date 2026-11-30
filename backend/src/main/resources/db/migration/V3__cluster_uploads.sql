-- Uploads not saved yet, and the pod that holds each file: saving one on another pod fetches it from there.
create table uploads (
    id      text        primary key,
    pod     text        not null,
    meta    text        not null,
    created timestamptz not null default now()
);
