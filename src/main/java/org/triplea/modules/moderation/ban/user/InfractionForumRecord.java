package org.triplea.modules.moderation.ban.user;

import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.user.ban.InfractionToPostRecord;
import org.triplea.db.dao.user.ban.UserBanDao;

/**
 * Posts each infraction to the forum, where the moderators can review and discuss it. That takes
 * the place of a second moderator having to agree beforehand. Each player has one topic, so that it
 * shows whether the next penalty is fair.
 */
@ApplicationScoped
@Slf4j
public class InfractionForumRecord {
  /** One thread, so that no infraction is posted twice. */
  private final ExecutorService executor = Executors.newSingleThreadExecutor();

  private UserBanDao userBanDao;
  private Optional<ForumClient> forumClient = Optional.empty();
  private int categoryId;

  /** CDI no-arg constructor. */
  public InfractionForumRecord() {}

  @VisibleForTesting
  InfractionForumRecord(final Jdbi jdbi, final ForumClient forumClient, final int categoryId) {
    this.userBanDao = new UserBanDao(jdbi);
    this.forumClient = Optional.of(forumClient);
    this.categoryId = categoryId;
  }

  @Inject
  void configure(
      final Jdbi jdbi,
      @ConfigProperty(name = "app.forum-url") final URI forumUrl,
      @ConfigProperty(name = "app.forum-token") final Optional<String> token,
      @ConfigProperty(name = "app.forum-category-id") final Optional<Integer> category) {
    userBanDao = new UserBanDao(jdbi);
    if (token.isPresent() && category.isPresent()) {
      forumClient = Optional.of(new ForumClient(forumUrl, token.get()));
      categoryId = category.get();
    }
  }

  @PreDestroy
  void shutDown() {
    executor.shutdown();
  }

  /**
   * Posts the infractions of the last week that aren't on the forum yet. Usually that is the one
   * just recorded, but also any that the forum was down for.
   */
  public void postNewInfractions() {
    runWithForum(this::postNewInfractions);
  }

  private void runWithForum(final Consumer<ForumClient> action) {
    forumClient.ifPresentOrElse(
        client -> executor.execute(() -> action.accept(client)),
        () -> log.warn("Not posted to the forum, FORUM_TOKEN or FORUM_CATEGORY_ID is not set"));
  }

  private void postNewInfractions(final ForumClient client) {
    for (final InfractionToPostRecord infraction : userBanDao.lookupInfractionsToPost()) {
      try {
        userBanDao.setForumTopic(infraction.banId(), post(client, infraction));
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (final Exception e) {
        log.warn("Could not post infraction {}, the next one tries again", infraction.banId(), e);
        return;
      }
    }
  }

  /** Returns the id of the topic that the infraction was posted to. */
  private int post(final ForumClient client, final InfractionToPostRecord infraction)
      throws IOException, InterruptedException {
    final String content = content(infraction);
    final Optional<Integer> topicOfPlayer = userBanDao.lookupForumTopic(infraction.systemId());
    return topicOfPlayer.isPresent() && client.reply(topicOfPlayer.get(), content)
        ? topicOfPlayer.get()
        : client.createTopic(categoryId, "Infractions of " + infraction.username(), content);
  }

  /** Tells the topic of an infraction, if there is one, that a moderator has removed it. */
  public void postRemoval(
      @Nullable final Integer topicId, final String banId, final int moderatorId) {
    if (topicId == null || topicId == 0) {
      return;
    }
    runWithForum(client -> replyRemoval(client, topicId, banId, moderatorId));
  }

  private void replyRemoval(
      final ForumClient client, final int topicId, final String banId, final int moderatorId) {
    try {
      final String content =
          String.format(
              "Infraction removed by %s. Ban ID: %s",
              userBanDao.lookupModeratorName(moderatorId), banId);
      if (!client.reply(topicId, content)) {
        log.warn("Topic {} takes no reply that infraction {} was removed", topicId, banId);
      }
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (final Exception e) {
      log.warn("Could not post the removal of an infraction to topic {}", topicId, e);
    }
  }

  private static String penalty(final InfractionToPostRecord infraction) {
    return InfractionPenalty.describe(
        Duration.between(infraction.dateCreated(), infraction.banExpiry()));
  }

  private String content(final InfractionToPostRecord infraction) {
    return String.format(
        """
        - **Player:** %s
        - **Level:** %s
        - **Reason:** %s
        - **Penalty:** %s
        - **Moderator:** %s
        - **Ban ID:** %s

        **Lobby chat of the hour before:**

        ```
        %s
        ```

        Posted by the lobby. Reply to discuss. Any moderator can remove the infraction in the \
        toolbox, under Banned Users.
        """,
        infraction.username(),
        infraction.level(),
        infraction.reason(),
        penalty(infraction),
        infraction.moderatorName(),
        infraction.banId(),
        chatBefore(infraction));
  }

  private String chatBefore(final InfractionToPostRecord infraction) {
    final List<String> lines = userBanDao.lookupChatBefore(infraction.dateCreated());
    // a line of backticks would end the block, and the rest could look like part of the post
    return lines.isEmpty() ? "(none)" : String.join("\n", lines).replace("`", "'");
  }
}
