package org.triplea.db.dao.user.ban;

import java.time.Instant;
import org.jdbi.v3.core.mapper.reflect.ColumnName;

public record RemovedBanRecord(
    @ColumnName("username") String username,
    @ColumnName("ip") String ip,
    @ColumnName("ban_expiry") Instant banExpiry,
    @ColumnName("date_created") Instant dateCreated) {

  /** Whether it was an infraction that only brought a mute. */
  public boolean isMute() {
    return banExpiry.equals(dateCreated);
  }
}
