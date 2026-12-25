package org.triplea.web.socket;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.google.common.net.InetAddresses;
import com.google.gson.Gson;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.triplea.http.client.web.socket.MessageEnvelope;
import org.triplea.http.client.web.socket.messages.envelopes.ServerErrorMessage;

@SuppressWarnings({"SameParameterValue", "InnerClassMayBeStatic"})
@ExtendWith(MockitoExtension.class)
class GenericWebSocketTest {

  private static final Instant NOON = Instant.parse("2026-01-01T12:00:00Z");

  private static final Gson GSON = new Gson();

  @Mock private WebSocketSession session;

  @Mock private MessageSender messageSender;

  @Mock private WebSocketMessagingBus webSocketMessagingBus;

  @Mock private Predicate<InetAddress> banCheck;

  @InjectMocks private GenericWebSocket genericWebSocket;

  private final Cache<InetAddress, AtomicInteger> cache =
      Caffeine.newBuilder().expireAfterWrite(Duration.ofSeconds(60)).build();

  private final ArgumentCaptor<MessageEnvelope> messageCaptor =
      ArgumentCaptor.forClass(MessageEnvelope.class);

  @Test
  void verifyBannedSessionsAreDisconnected() {
    givenIpInSession("1.1.1.1");
    when(banCheck.test(InetAddresses.forString("1.1.1.1"))).thenReturn(true);

    genericWebSocket.onOpen(session);

    verify(webSocketMessagingBus, never()).onOpen(any());
    verify(session).close(any());
  }

  @Test
  void verifyNotBannedSessionsAreSentToMessagingBux() {
    givenOnOpenSessionWithIp("1.1.1.1");
    when(banCheck.test(InetAddresses.forString("1.1.1.1"))).thenReturn(false);

    genericWebSocket.onOpen(session);

    verify(webSocketMessagingBus).onOpen(session);
    verify(session, never()).close(any());
  }

  void givenOnOpenSessionWithIp(final String ip) {
    when(session.getRemoteAddress()).thenReturn(InetAddresses.forString(ip));
  }

  @Test
  @DisplayName(
      "Verify server responds to a bad message with error and increments bad message tracking")
  void invalidMessageButNotBurned() {
    givenIpInSession("1.1.1.1");

    genericWebSocket.onMessage(session, "message", cache);

    verify(messageSender).accept(eq(session), messageCaptor.capture());
    assertThat(
        "Server should responsd back with an error message, while under the bad message burn limit",
        messageCaptor.getValue().getMessageTypeId(),
        is(ServerErrorMessage.TYPE.getMessageTypeId()));
    assertThat(
        "Verify cache has been populated and incremented",
        cache.getIfPresent(InetAddresses.forString("1.1.1.1")).get(),
        is(1));
  }

  @Test
  void verifyBadMessageCacheIsIncremented() {
    givenIpInSession("1.1.1.1");
    givenIpHasBadMessageCount("1.1.1.1", 1);

    genericWebSocket.onMessage(session, "message", cache);

    assertThat(
        "Verify cache has been incremented",
        cache.getIfPresent(InetAddresses.forString("1.1.1.1")).get(),
        is(2));
  }

  private void givenIpInSession(final String ip) {
    when(session.getRemoteAddress()).thenReturn(InetAddresses.forString(ip));
  }

  @DisplayName("If a session has hit max bad messages, we ignore all messages from that session")
  @ParameterizedTest
  @MethodSource
  void atMaxBadMessagesWillBurnMessages(final String message) {
    givenIpInSession("1.1.1.1");
    givenIpHasBadMessageCount("1.1.1.1", GenericWebSocket.MAX_BAD_MESSAGES + 1);

    genericWebSocket.onMessage(session, message, cache);

    verify(webSocketMessagingBus, never()).onMessage(any(), any());
  }

  @SuppressWarnings("unused")
  private static List<String> atMaxBadMessagesWillBurnMessages() {
    return List.of(
        "invalid json message", new Gson().toJson(new ExampleMessage("valid json").toEnvelope()));
  }

  private void givenIpHasBadMessageCount(final String ip, final int count) {
    cache.put(InetAddresses.forString(ip), new AtomicInteger(count));
  }

  @Test
  @DisplayName("Happy case - Valid messages when under bad message limit are processed")
  void validMessageUnderLimit() {
    givenIpInSession("1.1.1.1");
    givenIpHasBadMessageCount("1.1.1.1", 1);
    //noinspection ConstantConditions
    assertThat("Verify test assumptions", 1 < GenericWebSocket.MAX_BAD_MESSAGES, is(true));

    final var messageEnvelope = new ExampleMessage("status").toEnvelope();

    genericWebSocket.onMessage(session, new Gson().toJson(messageEnvelope), cache);

    verify(webSocketMessagingBus).onMessage(session, messageEnvelope);
  }

  @Test
  void senderOverTheLimitIsWarnedOnceAndThenClosed() {
    givenIpInSession("1.1.1.1");
    when(session.getId()).thenReturn("session-id");
    final MessageEnvelope envelope = new ExampleMessage("flood").toEnvelope();
    final String message = GSON.toJson(envelope);

    sendWholeMessages(MessageThrottle.MESSAGES_PER_MINUTE + MessageThrottle.MAX_DROPPED, message);

    verify(webSocketMessagingBus, times(MessageThrottle.MESSAGES_PER_MINUTE))
        .onMessage(session, envelope);
    verify(messageSender).accept(eq(session), messageCaptor.capture());
    assertThat(
        messageCaptor.getValue().getMessageTypeId(),
        is(ServerErrorMessage.TYPE.getMessageTypeId()));
    verify(session, never()).close(any());

    sendWholeMessages(1, message);

    verify(session).close(any());
  }

  private void sendWholeMessages(final int count, final String message) {
    for (int i = 0; i < count; i++) {
      genericWebSocket.onMessage(session, message, true, NOON);
    }
  }

  @Test
  void messageOverTheLengthLimitIsRefusedWithAnError() {
    when(session.getId()).thenReturn("session-id");

    genericWebSocket.onMessage(
        session, "x".repeat(GenericWebSocket.MAX_MESSAGE_LENGTH + 1), true, NOON);

    verify(messageSender).accept(eq(session), messageCaptor.capture());
    assertThat(
        messageCaptor.getValue().getMessageTypeId(),
        is(ServerErrorMessage.TYPE.getMessageTypeId()));
    verify(webSocketMessagingBus, never()).onMessage(any(), any());
    verify(session, never()).close(any());
  }

  @Test
  void messageAtTheLengthLimitIsProcessed() {
    givenIpInSession("1.1.1.1");
    when(session.getId()).thenReturn("session-id");
    final int overhead = GSON.toJson(new ExampleMessage("").toEnvelope()).length();
    final MessageEnvelope envelope =
        new ExampleMessage("x".repeat(GenericWebSocket.MAX_MESSAGE_LENGTH - overhead)).toEnvelope();

    genericWebSocket.onMessage(session, GSON.toJson(envelope), true, NOON);

    verify(webSocketMessagingBus).onMessage(session, envelope);
  }

  @Test
  void fragmentedMessageClosesTheSession() {
    genericWebSocket.onMessage(session, "{", false, NOON);

    verify(session).close(any());
    verify(webSocketMessagingBus, never()).onMessage(any(), any());
  }
}
