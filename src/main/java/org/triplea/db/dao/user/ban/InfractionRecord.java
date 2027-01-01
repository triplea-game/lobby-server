package org.triplea.db.dao.user.ban;

import java.time.Instant;
import org.jdbi.v3.core.mapper.reflect.ColumnName;
import org.triplea.http.client.lobby.moderator.PlayerSummary.Infraction;
import org.triplea.modules.moderation.ban.user.InfractionLevel;

/** An infraction of a player, see {@code InfractionPenalty} for what it means for the next one. */
public record InfractionRecord(
    @ColumnName("level") InfractionLevel level,
    @ColumnName("reason") String reason,
    @ColumnName("date_created") Instant dateCreated) {

  public Infraction toInfraction() {
    return Infraction.builder()
        .level(level.name())
        .reason(reason)
        .epochMilliDate(dateCreated.toEpochMilli())
        .build();
  }
}
