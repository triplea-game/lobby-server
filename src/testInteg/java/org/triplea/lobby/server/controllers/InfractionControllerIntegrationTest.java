package org.triplea.lobby.server.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.quarkus.test.junit.QuarkusTest;
import java.util.Arrays;
import java.util.Map;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.http.client.lobby.moderator.PlayerSummary;
import org.triplea.http.client.lobby.moderator.toolbox.banned.user.UserBanData;
import org.triplea.lobby.server.ControllerIntegrationTest;
import org.triplea.lobby.server.HttpStatusException;
import org.triplea.lobby.server.LobbyHttpClientHelper;

@QuarkusTest
class InfractionControllerIntegrationTest extends ControllerIntegrationTest {
  private static final String RECORD_INFRACTION_PATH = "/lobby/moderator/record-infraction";
  private static final String FETCH_INFRACTIONS_PATH = "/lobby/moderator-toolbox/fetch-infractions";
  private static final String CONFIRM_USER_BAN_PATH = "/lobby/moderator-toolbox/confirm-user-ban";
  private static final String GET_USER_BANS_PATH = "/lobby/moderator-toolbox/get-user-bans";

  private LobbyHttpClientHelper client;

  @BeforeEach
  void setUp() {
    client = new LobbyHttpClientHelper(localhost, MODERATOR);
  }

  private static Map<String, Object> nuisance(final String reason, final int knownInfractions) {
    return Map.of(
        "playerChatId",
        "chatter-chat-id4",
        "level",
        "NUISANCE",
        "reason",
        reason,
        "knownInfractionCount",
        knownInfractions);
  }

  private static void assertStatus(final int status, final ThrowingCallable request) {
    assertThatThrownBy(request)
        .isInstanceOfSatisfying(
            HttpStatusException.class, e -> assertThat(e.getStatus()).isEqualTo(status));
  }

  @SuppressWarnings("unchecked")
  @Test
  void mustBeAuthorized() {
    assertNotAuthorized(
        NOT_MODERATORS,
        apiKey -> new LobbyHttpClientHelper(localhost, apiKey),
        c -> c.post(RECORD_INFRACTION_PATH, nuisance("spam", 0)),
        c -> c.post(FETCH_INFRACTIONS_PATH, "system-id"),
        c -> c.post(CONFIRM_USER_BAN_PATH, "ban-id"));
  }

  @Test
  void recordedInfractionIsListed() {
    client.post(RECORD_INFRACTION_PATH, nuisance("spam", 0));

    assertThat(Arrays.asList(client.get(GET_USER_BANS_PATH, UserBanData[].class)))
        .anySatisfy(
            ban -> {
              assertThat(ban.getUsername()).isEqualTo("anonymous");
              assertThat(ban.getLevel()).isEqualTo(InfractionLevel.NUISANCE);
              assertThat(ban.getReason()).isEqualTo("spam");
              assertThat(ban.getModeratorName()).isEqualTo("mod");
            });
  }

  @Test
  void playerWhoLeftIsIdentifiedByTheAccessLog() {
    client.post(
        RECORD_INFRACTION_PATH,
        Map.of(
            "username", "gone",
            "systemId", "system-id-gone",
            "ip", "7.7.7.7",
            "level", "HOSTILE",
            "reason", "slur"));

    final PlayerSummary player =
        client.post(FETCH_INFRACTIONS_PATH, "system-id-gone", PlayerSummary.class);
    assertThat(player.getInfractions()).hasSize(1);
    assertThat(player.getPenalties()).hasSize(3);
  }

  @Test
  void playerMustBeIdentified() {
    assertStatus(
        400,
        () -> client.post(RECORD_INFRACTION_PATH, Map.of("level", "HOSTILE", "reason", "slur")));
  }

  @Test
  void outdatedInfractionCountIsAConflict() {
    assertStatus(409, () -> client.post(RECORD_INFRACTION_PATH, nuisance("spam", 1)));
  }

  @Test
  void reasonIsRequiredAndLimited() {
    assertStatus(400, () -> client.post(RECORD_INFRACTION_PATH, nuisance(" ", 0)));
    assertStatus(400, () -> client.post(RECORD_INFRACTION_PATH, nuisance("x".repeat(201), 0)));
  }

  @Test
  void unknownLevelIsRefused() {
    assertStatus(
        400,
        () ->
            client.post(
                RECORD_INFRACTION_PATH,
                Map.of("playerChatId", "chatter-chat-id4", "level", "EVIL", "reason", "spam")));
  }

  @Test
  void confirmingAnUnknownBanIsABadRequest() {
    assertStatus(400, () -> client.post(CONFIRM_USER_BAN_PATH, "no-such-ban"));
  }
}
