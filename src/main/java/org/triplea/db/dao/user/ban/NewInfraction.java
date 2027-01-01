package org.triplea.db.dao.user.ban;

import lombok.Builder;
import lombok.Value;
import org.triplea.modules.moderation.ban.user.InfractionLevel;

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
}
