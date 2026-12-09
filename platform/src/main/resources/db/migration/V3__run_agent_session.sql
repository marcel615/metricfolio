create table run_agent_session (
    run_id bigint primary key references run (id),
    cwd text not null,
    session_id varchar(36) unique
);
