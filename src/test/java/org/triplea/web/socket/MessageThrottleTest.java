package org.triplea.web.socket;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.time.Instant;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.triplea.web.socket.MessageThrottle.Verdict;

class MessageThrottleTest {
  private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");

  private final MessageThrottle throttle = new MessageThrottle();

  private void useWholeAllowance(final String sessionId, final Instant now) {
    for (int i = 0; i < 40; i++) {
      assertThat(throttle.check(sessionId, now), is(Verdict.ACCEPT));
    }
  }

  @Test
  void burstOfFortyIsAcceptedThenDropped() {
    useWholeAllowance("session", NOON);

    assertThat(throttle.check("session", NOON), is(Verdict.DROP_AND_WARN));
    assertThat(throttle.check("session", NOON), is(Verdict.DROP));
  }

  @Test
  void steadyFortyPerMinuteIsNeverDropped() {
    for (int i = 0; i < 1000; i++) {
      assertThat(throttle.check("session", NOON.plusMillis(1500L * i)), is(Verdict.ACCEPT));
    }
  }

  @Test
  void oneMessageIsAllowedAgainEverySecondAndAHalf() {
    useWholeAllowance("session", NOON);
    throttle.check("session", NOON);

    assertThat(throttle.check("session", NOON.plusMillis(1499)), is(Verdict.DROP));
    assertThat(throttle.check("session", NOON.plusMillis(1500)), is(Verdict.ACCEPT));
    assertThat(throttle.check("session", NOON.plusMillis(1500)), is(Verdict.DROP));
  }

  @Test
  void quietMinuteRestoresTheAllowanceAndTheWarning() {
    useWholeAllowance("session", NOON);
    throttle.check("session", NOON);
    final Instant minuteLater = NOON.plusSeconds(60);

    useWholeAllowance("session", minuteLater);

    assertThat(throttle.check("session", minuteLater), is(Verdict.DROP_AND_WARN));
  }

  @Test
  void hundredDroppedMessagesAreToleratedBeforeClosing() {
    useWholeAllowance("session", NOON);
    throttle.check("session", NOON);
    for (int i = 0; i < 99; i++) {
      assertThat(throttle.check("session", NOON), is(Verdict.DROP));
    }

    assertThat(throttle.check("session", NOON), is(Verdict.CLOSE));
  }

  @Test
  void messagesAcceptedBetweenDropsDoNotSaveAFlooder() {
    final long closed =
        IntStream.range(0, 200)
            .filter(i -> throttle.check("session", NOON.plusMillis(100L * i)) == Verdict.CLOSE)
            .count();

    assertThat(closed > 0, is(true));
  }

  @Test
  void connectionsAreThrottledSeparately() {
    useWholeAllowance("session", NOON);
    throttle.check("session", NOON);

    assertThat(throttle.check("other-session", NOON), is(Verdict.ACCEPT));
  }

  @Test
  void parallelMessagesCannotExceedTheAllowance() {
    final long accepted =
        IntStream.range(0, 1000)
            .parallel()
            .filter(i -> throttle.check("session", NOON) == Verdict.ACCEPT)
            .count();

    assertThat(accepted, is(40L));
  }
}
