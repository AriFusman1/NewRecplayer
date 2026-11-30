-- The catalog: one row per document (record, category, ICD, ...), as the JSON the application writes.
-- seq grows on every write and delete, so each pod can ask "what changed since seq N".
-- A deleted document keeps its row with doc = null until its kind and id are written again.
create sequence catalog_seq;

create table catalog_documents (
    kind text   not null,
    id   text   not null,
    doc  text,
    seq  bigint not null,
    primary key (kind, id)
);

create index catalog_documents_seq on catalog_documents (seq);
