package org.triplea.modules.moderation.remote.actions;

import java.net.InetAddress;
import javax.annotation.Nonnull;
import lombok.Builder;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.api.key.PlayerApiKeyDaoWrapper;
import org.triplea.db.dao.api.key.PlayerIdentifiersByApiKeyLookup;
import org.triplea.db.dao.moderator.ModeratorAuditHistoryDao;
import org.triplea.db.dao.moderator.ModeratorAuditHistoryDao.AuditAction;
import org.triplea.db.dao.moderator.ModeratorAuditHistoryDao.AuditArgs;
import org.triplea.db.dao.user.ban.UserBanDao;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.remote.actions.PlayerBannedMessage;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.remote.actions.ShutdownServerMessage;
import org.triplea.web.socket.WebSocketMessagingBus;

@Builder
public class RemoteActionsModule {
  @Nonnull private final UserBanDao userBanDao;
  @Nonnull private final ModeratorAuditHistoryDao auditHistoryDao;
  @Nonnull private final PlayerApiKeyDaoWrapper apiKeyDaoWrapper;
  @Nonnull private final WebSocketMessagingBus gameMessagingBus;

  public static RemoteActionsModule build(
      final Jdbi jdbi, final WebSocketMessagingBus gameMessagingBus) {
    return RemoteActionsModule.builder()
        .auditHistoryDao(new ModeratorAuditHistoryDao(jdbi))
        .userBanDao(new UserBanDao(jdbi))
        .apiKeyDaoWrapper(PlayerApiKeyDaoWrapper.build(jdbi))
        .gameMessagingBus(gameMessagingBus)
        .build();
  }

  public boolean isUserBanned(final InetAddress ip) {
    return userBanDao.isBannedByIp(ip.getHostAddress());
  }

  /**
   * Makes all hosts drop a player who stays in the lobby, EG: to free the seat of somebody who is
   * away. A running game ends for everybody if the player has a seat in it or hosts it.
   *
   * @return False if there is no such player.
   */
  public boolean removeFromGames(final int moderatorId, final String playerChatId) {
    final PlayerIdentifiersByApiKeyLookup player =
        apiKeyDaoWrapper.lookupPlayerByChatId(playerChatId).orElse(null);
    if (player == null) {
      return false;
    }
    // Hosts handle this by dropping the IP. The player isn't banned and can join again.
    gameMessagingBus.broadcastMessage(new PlayerBannedMessage(player.getIp()));
    auditHistoryDao.addAuditRecord(
        AuditArgs.builder()
            .actionName(AuditAction.BOOT_USER_FROM_BOT)
            .actionTarget(player.getUserName().getValue())
            .moderatorUserId(moderatorId)
            .build());
    return true;
  }

  public void addGameIdForShutdown(final int moderatorId, final String gameId) {
    auditHistoryDao.addAuditRecord(
        AuditArgs.builder()
            .actionName(AuditAction.REMOTE_SHUTDOWN)
            .actionTarget(gameId)
            .moderatorUserId(moderatorId)
            .build());

    gameMessagingBus.broadcastMessage(new ShutdownServerMessage(gameId));
  }
}
