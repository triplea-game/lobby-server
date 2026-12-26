package org.triplea.db.dao.moderator.player.info;

import java.time.Instant;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import lombok.AllArgsConstructor;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.api.key.PlayerApiKeyDaoWrapper;
import org.triplea.db.dao.api.key.PlayerIdentifiersByApiKeyLookup;
import org.triplea.db.dao.user.ban.InfractionRecord;
import org.triplea.db.dao.user.ban.UserBanDao;
import org.triplea.db.dao.user.history.PlayerHistoryDao;
import org.triplea.db.dao.user.history.PlayerHistoryRecord;
import org.triplea.domain.data.SystemId;
import org.triplea.domain.data.UserName;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.http.client.lobby.moderator.PlayerSummary;
import org.triplea.http.client.lobby.moderator.PlayerSummary.Alias;
import org.triplea.http.client.lobby.moderator.PlayerSummary.BanInformation;
import org.triplea.http.client.lobby.moderator.PlayerSummary.Penalty;
import org.triplea.modules.chat.Chatters;
import org.triplea.modules.game.listing.GameListing;
import org.triplea.modules.moderation.ban.user.InfractionPenalty;

@AllArgsConstructor
public class FetchPlayerInfoModule {
  private final PlayerApiKeyDaoWrapper apiKeyDaoWrapper;
  private final PlayerInfoForModeratorDao playerInfoForModeratorDao;
  private final PlayerHistoryDao playerHistoryDao;
  private final UserBanDao userBanDao;
  private final Chatters chatters;
  private final GameListing gameListing;

  public static FetchPlayerInfoModule build(
      final Jdbi jdbi, final Chatters chatters, final GameListing gameListing) {
    return new FetchPlayerInfoModule(
        PlayerApiKeyDaoWrapper.build(jdbi),
        new PlayerInfoForModeratorDao(jdbi),
        new PlayerHistoryDao(jdbi),
        new UserBanDao(jdbi),
        chatters,
        gameListing);
  }

  public PlayerSummary fetchPlayerInfoAsModerator(final String playerChatId) {
    return fetchPlayerInfo(true, playerChatId);
  }

  public PlayerSummary fetchPlayerInfo(final String playerChatId) {
    return fetchPlayerInfo(false, playerChatId);
  }

  private PlayerSummary fetchPlayerInfo(final boolean isModerator, final String playerChatId) {
    final var chatterSession =
        chatters.lookupPlayerByChatId(playerChatId).orElseThrow(this::playerLeftChatException);

    var playerSummaryBuilder =
        PlayerSummary.builder()
            .registrationDateEpochMillis(lookupRegistrationDate(playerChatId))
            .currentGames(
                gameListing.getGameNamesPlayerHasJoined(
                    UserName.of(chatterSession.getChatParticipant().getUserName())));

    // if a moderator is requesting player data, then attach ban and aliases information
    if (isModerator) {
      final PlayerIdentifiersByApiKeyLookup gamePlayerLookup =
          apiKeyDaoWrapper
              .lookupPlayerByChatId(playerChatId)
              .orElseThrow(this::playerLeftChatException);
      final List<InfractionRecord> infractions =
          userBanDao.lookupInfractions(gamePlayerLookup.getSystemId().getValue());

      playerSummaryBuilder =
          playerSummaryBuilder
              .systemId(gamePlayerLookup.getSystemId().getValue())
              .ip(chatterSession.getIp().toString())
              .aliases(
                  lookupPlayerAliases(gamePlayerLookup.getSystemId(), gamePlayerLookup.getIp()))
              .bans(lookupPlayerBans(gamePlayerLookup.getSystemId(), gamePlayerLookup.getIp()))
              .infractions(infractions.stream().map(InfractionRecord::toInfraction).toList())
              .penalties(nextPenalties(infractions));
    }

    return playerSummaryBuilder.build();
  }

  @Nullable
  private Long lookupRegistrationDate(final String playerChatId) {
    return apiKeyDaoWrapper
        .lookupUserIdByChatId(playerChatId)
        .flatMap(playerHistoryDao::lookupPlayerHistoryByUserId)
        .map(PlayerHistoryRecord::getRegistrationDate)
        .orElse(null);
  }

  private IllegalArgumentException playerLeftChatException() {
    return new IllegalArgumentException("Player could not be found, have they left chat?");
  }

  private Collection<Alias> lookupPlayerAliases(final SystemId systemId, final String ip) {
    return playerInfoForModeratorDao.lookupPlayerAliasRecords(systemId.getValue(), ip).stream()
        .map(PlayerAliasRecord::toAlias)
        .collect(Collectors.toList());
  }

  private Collection<BanInformation> lookupPlayerBans(final SystemId systemId, final String ip) {
    return playerInfoForModeratorDao.lookupPlayerBanRecords(systemId.getValue(), ip).stream()
        .map(PlayerBanRecord::toBanInformation)
        .collect(Collectors.toList());
  }

  private static List<Penalty> nextPenalties(final List<InfractionRecord> infractions) {
    return Arrays.stream(InfractionLevel.values())
        .map(
            level ->
                Penalty.builder()
                    .level(level)
                    .description(
                        InfractionPenalty.of(
                                level,
                                infractions.stream().map(InfractionRecord::dateCreated).toList(),
                                Instant.now())
                            .describeToModerator())
                    .build())
        .toList();
  }
}
