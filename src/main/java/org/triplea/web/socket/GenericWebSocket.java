package org.triplea.web.socket;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.annotations.VisibleForTesting;
import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import jakarta.websocket.CloseReason;
import jakarta.websocket.Session;
import java.io.IOException;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.triplea.http.client.web.socket.MessageEnvelope;
import org.triplea.http.client.web.socket.messages.envelopes.ServerErrorMessage;

/**
 * Extracts common code between websocket server methods. Each websocket endpoint is essentially
 * identical and they delegate their behavior to a 'messagingBus' which has listeners that will act
 * on messages received. In general there should not be many websocket endpoints and they are
 * grouped by the "types" of connections that are created to them (eg: players or games)
 */
@Slf4j
@AllArgsConstructor(access = AccessLevel.PACKAGE)
public class GenericWebSocket {
  @VisibleForTesting static final int MAX_BAD_MESSAGES = 2;

  /**
   * Game clients show the first 200 characters of a chat message. JSON escaping can grow a
   * character several times over, and this still leaves room to spare.
   */
  @VisibleForTesting static final int MAX_MESSAGE_LENGTH = 8192;

  private static final Gson GSON = new Gson();
  private static final Cache<InetAddress, AtomicInteger> badMessageCache =
      Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(30)).build();

  @Nonnull private final WebSocketMessagingBus webSocketMessagingBus;
  @Nullable private final Predicate<InetAddress> banCheck;
  @Nonnull private final MessageSender messageSender;
  private final MessageThrottle messageThrottle = new MessageThrottle();

  public GenericWebSocket(
      @Nonnull final WebSocketMessagingBus webSocketMessagingBus,
      @Nullable final Predicate<InetAddress> banCheck) {
    this(webSocketMessagingBus, banCheck, new MessageSender());
  }

  void onOpen(final Session session) {
    final Optional<String> ipAddress = RemoteAddressFilter.getIpAddress(session);
    if (ipAddress.isEmpty()) {
      log.warn(
          "Rejecting WebSocket connection — no client IP address available (session: {})",
          session.getId());
      try {
        session.close(
            new CloseReason(
                CloseReason.CloseCodes.UNEXPECTED_CONDITION, "Client IP address required"));
      } catch (final IOException e) {
        log.error("Error closing session with missing IP (session: {})", session.getId(), e);
      }
      return;
    }
    session.getUserProperties().put(InetExtractor.IP_ADDRESS_KEY, ipAddress.get());
    onOpen(WebSocketSessionAdapter.fromSession(session));
  }

  void onOpen(final WebSocketSession session) {
    if (isSessionBanned(session)) {
      disconnectBannedSession(session);
    } else {
      webSocketMessagingBus.onOpen(session);
    }
  }

  private boolean isSessionBanned(final WebSocketSession session) {
    return Optional.ofNullable(banCheck)
        .map(check -> check.test(session.getRemoteAddress()))
        .orElse(false);
  }

  private static void disconnectBannedSession(final WebSocketSession session) {
    session.close(new CloseReason(CloseReason.CloseCodes.NORMAL_CLOSURE, "You have been banned"));
  }

  /**
   * Handles a message, or closes the session if this is only a fragment of one. The server library
   * buffers the fragments of a message without any size limit, so endpoints take them one by one
   * instead; game clients don't fragment messages of an acceptable length.
   */
  void onMessage(final Session session, final String message, final boolean isLastFragment) {
    onMessage(WebSocketSessionAdapter.fromSession(session), message, isLastFragment, Instant.now());
  }

  @VisibleForTesting
  void onMessage(
      final WebSocketSession session,
      final String message,
      final boolean isLastFragment,
      final Instant now) {
    if (!isLastFragment) {
      session.close(new CloseReason(CloseReason.CloseCodes.TOO_BIG, "Message too long"));
      return;
    }
    switch (messageThrottle.check(session.getId(), now)) {
      case ACCEPT -> {
        if (message.length() > MAX_MESSAGE_LENGTH) {
          respondWithServerError(messageSender, session, "Message not sent, it is too long");
        } else {
          onMessage(session, message, badMessageCache);
        }
      }
      case DROP_AND_WARN ->
          respondWithServerError(
              messageSender,
              session,
              "You are sending messages too quickly, some were not sent. Please slow down.");
      case DROP -> {}
      case CLOSE -> {
        log.warn("Closing websocket of {}, sent too many messages", session.getRemoteAddress());
        session.close(new CloseReason(CloseReason.CloseCodes.VIOLATED_POLICY, "Too many messages"));
      }
    }
  }

  @VisibleForTesting
  void onMessage(
      final WebSocketSession session,
      final String message,
      final Cache<InetAddress, AtomicInteger> badMessageCache) {
    readJsonMessage(session, message, badMessageCache)
        .ifPresent(envelope -> webSocketMessagingBus.onMessage(session, envelope));
  }

  /**
   * Checks if session has sent too many bad messages, if so we ignore messages from that session
   * and return an empty. Otherwise we will convert the message JSON string to a {@code
   * MessageEnvelope} and return that. If the message is badly formatted, we'll send back an error
   * message response to the session, increment the bad message count and return an empty.
   */
  private Optional<MessageEnvelope> readJsonMessage(
      final WebSocketSession session,
      final String message,
      final Cache<InetAddress, AtomicInteger> badMessageCache) {

    if (burnMessagesFromThisSession(session, badMessageCache)) {
      // Burn the message -> no-op
      // To conserve server resources, we do not even log the message.
      return Optional.empty();
    }

    try {
      return Optional.of(GSON.fromJson(message, MessageEnvelope.class));
    } catch (final JsonSyntaxException e) {
      final InetAddress inetAddress = session.getRemoteAddress();
      incrementBadMessageCount(session, badMessageCache);
      logBadMessage(inetAddress, message);
      respondWithServerError(
          messageSender, session, "Server is unable to process request, error reading message");
      return Optional.empty();
    }
  }

  private static boolean burnMessagesFromThisSession(
      final WebSocketSession session, final Cache<InetAddress, AtomicInteger> badMessageCache) {
    final InetAddress inetAddress = session.getRemoteAddress();

    final int badMessageCount =
        Optional.ofNullable(badMessageCache.getIfPresent(inetAddress))
            .map(AtomicInteger::get)
            .orElse(0);

    return badMessageCount > MAX_BAD_MESSAGES;
  }

  private static void incrementBadMessageCount(
      final WebSocketSession session, final Cache<InetAddress, AtomicInteger> badMessageCache) {
    badMessageCache
        .asMap()
        .computeIfAbsent(session.getRemoteAddress(), inet -> new AtomicInteger(0))
        .incrementAndGet();
  }

  private static void logBadMessage(final InetAddress inetAddress, final String message) {
    log.warn(
        "Failed to decode JSON string from IP {}, into a MessageEnvelope: {}",
        inetAddress,
        message.substring(0, Math.min(message.length(), 500)));
  }

  private static void respondWithServerError(
      final MessageSender messageSender, final WebSocketSession session, final String error) {
    messageSender.accept(session, new ServerErrorMessage(error).toEnvelope());
  }

  void onClose(final Session session, final CloseReason closeReason) {
    onClose(WebSocketSessionAdapter.fromSession(session), closeReason);
  }

  void onClose(final WebSocketSession session, final CloseReason closeReason) {
    webSocketMessagingBus.onClose(session);
  }

  public void onError(final Session session, final Throwable throwable) {
    onError(WebSocketSessionAdapter.fromSession(session), throwable);
  }

  void onError(final WebSocketSession session, final Throwable throwable) {
    webSocketMessagingBus.onError(session, throwable);
  }
}
