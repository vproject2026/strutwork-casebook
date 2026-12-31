create table strutwork_run (
    execution_id varchar(64) primary key,
    service_id   varchar(200) not null,
    trace_id     varchar(64) not null,
    principal    varchar(200) not null,
    roles        varchar(2000) not null,
    status       varchar(10) not null,
    touched_at   timestamp(6) with time zone not null
);

create index strutwork_run_touched_at on strutwork_run (touched_at);
