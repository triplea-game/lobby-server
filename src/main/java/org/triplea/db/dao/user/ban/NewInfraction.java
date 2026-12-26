package org.triplea.db.dao.user.ban;

import javax.annotation.Nullable;
import lombok.Builder;
import lombok.Value;
import org.triplea.http.client.lobby.moderator.InfractionLevel;

@Value
@Builder
public class NewInfraction {
  String banId;
  String username;
  String systemId;
  String ip;
  InfractionLevel level;
  String reason;
  int moderatorId;

  /** Zero if the penalty is a mute. */
  long banMinutes;

  /** Length of the ban if a second moderator confirms it, null if it doesn't need that. */
  @Nullable Long unconfirmedBanMinutes;
}
