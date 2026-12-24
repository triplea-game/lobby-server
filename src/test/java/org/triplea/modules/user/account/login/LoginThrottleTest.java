package org.triplea.modules.user.account.login;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class LoginThrottleTest {
  private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");

  private final LoginThrottle throttle = new LoginThrottle();

  @Test
  void firstFiveAttemptsAreAllowedImmediately() {
    for (int i = 0; i < 5; i++) {
      assertThat(throttle.startAttempt("player", NOON), is(Optional.empty()));
    }
  }

  /** Makes each attempt as soon as it is allowed, then reads the wait for the one after it. */
  @ParameterizedTest
  @CsvSource({"5, 30", "6, 60", "7, 120", "8, 240", "9, 480", "10, 900", "11, 900", "200, 900"})
  void waitDoublesUpToFifteenMinutes(final int attempts, final long expectedWaitSeconds) {
    Instant now = NOON;
    Duration wait = Duration.ZERO;
    for (int i = 0; i < attempts; i++) {
      now = now.plus(wait);
      throttle.startAttempt("player", now);
      // A refused attempt isn't counted, so this only reads the wait once the free ones are used.
      wait = i < 4 ? Duration.ZERO : throttle.startAttempt("player", now).orElseThrow();
    }

    assertThat(wait, is(Duration.ofSeconds(expectedWaitSeconds)));
  }

  @Test
  void refusedAttemptsDoNotExtendTheWait() {
    for (int i = 0; i < 5; i++) {
      throttle.startAttempt("player", NOON);
    }
    throttle.startAttempt("player", NOON.plusSeconds(10));
    throttle.startAttempt("player", NOON.plusSeconds(20));

    assertThat(throttle.startAttempt("player", NOON.plusSeconds(30)), is(Optional.empty()));
  }

  @Test
  void anHourWithoutAttemptsClearsTheCount() {
    for (int i = 0; i < 5; i++) {
      throttle.startAttempt("player", NOON);
    }
    final Instant onePm = NOON.plus(Duration.ofHours(1));

    for (int i = 0; i < 5; i++) {
      assertThat(throttle.startAttempt("player", onePm), is(Optional.empty()));
    }
  }

  @Test
  void resetClearsTheCount() {
    for (int i = 0; i < 5; i++) {
      throttle.startAttempt("player", NOON);
    }

    throttle.reset("player");

    assertThat(throttle.startAttempt("player", NOON), is(Optional.empty()));
  }

  @Test
  void accountsAreThrottledSeparately() {
    for (int i = 0; i < 5; i++) {
      throttle.startAttempt("player", NOON);
    }

    assertThat(throttle.startAttempt("someone-else", NOON), is(Optional.empty()));
  }

  @Test
  void parallelGuessesCannotExceedTheFreeAttempts() {
    final long allowed =
        IntStream.range(0, 1000)
            .parallel()
            .filter(i -> throttle.startAttempt("player", NOON).isEmpty())
            .count();

    assertThat(allowed, is(5L));
  }
}
