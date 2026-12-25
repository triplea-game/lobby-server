package org.triplea.web.socket;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Limits how fast one websocket connection can send messages. Counted per connection rather than
 * per IP address, so that players behind one NAT can't use up each other's allowance; NGINX caps
 * how many connections one address can open.
 */
class MessageThrottle {
  /**
   * Game clients hide a player's chat past 20 messages a minute ('ChatFloodControl'), so twice that
   * leaves room for slaps and status changes on top of the most chat anyone would see.
   */
  static final int MESSAGES_PER_MINUTE = 40;

  /** How many messages are dropped before the sender counts as a flooder. */
  static final int MAX_DROPPED = 100;

  private static final Duration WINDOW = Duration.ofMinutes(1);
  private static final Duration COST = WINDOW.dividedBy(MESSAGES_PER_MINUTE);

  enum Verdict {
    ACCEPT,
    /** Drop the message and tell the sender; given once, until the full allowance is back. */
    DROP_AND_WARN,
    DROP,
    CLOSE
  }

  /** Each accepted message pushes 'fullAt', when the whole allowance is back, out by its cost. */
  private record Usage(Instant fullAt, int dropped) {}

  /** Expiry only bounds memory; {@link #check} decides when a connection's usage is stale. */
  private final Cache<String, Usage> usageBySessionId =
      Caffeine.newBuilder().expireAfterWrite(WINDOW).build();

  Verdict check(final String sessionId, final Instant now) {
    final var verdict = new AtomicReference<>(Verdict.ACCEPT);
    usageBySessionId
        .asMap()
        .compute(
            sessionId,
            (id, usage) -> {
              if (usage == null || !now.isBefore(usage.fullAt())) {
                return new Usage(now.plus(COST), 0);
              }
              final Instant fullAt = usage.fullAt().plus(COST);
              if (!fullAt.isAfter(now.plus(WINDOW))) {
                return new Usage(fullAt, usage.dropped());
              }
              final int dropped = usage.dropped() + 1;
              verdict.set(verdictForDropped(dropped));
              return new Usage(usage.fullAt(), dropped);
            });
    return verdict.get();
  }

  private static Verdict verdictForDropped(final int dropped) {
    if (dropped == 1) {
      return Verdict.DROP_AND_WARN;
    }
    return dropped > MAX_DROPPED ? Verdict.CLOSE : Verdict.DROP;
  }
}
