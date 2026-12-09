create table run_agent_session (
    run_id bigint primary key references run (id),
    agent text not null,
    cwd text not null,
    session_id varchar(36),
    unique (agent, session_id)
);

create table collected_agent_session (
    agent text not null,
    session_id varchar(36) not null,
    run_id bigint not null references run (id),
    primary key (agent, session_id)
);
