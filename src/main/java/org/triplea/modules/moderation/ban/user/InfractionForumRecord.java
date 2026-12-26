package org.triplea.modules.moderation.ban.user;

import com.google.common.annotations.VisibleForTesting;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.user.ban.InfractionRecord;
import org.triplea.db.dao.user.ban.InfractionToPostRecord;
import org.triplea.db.dao.user.ban.UserBanDao;

/**
 * Posts each infraction to the forum, where the moderators can review and discuss it. That takes
 * the place of a second moderator having to agree beforehand.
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
    } else {
      log.info("Infractions are not posted to the forum, no token or category is configured");
    }
  }

  @PreDestroy
  void shutDown() {
    executor.shutdown();
  }

  /**
   * Posts the infractions of the last week that the forum has no topic about. Usually that is the
   * one just recorded, but also any that the forum was down for.
   */
  public void postNewInfractions() {
    forumClient.ifPresent(client -> executor.execute(() -> postNewInfractions(client)));
  }

  private void postNewInfractions(final ForumClient client) {
    for (final InfractionToPostRecord infraction : userBanDao.lookupInfractionsToPost()) {
      try {
        final int topicId = client.createTopic(categoryId, title(infraction), content(infraction));
        userBanDao.setForumTopic(infraction.banId(), topicId);
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (final Exception e) {
        log.warn("Could not post infraction {}, the next one tries again", infraction.banId(), e);
        return;
      }
    }
  }

  /** Tells the topic of an infraction, if there is one, that a moderator has removed it. */
  public void postRemoval(final Integer topicId, final int moderatorId) {
    if (topicId == null || topicId == 0) {
      return;
    }
    forumClient.ifPresent(client -> executor.execute(() -> reply(client, topicId, moderatorId)));
  }

  private void reply(final ForumClient client, final int topicId, final int moderatorId) {
    try {
      client.reply(
          topicId, "Infraction removed by " + userBanDao.lookupModeratorName(moderatorId) + ".");
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (final Exception e) {
      log.warn("Could not post the removal of an infraction to topic {}", topicId, e);
    }
  }

  private static String title(final InfractionToPostRecord infraction) {
    return String.format(
        "%s: %s (%s)", infraction.username(), penalty(infraction), infraction.level());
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

        **Earlier infractions in the last 12 months:** %s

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
        earlierInfractions(infraction),
        chatBefore(infraction));
  }

  private String earlierInfractions(final InfractionToPostRecord infraction) {
    final List<InfractionRecord> earlier =
        userBanDao.lookupInfractions(infraction.systemId()).stream()
            .filter(other -> other.dateCreated().isBefore(infraction.dateCreated()))
            .toList();
    return earlier.isEmpty()
        ? "none"
        : earlier.stream()
            .map(
                other ->
                    String.format(
                        "%n- %s %s: %s",
                        other.dateCreated().toString().substring(0, 10),
                        other.level(),
                        other.reason()))
            .collect(Collectors.joining());
  }

  private String chatBefore(final InfractionToPostRecord infraction) {
    final List<String> lines = userBanDao.lookupChatBefore(infraction.dateCreated());
    // a line of backticks would end the block, and the rest could look like part of the post
    return lines.isEmpty() ? "(none)" : String.join("\n", lines).replace("`", "'");
  }
}
