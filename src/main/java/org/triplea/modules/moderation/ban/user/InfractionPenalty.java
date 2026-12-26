package org.triplea.modules.moderation.ban.user;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.triplea.db.dao.user.ban.InfractionRecord;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.http.client.lobby.moderator.PlayerSummary.Penalty;

/**
 * The penalties for infractions, mildest first. Each level of infraction starts on its own step,
 * and each earlier infraction moves the player one step up.
 */
@AllArgsConstructor
public enum InfractionPenalty {
  MUTE("15 minute mute", Duration.ofMinutes(15)),
  ONE_DAY("1 day ban", Duration.ofDays(1)),
  ONE_WEEK("1 week ban", Duration.ofDays(7)),
  ONE_MONTH("1 month ban", Duration.ofDays(30)),
  PERMANENT("permanent ban", Duration.ofDays(36_500));

  /** Infractions this close together count as one. */
  private static final Duration SAME_INFRACTION_WINDOW = Duration.ofDays(1);

  private final String label;
  @Getter private final Duration duration;

  /**
   * @param earlierInfractions When the player's earlier infractions were, oldest first.
   */
  public static InfractionPenalty of(
      final InfractionLevel level, final List<Instant> earlierInfractions, final Instant now) {
    final int stepsUp = countEarlierInfractions(earlierInfractions, now);
    return switch (level) {
      case NUISANCE -> values()[Math.min(MUTE.ordinal() + stepsUp, ONE_MONTH.ordinal())];
      case HOSTILE -> values()[Math.min(ONE_DAY.ordinal() + stepsUp, PERMANENT.ordinal())];
      case OUT -> PERMANENT;
    };
  }

  /** What another infraction would bring a player, for each level. */
  public static List<Penalty> nextPenalties(final List<InfractionRecord> earlierInfractions) {
    final List<Instant> dates =
        earlierInfractions.stream().map(InfractionRecord::dateCreated).toList();
    return Arrays.stream(InfractionLevel.values())
        .map(
            level ->
                Penalty.builder()
                    .level(level)
                    .description(of(level, dates, Instant.now()).describeToModerator())
                    .build())
        .toList();
  }

  private static int countEarlierInfractions(final List<Instant> infractions, final Instant now) {
    int count = 0;
    Instant windowEnd = Instant.MIN;
    for (final Instant infraction : infractions) {
      if (!infraction.isBefore(windowEnd)) {
        windowEnd = infraction.plus(SAME_INFRACTION_WINDOW);
        count++;
      }
    }
    final boolean isPartOfLastInfraction = now.isBefore(windowEnd);
    return isPartOfLastInfraction ? count - 1 : count;
  }

  public boolean isMute() {
    return this == MUTE;
  }

  /** Whether the ban is only one day long until a second moderator confirms it. */
  public boolean needsConfirmation() {
    return compareTo(ONE_DAY) > 0;
  }

  private String describeToModerator() {
    return needsConfirmation() ? label + " (1 day until a second moderator confirms it)" : label;
  }
}
