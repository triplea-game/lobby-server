alter table banned_user add column forum_topic_id int;
comment on column banned_user.forum_topic_id is
    $$ The topic of the player on the forum, where the infraction was posted. Null if it wasn't posted, zero if the post
       waits for approval on the forum. $$;
