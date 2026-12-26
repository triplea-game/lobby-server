package org.triplea.db.dao.user.ban;

import java.time.Instant;
import org.jdbi.v3.core.mapper.reflect.ColumnName;
import org.triplea.modules.moderation.ban.user.InfractionLevel;

/** An infraction that the forum has no topic about. */
public record InfractionToPostRecord(
    @ColumnName("public_id") String banId,
    @ColumnName("username") String username,
    @ColumnName("system_id") String systemId,
    @ColumnName("level") InfractionLevel level,
    @ColumnName("reason") String reason,
    @ColumnName("moderator_name") String moderatorName,
    @ColumnName("ban_expiry") Instant banExpiry,
    @ColumnName("date_created") Instant dateCreated) {}
