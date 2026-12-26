package org.triplea.lobby.server.controllers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.triplea.http.client.lobby.report.PlayerReport;
import org.triplea.http.client.lobby.report.ReportPlayerRequest;
import org.triplea.lobby.server.ControllerIntegrationTest;
import org.triplea.lobby.server.HttpStatusException;
import org.triplea.lobby.server.LobbyHttpClientHelper;
import org.triplea.modules.moderation.report.ModeratorTasks;

@QuarkusTest
class PlayerReportControllerIntegrationTest extends ControllerIntegrationTest {
  private static final String REPORT_PLAYER_PATH = "/lobby/report-player";
  private static final String FETCH_REPORTS_PATH = "/lobby/moderator-toolbox/fetch-reports";
  private static final String CLOSE_REPORT_PATH = "/lobby/moderator-toolbox/close-report";
  private static final String REMOVE_FROM_GAMES_PATH = "/lobby/moderator/remove-from-games";

  @Inject Jdbi jdbi;

  /** Has no API key, like a player in a game. */
  private LobbyHttpClientHelper player;

  private LobbyHttpClientHelper moderator;

  @BeforeEach
  void setUp() {
    player = new LobbyHttpClientHelper(localhost);
    moderator = new LobbyHttpClientHelper(localhost, MODERATOR);
  }

  private static ReportPlayerRequest report(final String reportedName) {
    return ReportPlayerRequest.builder()
        .reporterName("reporter")
        .reportedName(reportedName)
        .reason("slurs")
        .chat("troll: something awful")
        .build();
  }

  private List<PlayerReport> fetchReports() {
    return List.of(moderator.get(FETCH_REPORTS_PATH, PlayerReport[].class));
  }

  private static void assertStatus(final int status, final Runnable request) {
    assertThatThrownBy(request::run)
        .isInstanceOfSatisfying(
            HttpStatusException.class, e -> assertThat(e.getStatus()).isEqualTo(status));
  }

  @SuppressWarnings("unchecked")
  @Test
  void onlyModeratorsSeeAndCloseReports() {
    assertNotAuthorized(
        NOT_MODERATORS,
        apiKey -> new LobbyHttpClientHelper(localhost, apiKey),
        c -> c.get(FETCH_REPORTS_PATH, PlayerReport[].class),
        c -> c.post(CLOSE_REPORT_PATH, "1"),
        c -> c.post(REMOVE_FROM_GAMES_PATH, "chatter-chat-id4"));
  }

  @Test
  void reportShowsWhoLastUsedTheName() {
    jdbi.useHandle(
        handle ->
            handle.execute(
                "insert into access_log(access_time, username, ip, system_id) values"
                    + " (now() - '3 hour'::interval, 'troll', '1.1.1.1', 'earlier'),"
                    + " (now() - '1 hour'::interval, 'troll', '2.2.2.2', 'latest')"));

    player.post(REPORT_PLAYER_PATH, report("troll"));

    assertThat(fetchReports())
        .singleElement()
        .satisfies(
            report -> {
              assertThat(report.getReporterName()).isEqualTo("reporter");
              assertThat(report.getReportedSystemId()).isEqualTo("latest");
              assertThat(report.getReportedIp()).isEqualTo("2.2.2.2");
              assertThat(report.getReason()).isEqualTo("slurs");
              assertThat(report.getChat()).isEqualTo("troll: something awful");
            });
  }

  @Test
  void playerWithoutARecentLoginCanBeReported() {
    player.post(REPORT_PLAYER_PATH, report("stranger"));

    assertThat(fetchReports().get(0).getReportedSystemId()).isNull();
  }

  @Test
  void closedReportIsGone() {
    player.post(REPORT_PLAYER_PATH, report("troll"));
    final String id = String.valueOf(fetchReports().get(0).getId());

    moderator.post(CLOSE_REPORT_PATH, id);

    assertThat(fetchReports()).isEmpty();
    assertStatus(400, () -> moderator.post(CLOSE_REPORT_PATH, id));
  }

  @Test
  void reportsPerDayAreLimited() {
    for (int i = 0; i < 5; i++) {
      player.post(REPORT_PLAYER_PATH, report("troll" + i));
    }

    assertStatus(429, () -> player.post(REPORT_PLAYER_PATH, report("one-too-many")));
  }

  @Test
  void reasonIsRequired() {
    assertStatus(
        400,
        () ->
            player.post(
                REPORT_PLAYER_PATH,
                ReportPlayerRequest.builder()
                    .reporterName("reporter")
                    .reportedName("troll")
                    .reason(" ")
                    .chat("")
                    .build()));
  }

  @Test
  void moderatorsAreRemindedOfOpenReports() {
    assertThat(ModeratorTasks.build(jdbi).get()).isEmpty();

    player.post(REPORT_PLAYER_PATH, report("troll"));

    assertThat(ModeratorTasks.build(jdbi).get()).contains("moderator: 1.");
  }

  @Test
  void removeFromGamesNeedsAKnownPlayer() {
    moderator.post(REMOVE_FROM_GAMES_PATH, "chatter-chat-id4");

    assertStatus(400, () -> moderator.post(REMOVE_FROM_GAMES_PATH, "nobody"));
  }
}
