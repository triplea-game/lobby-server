package org.triplea.modules.user.account.login;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Slows password guessing against one account, no matter how many IP addresses the guesses come
 * from. State is in memory only, so a restart clears it.
 */
class LoginThrottle {
  private static final int FREE_ATTEMPTS = 5;
  private static final Duration FIRST_WAIT = Duration.ofSeconds(30);
  private static final Duration MAX_WAIT = Duration.ofMinutes(15);
  private static final Duration RESET_AFTER = Duration.ofHours(1);

  private record Attempts(int count, Instant last) {
    Instant nextAllowed() {
      if (count < FREE_ATTEMPTS) {
        return last;
      }
      // The shift is capped because a long-running attack would overflow it.
      final Duration wait = FIRST_WAIT.multipliedBy(1L << Math.min(count - FREE_ATTEMPTS, 10));
      return last.plus(wait.compareTo(MAX_WAIT) < 0 ? wait : MAX_WAIT);
    }
  }

  /** Expiry and size only bound memory; {@link #startAttempt} decides when a count is stale. */
  private final Cache<String, Attempts> attemptsByUsername =
      Caffeine.newBuilder().expireAfterWrite(RESET_AFTER).maximumSize(100_000).build();

  /**
   * Claims one password attempt, or returns how long to wait for the next one. The attempt is
   * counted before the password is checked, so that parallel guesses can't all slip through ahead
   * of the first failure; {@link #reset} clears the count when the password turns out correct.
   */
  Optional<Duration> startAttempt(final String username, final Instant now) {
    final var wait = new AtomicReference<Duration>();
    attemptsByUsername
        .asMap()
        .compute(
            username,
            (name, attempts) -> {
              if (attempts == null || !now.isBefore(attempts.last().plus(RESET_AFTER))) {
                return new Attempts(1, now);
              }
              if (now.isBefore(attempts.nextAllowed())) {
                wait.set(Duration.between(now, attempts.nextAllowed()));
                return attempts;
              }
              return new Attempts(attempts.count() + 1, now);
            });
    return Optional.ofNullable(wait.get());
  }

  void reset(final String username) {
    attemptsByUsername.invalidate(username);
  }
}
