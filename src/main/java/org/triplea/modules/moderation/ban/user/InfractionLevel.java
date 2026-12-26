package org.triplea.modules.moderation.ban.user;

import lombok.AllArgsConstructor;
import lombok.Getter;

/** How bad a player's behavior was. Each comes with examples, for moderators to choose by. */
@AllArgsConstructor
@Getter
public enum InfractionLevel {
  NUISANCE("spam, attention-seeking"),
  HOSTILE("hounding someone, \"Hitler wasn't wrong about everything\""),
  OUT("praising Nazis, slurs, threats");

  private final String examples;
}
