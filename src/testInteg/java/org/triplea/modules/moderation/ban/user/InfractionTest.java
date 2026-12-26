package org.triplea.modules.moderation.ban.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.github.database.rider.core.api.dataset.DataSet;
import com.github.database.rider.junit5.DBUnitExtension;
import com.google.common.net.InetAddresses;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.websocket.CloseReason;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.triplea.IntegTestExtension;
import org.triplea.db.dao.user.ban.NewInfraction;
import org.triplea.db.dao.user.ban.UserBanDao;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.http.client.lobby.moderator.RecordInfractionRequest;
import org.triplea.http.client.lobby.moderator.toolbox.banned.user.UserBanData;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.ChatParticipant;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.remote.actions.PlayerBannedMessage;
import org.triplea.modules.chat.ChatterSession;
import org.triplea.modules.chat.Chatters;
import org.triplea.web.socket.WebSocketMessagingBus;
import org.triplea.web.socket.WebSocketSession;

/** Records infractions of the player 'anonymous' (system-id4) in a real database. */
@QuarkusTest
@ExtendWith(IntegTestExtension.class)
@ExtendWith(DBUnitExtension.class)
@DataSet(value = "user_role.yml,lobby_user.yml,lobby_api_key.yml", useSequenceFiltering = false)
class InfractionTest {
  private static final String PLAYER_CHAT_ID = "chatter-chat-id4";
  private static final String SYSTEM_ID = "system-id4";
  private static final String IP = "127.0.0.1";
  private static final int MODERATOR = 5001;
  private static final int SECOND_MODERATOR = 5002;

  @Inject Jdbi jdbi;

  private final Chatters chatters = Chatters.build();
  private final WebSocketSession session = mock(WebSocketSession.class);
  private final WebSocketMessagingBus gameHosts = mock(WebSocketMessagingBus.class);

  private UserBanDao userBanDao;
  private UserBanService service;

  @BeforeEach
  void playerIsInLobby() {
    userBanDao = new UserBanDao(jdbi);
    service =
        UserBanService.builder()
            .jdbi(jdbi)
            .chatters(chatters)
            .chatMessagingBus(mock(WebSocketMessagingBus.class))
            .gameMessagingBus(gameHosts)
            .build();
    when(session.getId()).thenReturn("session");
    when(session.isOpen()).thenReturn(true);
    chatters.connectPlayer(
        ChatterSession.builder()
            .session(session)
            .apiKeyId(1)
            .ip(InetAddresses.forString(IP))
            .chatParticipant(
                ChatParticipant.builder()
                    .userName("anonymous")
                    .playerChatId(PLAYER_CHAT_ID)
                    .status("")
                    .build())
            .build());
  }

  private boolean record(final InfractionLevel level, final int knownInfractionCount) {
    return service.recordInfraction(
        MODERATOR,
        RecordInfractionRequest.builder()
            .playerChatId(PLAYER_CHAT_ID)
            .level(level)
            .reason("the reason")
            .knownInfractionCount(knownInfractionCount)
            .build());
  }

  /** Moves everything on record into the past, as if the moderators acted back then. */
  private void daysPass(final int days) {
    jdbi.useHandle(
        handle ->
            handle.execute(
                "update banned_user set "
                    + " date_created = date_created - ? * '1 day'::interval,"
                    + " ban_expiry = ban_expiry - ? * '1 day'::interval,"
                    + " unconfirmed_expiry = unconfirmed_expiry - ? * '1 day'::interval",
                days,
                days,
                days));
  }

  private Duration timeLeftOfBan() {
    return userBanDao
        .lookupBan(IP, SYSTEM_ID)
        .map(ban -> Duration.between(Instant.now(), ban.getBanExpiry()).plusMinutes(1))
        .orElse(Duration.ZERO);
  }

  @Test
  void firstNuisanceMutesWithoutBanning() {
    assertThat(record(InfractionLevel.NUISANCE, 0)).isTrue();

    assertThat(chatters.getPlayerMuteExpiration(InetAddresses.forString(IP))).isPresent();
    assertThat(userBanDao.lookupBan(IP, SYSTEM_ID)).isEmpty();
    assertThat(userBanDao.isBannedByIp(IP)).isFalse();
    verify(session, never()).close(any());
  }

  @Test
  void mutedPlayerIsToldTheReasonAndBanId() {
    record(InfractionLevel.NUISANCE, 0);

    final String banId = service.getBannedUsers().get(0).getBanId();
    final ArgumentCaptor<String> sent = ArgumentCaptor.forClass(String.class);
    Awaitility.await()
        .atMost(5, TimeUnit.SECONDS)
        .untilAsserted(
            () -> {
              verify(session, atLeast(2)).sendText(sent.capture());
              assertThat(sent.getAllValues())
                  .anyMatch(text -> text.contains("the reason") && text.contains(banId));
            });
  }

  @Test
  void infractionOfAPlayerWhoLeftCountsAndBans() {
    record(InfractionLevel.NUISANCE, 0);
    daysPass(30);
    chatters.playerLeft(session);
    final RecordInfractionRequest request =
        RecordInfractionRequest.builder()
            .username("anonymous")
            .systemId(SYSTEM_ID)
            .ip(IP)
            .level(InfractionLevel.NUISANCE)
            .reason("the reason")
            .knownInfractionCount(1)
            .build();

    assertThat(service.recordInfraction(MODERATOR, request)).isTrue();

    assertThat(timeLeftOfBan().toDays()).isEqualTo(1);
    assertThat(service.fetchInfractions(SYSTEM_ID).getInfractions()).hasSize(2);
  }

  @Test
  void playerWhoLeftIsStillMutedAfterComingBack() {
    chatters.playerLeft(session);

    record(InfractionLevel.NUISANCE, 0);

    assertThat(chatters.getPlayerMuteExpiration(InetAddresses.forString(IP))).isPresent();
    verify(session, never()).sendText(any());
  }

  @Test
  void removingAMuteLetsThePlayerTalkAgain() {
    record(InfractionLevel.NUISANCE, 0);

    assertThat(service.removeUserBan(MODERATOR, service.getBannedUsers().get(0).getBanId()))
        .isTrue();

    assertThat(chatters.getPlayerMuteExpiration(InetAddresses.forString(IP))).isEmpty();
    assertThat(userBanDao.lookupInfractions(SYSTEM_ID)).isEmpty();
  }

  @Test
  void removingAnOldInfractionKeepsAMuteForSomethingElse() {
    record(InfractionLevel.NUISANCE, 0);
    daysPass(30);
    chatters.mutePlayer(PLAYER_CHAT_ID, 60);

    service.removeUserBan(MODERATOR, service.getBannedUsers().get(0).getBanId());

    assertThat(chatters.getPlayerMuteExpiration(InetAddresses.forString(IP))).isPresent();
  }

  @Test
  void muteOfLastMonthMakesTheNextNuisanceABan() {
    record(InfractionLevel.NUISANCE, 0);
    daysPass(30);

    assertThat(record(InfractionLevel.NUISANCE, 1)).isTrue();

    assertThat(timeLeftOfBan().toDays()).isEqualTo(1);
  }

  @Test
  void infractionsOlderThanOneYearDoNotCount() {
    record(InfractionLevel.HOSTILE, 0);
    daysPass(367);

    assertThat(service.getBannedUsers()).isEmpty();
    assertThat(record(InfractionLevel.NUISANCE, 0)).isTrue();
    assertThat(userBanDao.lookupBan(IP, SYSTEM_ID)).isEmpty();
  }

  @Test
  void bannedPlayerIsDisconnectedWithTheReason() {
    record(InfractionLevel.HOSTILE, 0);

    final ArgumentCaptor<CloseReason> closeReason = ArgumentCaptor.forClass(CloseReason.class);
    verify(session).close(closeReason.capture());
    assertThat(closeReason.getValue().getReasonPhrase())
        .startsWith("You have been banned")
        .endsWith("the reason");
  }

  @Test
  void hostileDoesNotEndTheGamesOfThePlayer() {
    record(InfractionLevel.HOSTILE, 0);

    verifyNoInteractions(gameHosts);
  }

  @Test
  void outRemovesThePlayerFromGames() {
    record(InfractionLevel.OUT, 0);

    verify(gameHosts).broadcastMessage(new PlayerBannedMessage(IP));
  }

  @Test
  void secondModeratorActingOnOutdatedInfoChangesNothing() {
    record(InfractionLevel.HOSTILE, 0);

    assertThat(record(InfractionLevel.HOSTILE, 0)).isFalse();

    assertThat(userBanDao.lookupInfractions(SYSTEM_ID)).hasSize(1);
  }

  /** Both moderators act so close together that only the check on saving can tell. */
  @Test
  void infractionBasedOnAnOutdatedCountIsNotStored() {
    record(InfractionLevel.HOSTILE, 0);
    final NewInfraction infraction =
        NewInfraction.builder()
            .banId("second-ban")
            .username("anonymous")
            .systemId(SYSTEM_ID)
            .ip(IP)
            .level(InfractionLevel.HOSTILE)
            .reason("the reason")
            .moderatorId(SECOND_MODERATOR)
            .banMinutes(5)
            .build();

    assertThat(userBanDao.addInfraction(infraction, 0)).isFalse();

    assertThat(userBanDao.lookupInfractions(SYSTEM_ID)).hasSize(1);
  }

  @Test
  void longBanLastsOneDayUntilConfirmed() {
    record(InfractionLevel.OUT, 0);

    assertThat(timeLeftOfBan().toDays()).isEqualTo(1);
    final UserBanData ban = service.getBannedUsers().get(0);
    assertThat(ban.getBanExpiryIfConfirmed()).isGreaterThan(ban.getBanExpiry());
    assertThat(ban.getModeratorName()).isEqualTo("mod");
    assertThat(ban.getLevel()).isEqualTo(InfractionLevel.OUT);
  }

  @Test
  void anotherModeratorConfirmsALongBan() {
    record(InfractionLevel.OUT, 0);
    final String banId = service.getBannedUsers().get(0).getBanId();

    assertThat(service.confirmBan(SECOND_MODERATOR, banId)).isTrue();

    assertThat(timeLeftOfBan().toDays()).isGreaterThan(36_000);
    assertThat(service.getBannedUsers().get(0).getBanExpiryIfConfirmed()).isNull();
  }

  @Test
  void moderatorCannotConfirmTheirOwnBan() {
    record(InfractionLevel.OUT, 0);

    assertThat(service.confirmBan(MODERATOR, service.getBannedUsers().get(0).getBanId())).isFalse();

    assertThat(timeLeftOfBan().toDays()).isEqualTo(1);
  }

  @Test
  void banCannotBeConfirmedOnceTheDayIsOver() {
    record(InfractionLevel.OUT, 0);
    daysPass(2);

    assertThat(service.confirmBan(SECOND_MODERATOR, service.getBannedUsers().get(0).getBanId()))
        .isFalse();

    assertThat(service.getBannedUsers().get(0).getBanExpiryIfConfirmed()).isNull();
    assertThat(userBanDao.lookupBan(IP, SYSTEM_ID)).isEmpty();
  }

  @Test
  void bansWithHandPickedDurationDoNotCountAsInfractions() {
    userBanDao.addBan("old-ban", "anonymous", SYSTEM_ID, "9.9.9.9", 5);

    assertThat(record(InfractionLevel.NUISANCE, 0)).isTrue();
  }
}
