alter table strutwork_run add column on_behalf_of varchar(100);

create table strutwork_idempotency (
    key_hash     varchar(64) primary key,
    execution_id varchar(64) not null unique,
    fingerprint  varchar(500) not null,
    response     text,
    expires_at   timestamp(6) with time zone
);
create index strutwork_idempotency_expires_at on strutwork_idempotency (expires_at);
