package org.triplea.modules.moderation.ban.user;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.triplea.db.dao.user.ban.InfractionRecord;
import org.triplea.http.client.lobby.moderator.PlayerSummary.Penalty;
import org.triplea.lobby.server.access.authorization.BanDurationFormatter;

/**
 * The penalties for infractions, mildest first. Each level of infraction starts on its own step,
 * and each earlier infraction moves the player one step up.
 */
@AllArgsConstructor
public enum InfractionPenalty {
  MUTE("15 minute mute", Duration.ofMinutes(15)),
  TWO_DAYS("2 day ban", Duration.ofDays(2)),
  ONE_WEEK("1 week ban", Duration.ofDays(7)),
  ONE_MONTH("1 month ban", Duration.ofDays(30)),
  ONE_YEAR("1 year ban", Duration.ofDays(365));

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
      case HOSTILE -> values()[Math.min(TWO_DAYS.ordinal() + stepsUp, ONE_YEAR.ordinal())];
      case OUT -> ONE_YEAR;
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
                    .level(level.name())
                    .examples(level.getExamples())
                    .penalty(of(level, dates, Instant.now()).label)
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

  /**
   * The words for the penalty of a stored infraction.
   *
   * @param ban Zero if the penalty was a mute.
   */
  static String describe(final Duration ban) {
    return Arrays.stream(values())
        .filter(penalty -> penalty.isMute() ? ban.isZero() : ban.equals(penalty.duration))
        .map(penalty -> penalty.label)
        .findAny()
        .orElseGet(() -> BanDurationFormatter.formatBanMinutes(ban.toMinutes()) + " ban");
  }

  public boolean isMute() {
    return this == MUTE;
  }
}
