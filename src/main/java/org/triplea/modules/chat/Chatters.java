package org.triplea.modules.chat;

import com.google.common.annotations.VisibleForTesting;
import jakarta.websocket.CloseReason;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.triplea.domain.data.UserName;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.ChatEventReceivedMessage;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.ChatParticipant;
import org.triplea.web.socket.MessageBroadcaster;
import org.triplea.web.socket.WebSocketSession;

/** Keeps the current list of ChatParticipants and maps them to their websocket session. */
@AllArgsConstructor
public class Chatters {
  private static final int MAX_CLOSE_REASON_BYTES = 123;

  @Getter(value = AccessLevel.PACKAGE, onMethod_ = @VisibleForTesting)
  private final Map<String, ChatterSession> participants = new ConcurrentHashMap<>();

  private final Map<InetAddress, Instant> playerMutes = new ConcurrentHashMap<>();

  public static Chatters build() {
    return new Chatters();
  }

  public Optional<ChatterSession> lookupPlayerBySession(final WebSocketSession senderSession) {
    return Optional.ofNullable(participants.get(senderSession.getId()));
  }

  public Optional<ChatterSession> lookupPlayerByChatId(final String playerChatId) {
    return participants.values().stream()
        .filter(
            chatterSession ->
                chatterSession.getChatParticipant().getPlayerChatId().equals(playerChatId))
        .findAny();
  }

  /** Adds a session; a player who is already connected keeps the status they have set. */
  public void connectPlayer(final ChatterSession chatterSession) {
    final ChatParticipant newParticipant = chatterSession.getChatParticipant();
    participantsByName(UserName.of(newParticipant.getUserName()))
        .findAny()
        .map(ChatParticipant::getStatus)
        .ifPresent(newParticipant::setStatus);
    participants.put(chatterSession.getSession().getId(), chatterSession);
  }

  /**
   * Stores the status on every session of the player. Clients show one entry per name, so sessions
   * with different statuses would make it a matter of chance which one is shown.
   */
  public void updateStatus(final UserName userName, final String status) {
    participantsByName(userName).forEach(participant -> participant.setStatus(status));
  }

  private Stream<ChatParticipant> participantsByName(final UserName userName) {
    return participants.values().stream()
        .map(ChatterSession::getChatParticipant)
        .filter(participant -> participant.getUserName().equals(userName.getValue()));
  }

  public Collection<ChatParticipant> getChatters() {
    return participants.values().stream()
        .map(ChatterSession::getChatParticipant)
        .collect(Collectors.toList());
  }

  public Optional<UserName> playerLeft(final WebSocketSession session) {
    return Optional.ofNullable(participants.remove(session.getId()))
        .map(ChatterSession::getChatParticipant)
        .map(ChatParticipant::getUserName)
        .map(UserName::of);
  }

  public boolean isPlayerConnected(final UserName userName) {
    return participants.values().stream()
        .map(ChatterSession::getChatParticipant)
        .map(ChatParticipant::getUserName)
        .anyMatch(userName::equals);
  }

  public Collection<WebSocketSession> fetchOpenSessions() {
    return participants.values().stream()
        .map(ChatterSession::getSession)
        .filter(WebSocketSession::isOpen)
        .collect(Collectors.toSet());
  }

  /**
   * Disconnects all sessions belonging to a given player identified by name. A disconnected session
   * is closed, the closure will trigger a notification on the client of the disconnected player.
   *
   * @param userName The name of the player whose sessions will be disconnected.
   * @param disconnectMessage Message that will be displayed to the disconnected player.
   * @return True if any sessions were disconnected, false if none (indicating player was no longer
   *     in chat).
   */
  public boolean disconnectPlayerByName(final UserName userName, final String disconnectMessage) {
    final Set<WebSocketSession> sessions =
        participants.values().stream()
            .filter(
                chatterSession ->
                    chatterSession.getChatParticipant().getUserName().equals(userName.toString()))
            .map(ChatterSession::getSession)
            .collect(Collectors.toSet());

    disconnectSession(sessions, disconnectMessage);
    return !sessions.isEmpty();
  }

  private void disconnectSession(
      final Collection<WebSocketSession> sessions, final String disconnectMessage) {
    final CloseReason closeReason =
        new CloseReason(
            CloseReason.CloseCodes.NORMAL_CLOSURE, truncateToCloseReason(disconnectMessage));
    // Do session disconnects as its own step to avoid concurrent modification.
    sessions.forEach(session -> session.close(closeReason));
  }

  /** The websocket protocol allows no longer close reason, and CloseReason throws if it is. */
  @VisibleForTesting
  static String truncateToCloseReason(final String message) {
    String truncated = message;
    while (truncated.getBytes(StandardCharsets.UTF_8).length > MAX_CLOSE_REASON_BYTES) {
      truncated = truncated.substring(0, truncated.length() - 1);
    }
    return truncated;
  }

  /** Shows a message in the chat window of just the players with the given IP. */
  public void sendToIp(final InetAddress ip, final String message) {
    MessageBroadcaster.build()
        .accept(sessionsOfIp(ip), new ChatEventReceivedMessage(message).toEnvelope());
  }

  /** Shows a message in the chat window of just the moderators. */
  public void sendToModerators(final String message) {
    MessageBroadcaster.build()
        .accept(
            participants.values().stream()
                .filter(chatterSession -> chatterSession.getChatParticipant().isModerator())
                .map(ChatterSession::getSession)
                .collect(Collectors.toSet()),
            new ChatEventReceivedMessage(message).toEnvelope());
  }

  private Set<WebSocketSession> sessionsOfIp(final InetAddress ip) {
    return participants.values().stream()
        .filter(chatterSession -> chatterSession.getIp().equals(ip))
        .map(ChatterSession::getSession)
        .collect(Collectors.toSet());
  }

  /**
   * Disconnects all sessions belonging to a given player identified by IP. A disconnected session
   * is closed, the closure will trigger a notification on the client of the disconnected player.
   *
   * @param ip The IP address of the player whose sessions will be disconnected.
   * @param disconnectMessage Message that will be displayed to the disconnected player.
   * @return True if any sessions were disconnected, false if none (indicating player was no longer
   *     in chat).
   */
  public boolean disconnectIp(final InetAddress ip, final String disconnectMessage) {
    final Set<WebSocketSession> sessions = sessionsOfIp(ip);

    disconnectSession(sessions, disconnectMessage);
    return !sessions.isEmpty();
  }

  /**
   * Checks if a given chatter is currently muted, if so returns the {@code Instant} when the mute
   * expires otherwise returns an empty optional
   */
  public Optional<Instant> getPlayerMuteExpiration(final InetAddress inetAddress) {
    return getPlayerMuteExpiration(inetAddress, Clock.systemUTC());
  }

  @VisibleForTesting
  Optional<Instant> getPlayerMuteExpiration(final InetAddress inetAddress, final Clock clock) {
    // if we have a mute
    return Optional.ofNullable(
        playerMutes.computeIfPresent(
            inetAddress,
            (address, existingBan) -> existingBan.isAfter(clock.instant()) ? existingBan : null));
  }

  public void mutePlayer(final String playerChatId, final long muteMinutes) {
    mutePlayer(playerChatId, muteMinutes, Clock.systemUTC(), MessageBroadcaster.build());
  }

  @VisibleForTesting
  void mutePlayer(
      final String playerChatId,
      final long muteMinutes,
      final Clock clock,
      final MessageBroadcaster messageBroadcaster) {
    lookupPlayerByChatId(playerChatId)
        .ifPresent(
            chatterSession -> {
              muteIpAddress(chatterSession.getIp(), muteMinutes, clock);
              broadCastPlayerMutedMessageToAllPlayer(
                  UserName.of(chatterSession.getChatParticipant().getUserName()),
                  muteMinutes,
                  messageBroadcaster);
            });
  }

  /** Mutes a player who may have left, in that case the other players aren't told. */
  public void muteIp(final InetAddress ip, final UserName userName, final long muteMinutes) {
    muteIpAddress(ip, muteMinutes, Clock.systemUTC());
    if (!sessionsOfIp(ip).isEmpty()) {
      broadCastPlayerMutedMessageToAllPlayer(userName, muteMinutes, MessageBroadcaster.build());
    }
  }

  public void unmuteIp(final InetAddress ip) {
    playerMutes.remove(ip);
  }

  private void muteIpAddress(final InetAddress ip, final long muteMinutes, final Clock clock) {
    final Instant muteUntil = clock.instant().plus(muteMinutes, ChronoUnit.MINUTES);
    playerMutes.put(ip, muteUntil);
  }

  private void broadCastPlayerMutedMessageToAllPlayer(
      final UserName userName,
      final long muteMinutes,
      final MessageBroadcaster messageBroadcaster) {
    messageBroadcaster.accept(
        fetchOpenSessions(),
        new ChatEventReceivedMessage(
                String.format(
                    "%s was muted by moderator for %s minutes", userName.getValue(), muteMinutes))
            .toEnvelope());
  }
}
