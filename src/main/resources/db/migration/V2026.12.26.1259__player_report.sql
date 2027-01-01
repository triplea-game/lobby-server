create table player_report
(
    id                 serial primary key,
    date_created       timestamptz   not null default now(),
    reporter_name      varchar(40)   not null,
    reporter_ip        inet          not null,
    reported_name      varchar(40)   not null,
    reported_system_id varchar(36),
    reported_ip        inet,
    reason             varchar(200)  not null,
    chat               varchar(6000) not null,
    closed_by          int references lobby_user (id),
    date_closed        timestamptz
);
comment on table player_report is 'Reports of players about the behavior of others, for moderators to judge.';
comment on column player_report.reporter_name is 'As the reporter gave it, nothing checks it.';
comment on column player_report.reported_system_id is
    $$ From the last login under the reported name. Null if there was none lately. $$;
comment on column player_report.chat is
    $$ The last lines of chat on the screen of the reporter. The lobby doesn't see the chat of games, so nothing
       checks these lines. $$;
comment on column player_report.closed_by is 'FK to lobby_user table, the moderator that dealt with the report.';
create index player_report_reporter_ip on player_report (reporter_ip, date_created);
