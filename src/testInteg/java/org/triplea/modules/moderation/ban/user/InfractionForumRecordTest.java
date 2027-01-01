package org.triplea.modules.moderation.ban.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.database.rider.core.api.dataset.DataSet;
import com.github.database.rider.junit5.DBUnitExtension;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.triplea.IntegTestExtension;
import org.triplea.db.dao.user.ban.NewInfraction;
import org.triplea.db.dao.user.ban.UserBanDao;

/** Posts to a small HTTP server that answers like the forum. */
@QuarkusTest
@ExtendWith(IntegTestExtension.class)
@ExtendWith(DBUnitExtension.class)
@DataSet(value = "user_role.yml,lobby_user.yml,lobby_api_key.yml", useSequenceFiltering = false)
class InfractionForumRecordTest {
  private static final int MODERATOR = 5001;

  @Inject Jdbi jdbi;

  private record Request(String path, String authorization, JsonObject body) {}

  private final List<Request> requests = new CopyOnWriteArrayList<>();
  private volatile int forumStatus = 200;
  private volatile String refusedPath = "";
  private volatile String forumAnswer = "{\"response\": {\"tid\": 77}}";

  private HttpServer forum;
  private UserBanDao userBanDao;
  private InfractionForumRecord forumRecord;

  @BeforeEach
  void startForum() throws Exception {
    forum = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    forum.createContext(
        "/",
        exchange -> {
          requests.add(
              new Request(
                  exchange.getRequestURI().getPath(),
                  exchange.getRequestHeaders().getFirst("Authorization"),
                  new Gson()
                      .fromJson(
                          new String(
                              exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                          JsonObject.class)));
          final byte[] answer = forumAnswer.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(
              exchange.getRequestURI().getPath().equals(refusedPath) ? 404 : forumStatus,
              answer.length);
          exchange.getResponseBody().write(answer);
          exchange.close();
        });
    forum.start();
    userBanDao = new UserBanDao(jdbi);
    forumRecord =
        new InfractionForumRecord(
            jdbi,
            new ForumClient(
                URI.create("http://localhost:" + forum.getAddress().getPort()), "forum-token"),
            42);
  }

  @AfterEach
  void stopForum() {
    forumRecord.shutDown();
    forum.stop(0);
  }

  private void addInfraction(final String banId, final long banMinutes, final int known) {
    addInfraction("secret-system-id", banId, banMinutes, known);
  }

  private void addInfraction(
      final String systemId, final String banId, final long banMinutes, final int known) {
    assertThat(
            userBanDao.addInfraction(
                NewInfraction.builder()
                    .banId(banId)
                    .username("troll")
                    .systemId(systemId)
                    .ip("9.8.7.6")
                    .level(InfractionLevel.HOSTILE)
                    .reason("reason of " + banId)
                    .moderatorId(MODERATOR)
                    .banMinutes(banMinutes)
                    .build(),
                known))
        .isTrue();
  }

  private void awaitRequests(final int count) {
    await().untilAsserted(() -> assertThat(requests).hasSize(count));
  }

  @Test
  void topicSaysWhatHappenedButNotTheIpOrSystemId() {
    jdbi.useHandle(
        handle ->
            handle.execute(
                "insert into lobby_chat_history(username, lobby_api_key_id, message)"
                    + " select 'troll', id, 'awful ``` things' from lobby_api_key limit 1"));
    addInfraction("ban", 2 * 24 * 60, 0);

    forumRecord.postNewInfractions();

    awaitRequests(1);
    final Request request = requests.get(0);
    assertThat(request.path()).isEqualTo("/api/v3/topics");
    assertThat(request.authorization()).isEqualTo("Bearer forum-token");
    assertThat(request.body().get("cid").getAsInt()).isEqualTo(42);
    assertThat(request.body().get("title").getAsString()).isEqualTo("Infractions of troll");
    assertThat(request.body().get("content").getAsString())
        .contains("**Reason:** reason of ban", "**Penalty:** 2 day ban", "**Moderator:** mod")
        .contains("troll: awful ''' things")
        .doesNotContain("secret-system-id", "9.8.7.6");
  }

  @Test
  void eachInfractionIsPostedOnce() {
    addInfraction("ban", 60, 0);
    forumRecord.postNewInfractions();
    awaitRequests(1);

    forumRecord.postNewInfractions();
    addInfraction("next", 60, 1);
    forumRecord.postNewInfractions();

    awaitRequests(2);
    assertThat(requests.get(1).body().get("content").getAsString()).contains("reason of next");
  }

  @Test
  void laterInfractionsOfAPlayerAreRepliesToTheirTopic() {
    addInfraction("first", 60, 0);
    addInfraction("second", 60, 1);
    addInfraction("other-system-id", "other", 60, 0);

    forumRecord.postNewInfractions();

    awaitRequests(3);
    assertThat(requests.stream().map(Request::path))
        .containsExactly("/api/v3/topics", "/api/v3/topics/77", "/api/v3/topics");
  }

  @Test
  void playerGetsANewTopicIfTheOldOneTakesNoReplies() {
    addInfraction("first", 60, 0);
    forumRecord.postNewInfractions();
    await().untilAsserted(() -> assertThat(userBanDao.lookupInfractionsToPost()).isEmpty());
    refusedPath = "/api/v3/topics/77";

    addInfraction("second", 60, 1);
    forumRecord.postNewInfractions();

    awaitRequests(3);
    assertThat(requests.get(2).path()).isEqualTo("/api/v3/topics");
  }

  @Test
  void whatTheForumWasDownForIsPostedLater() {
    forumStatus = 503;
    addInfraction("missed", 60, 0);
    forumRecord.postNewInfractions();
    awaitRequests(1);

    forumStatus = 200;
    addInfraction("next", 60, 1);
    forumRecord.postNewInfractions();

    awaitRequests(3);
    assertThat(requests.get(1).body().get("content").getAsString()).contains("reason of missed");
    assertThat(requests.get(2).body().get("content").getAsString()).contains("reason of next");
  }

  @Test
  void postThatWaitsForApprovalIsNotRepeated() {
    forumStatus = 202;
    forumAnswer = "{\"response\": {\"queued\": true}}";
    addInfraction("ban", 60, 0);
    forumRecord.postNewInfractions();
    awaitRequests(1);

    await().untilAsserted(() -> assertThat(userBanDao.lookupInfractionsToPost()).isEmpty());
  }

  @Test
  void removalIsPostedToTheTopic() {
    addInfraction("ban", 60, 0);
    forumRecord.postNewInfractions();
    await().untilAsserted(() -> assertThat(userBanDao.lookupInfractionsToPost()).isEmpty());

    forumRecord.postRemoval(
        userBanDao.removeBan("ban").orElseThrow().forumTopicId(), "ban", MODERATOR);

    awaitRequests(2);
    assertThat(requests.get(1).path()).isEqualTo("/api/v3/topics/77");
    assertThat(requests.get(1).body().get("content").getAsString())
        .isEqualTo("Infraction removed by mod. Ban ID: ban");
  }
}
