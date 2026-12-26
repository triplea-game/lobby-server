alter table banned_user
    add column level              varchar(16) check (level in ('NUISANCE', 'HOSTILE', 'OUT')),
    add column reason             varchar(200),
    add column moderator_id       int references lobby_user (id),
    add column unconfirmed_expiry timestamptz;

comment on column banned_user.level is
    $$ How bad the infraction was, the penalty follows from it. Null if a moderator chose the duration by hand.
       An infraction that only brought a mute has a ban_expiry equal to date_created: it bans nobody, but it
       counts as an earlier infraction. $$;
comment on column banned_user.reason is 'Why the moderator recorded the infraction, shown to the player.';
comment on column banned_user.moderator_id is 'FK to lobby_user table, the moderator that recorded the infraction.';
comment on column banned_user.unconfirmed_expiry is
    $$ Set while a ban of more than two days waits for a second moderator, who moves this value to ban_expiry. $$;

-- The first message was stored with a backslash and an 'n' instead of a line break. The length check
-- keeps the update from failing if somebody has made the message longer since.
update lobby_message
set message = replace(message, '\n', E'\n') || E'\n' ||
              'Play any side you like. No racism, and no defending or debating the merits of ' ||
              'Nazism or its leaders, even as a joke or a question.'
where char_length(message) < 120;
