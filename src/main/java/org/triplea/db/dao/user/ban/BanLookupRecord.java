package org.triplea.db.dao.user.ban;

import java.time.Instant;
import javax.annotation.Nullable;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import org.jdbi.v3.core.mapper.reflect.ColumnName;
import org.triplea.http.client.lobby.moderator.InfractionLevel;

/**
 * Lookup record to determine if a player is banned. If so, gives enough information to inform the
 * player of the ban duration and the 'public id' of the ban.
 */
@Getter
@EqualsAndHashCode
public class BanLookupRecord {

  private final String publicBanId;
  private final Instant banExpiry;

  /** Level and reason are null if a moderator chose the duration of the ban by hand. */
  @Nullable private final InfractionLevel level;

  @Nullable private final String reason;

  @Builder
  public BanLookupRecord(
      @ColumnName("public_id") final String publicBanId,
      @ColumnName("ban_expiry") final Instant banExpiry,
      @ColumnName("level") @Nullable final InfractionLevel level,
      @ColumnName("reason") @Nullable final String reason) {
    this.publicBanId = publicBanId;
    this.banExpiry = banExpiry;
    this.level = level;
    this.reason = reason;
  }
}
