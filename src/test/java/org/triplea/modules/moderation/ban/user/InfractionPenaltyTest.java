package org.triplea.modules.moderation.ban.user;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.triplea.http.client.lobby.moderator.InfractionLevel;

class InfractionPenaltyTest {
  private static final Instant NOW = Instant.parse("2026-08-01T12:00:00Z");

  @ParameterizedTest
  @CsvSource({
    "NUISANCE, 0, MUTE",
    "NUISANCE, 1, TWO_DAYS",
    "NUISANCE, 2, ONE_WEEK",
    "NUISANCE, 3, ONE_MONTH",
    "NUISANCE, 9, ONE_MONTH",
    "HOSTILE, 0, TWO_DAYS",
    "HOSTILE, 1, ONE_WEEK",
    "HOSTILE, 2, ONE_MONTH",
    "HOSTILE, 3, ONE_YEAR",
    "HOSTILE, 9, ONE_YEAR",
    "OUT, 0, ONE_YEAR",
    "OUT, 9, ONE_YEAR",
  })
  void eachEarlierInfractionMovesOneStepUp(
      final InfractionLevel level, final int earlier, final InfractionPenalty expected) {
    final List<Instant> tenDaysApart =
        Stream.iterate(NOW.minus(Duration.ofDays(10L * earlier)), i -> i.plus(Duration.ofDays(10)))
            .limit(earlier)
            .toList();

    assertThat(InfractionPenalty.of(level, tenDaysApart, NOW)).isEqualTo(expected);
  }

  @Test
  void infractionsOfTheLastDayDoNotMakeTheNextOneWorse() {
    final List<Instant> threeToday =
        List.of(
            NOW.minus(Duration.ofHours(23)),
            NOW.minus(Duration.ofHours(5)),
            NOW.minus(Duration.ofMinutes(1)));

    assertThat(InfractionPenalty.of(InfractionLevel.HOSTILE, threeToday, NOW))
        .isEqualTo(InfractionPenalty.TWO_DAYS);
  }

  @Test
  void severalInfractionsWithinOneEarlierDayCountOnce() {
    final Instant lastMonth = NOW.minus(Duration.ofDays(30));
    final List<Instant> twoInOneDay = List.of(lastMonth, lastMonth.plus(Duration.ofHours(23)));

    assertThat(InfractionPenalty.of(InfractionLevel.HOSTILE, twoInOneDay, NOW))
        .isEqualTo(InfractionPenalty.ONE_WEEK);
  }

  @Test
  void anInfractionAfterExactlyOneDayIsANewOne() {
    final List<Instant> yesterday = List.of(NOW.minus(Duration.ofHours(24)));

    assertThat(InfractionPenalty.of(InfractionLevel.NUISANCE, yesterday, NOW))
        .isEqualTo(InfractionPenalty.TWO_DAYS);
  }

  @ParameterizedTest
  @CsvSource({
    "MUTE, false",
    "TWO_DAYS, false",
    "ONE_WEEK, true",
    "ONE_MONTH, true",
    "ONE_YEAR, true"
  })
  void onlyBansOfMoreThanTwoDaysNeedASecondModerator(
      final InfractionPenalty penalty, final boolean expected) {
    assertThat(penalty.needsConfirmation()).isEqualTo(expected);
  }
}
