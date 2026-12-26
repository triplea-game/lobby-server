package org.triplea.modules.moderation.ban.user;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.net.InetAddresses;
import java.net.InetAddress;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.api.key.PlayerApiKeyDaoWrapper;
import org.triplea.db.dao.api.key.PlayerIdentifiersByApiKeyLookup;
import org.triplea.db.dao.moderator.ModeratorAuditHistoryDao;
import org.triplea.db.dao.user.ban.InfractionRecord;
import org.triplea.db.dao.user.ban.NewInfraction;
import org.triplea.db.dao.user.ban.RemovedBanRecord;
import org.triplea.db.dao.user.ban.UserBanDao;
import org.triplea.domain.data.UserName;
import org.triplea.http.client.lobby.moderator.BanPlayerRequest;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.http.client.lobby.moderator.PlayerSummary;
import org.triplea.http.client.lobby.moderator.RecordInfractionRequest;
import org.triplea.http.client.lobby.moderator.toolbox.banned.user.UserBanData;
import org.triplea.http.client.lobby.moderator.toolbox.banned.user.UserBanParams;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.ChatEventReceivedMessage;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.remote.actions.PlayerBannedMessage;
import org.triplea.lobby.server.access.authorization.BanDurationFormatter;
import org.triplea.modules.chat.Chatters;
import org.triplea.web.socket.WebSocketMessagingBus;

/**
 * Service layer for managing user bans, get bans, add and remove. User bans are done by MAC and IP
 * address, they are removed by the 'public ban id' that is assigned when a ban is issued.
 */
@AllArgsConstructor(access = AccessLevel.PACKAGE, onConstructor_ = @VisibleForTesting)
public class UserBanService {

  private final ModeratorAuditHistoryDao moderatorAuditHistoryDao;
  private final UserBanDao userBanDao;
  private final Supplier<String> publicIdSupplier;
  private final Chatters chatters;
  private final PlayerApiKeyDaoWrapper apiKeyDaoWrapper;
  private final WebSocketMessagingBus chatMessagingBus;
  private final WebSocketMessagingBus gameMessagingBus;

  @Builder
  public UserBanService(
      final Jdbi jdbi,
      final Chatters chatters,
      final WebSocketMessagingBus chatMessagingBus,
      final WebSocketMessagingBus gameMessagingBus) {
    moderatorAuditHistoryDao = new ModeratorAuditHistoryDao(jdbi);
    userBanDao = new UserBanDao(jdbi);
    publicIdSupplier = () -> UUID.randomUUID().toString();
    this.chatters = chatters;
    this.apiKeyDaoWrapper = PlayerApiKeyDaoWrapper.build(jdbi);
    this.chatMessagingBus = chatMessagingBus;
    this.gameMessagingBus = gameMessagingBus;
  }

  public List<UserBanData> getBannedUsers() {
    return userBanDao.lookupBans().stream()
        .map(
            daoData ->
                UserBanData.builder()
                    .banId(daoData.getPublicBanId())
                    .username(daoData.getUsername())
                    .hashedMac(daoData.getSystemId())
                    .ip(daoData.getIp())
                    .banDate(daoData.getDateCreated().toEpochMilli())
                    .banExpiry(daoData.getBanExpiry().toEpochMilli())
                    .level(daoData.getLevel())
                    .reason(daoData.getReason())
                    .moderatorName(daoData.getModeratorName())
                    .banExpiryIfConfirmed(
                        Optional.ofNullable(daoData.getUnconfirmedExpiry())
                            .map(Instant::toEpochMilli)
                            .orElse(null))
                    .build())
        .collect(Collectors.toList());
  }

  public boolean removeUserBan(final int moderatorId, final String banId) {
    final RemovedBanRecord removedBan = userBanDao.removeBan(banId).orElse(null);
    if (removedBan == null) {
      return false;
    }
    final Instant endOfMute = removedBan.dateCreated().plus(InfractionPenalty.MUTE.getDuration());
    // Otherwise the player may be muted for something else, that mute stays.
    if (removedBan.isMute() && endOfMute.isAfter(Instant.now())) {
      chatters.unmuteIp(InetAddresses.forString(removedBan.ip()));
    }

    moderatorAuditHistoryDao.addAuditRecord(
        ModeratorAuditHistoryDao.AuditArgs.builder()
            .actionName(ModeratorAuditHistoryDao.AuditAction.REMOVE_USER_BAN)
            .actionTarget(removedBan.username())
            .moderatorUserId(moderatorId)
            .build());
    return true;
  }

  /** The infractions of a player who may have left the lobby, and what another one would bring. */
  public PlayerSummary fetchInfractions(final String systemId) {
    final List<InfractionRecord> infractions = userBanDao.lookupInfractions(systemId);
    return PlayerSummary.builder()
        .infractions(infractions.stream().map(InfractionRecord::toInfraction).toList())
        .penalties(InfractionPenalty.nextPenalties(infractions))
        .build();
  }

  /**
   * Records an infraction and punishes the player for it. How hard depends on the level of the
   * infraction and on the player's earlier ones, see {@link InfractionPenalty}.
   *
   * @return False if the player's earlier infractions aren't the ones the moderator was shown,
   *     nothing happens to the player then.
   */
  public boolean recordInfraction(final int moderatorId, final RecordInfractionRequest request) {
    final PlayerIdentifiersByApiKeyLookup player = identifyPlayer(request);
    final List<Instant> earlierInfractions =
        userBanDao.lookupInfractions(player.getSystemId().getValue()).stream()
            .map(InfractionRecord::dateCreated)
            .toList();
    if (earlierInfractions.size() != request.getKnownInfractionCount()) {
      return false;
    }

    final InfractionPenalty penalty =
        InfractionPenalty.of(request.getLevel(), earlierInfractions, Instant.now());
    final InfractionPenalty penaltyForNow =
        penalty.needsConfirmation() ? InfractionPenalty.TWO_DAYS : penalty;
    final NewInfraction infraction =
        NewInfraction.builder()
            .banId(publicIdSupplier.get())
            .username(player.getUserName().getValue())
            .systemId(player.getSystemId().getValue())
            .ip(player.getIp())
            .level(request.getLevel())
            .reason(request.getReason())
            .moderatorId(moderatorId)
            .banMinutes(penaltyForNow.isMute() ? 0 : penaltyForNow.getDuration().toMinutes())
            .unconfirmedBanMinutes(
                penalty.needsConfirmation() ? penalty.getDuration().toMinutes() : null)
            .build();
    if (!userBanDao.addInfraction(infraction, request.getKnownInfractionCount())) {
      return false;
    }

    if (penaltyForNow.isMute()) {
      mutePlayer(infraction, penaltyForNow.getDuration().toMinutes());
    } else {
      removeFromLobby(infraction);
    }
    // Being dropped by a game host ends the game for everybody in it.
    if (request.getLevel() == InfractionLevel.OUT) {
      gameMessagingBus.broadcastMessage(new PlayerBannedMessage(infraction.getIp()));
    }

    moderatorAuditHistoryDao.addAuditRecord(
        ModeratorAuditHistoryDao.AuditArgs.builder()
            .moderatorUserId(moderatorId)
            .actionName(ModeratorAuditHistoryDao.AuditAction.RECORD_INFRACTION)
            .actionTarget(infraction.getUsername())
            .build());
    return true;
  }

  private PlayerIdentifiersByApiKeyLookup identifyPlayer(final RecordInfractionRequest request) {
    return request.getPlayerChatId() == null
        ? PlayerIdentifiersByApiKeyLookup.builder()
            .userName(request.getUsername())
            .systemId(request.getSystemId())
            .ip(request.getIp())
            .build()
        : apiKeyDaoWrapper
            .lookupPlayerByChatId(request.getPlayerChatId())
            .orElseThrow(() -> new IllegalArgumentException("Player could not be found"));
  }

  private void mutePlayer(final NewInfraction infraction, final long minutes) {
    final InetAddress ip = InetAddresses.forString(infraction.getIp());
    chatters.muteIp(ip, UserName.of(infraction.getUsername()), minutes);
    chatters.sendToIp(
        ip,
        String.format(
            "You have been muted for %s.  Infraction: %s,  Reason: %s,  Ban-ID: %s",
            BanDurationFormatter.formatBanMinutes(minutes),
            infraction.getLevel(),
            infraction.getReason(),
            infraction.getBanId()));
  }

  private void removeFromLobby(final NewInfraction infraction) {
    final String duration = BanDurationFormatter.formatBanMinutes(infraction.getBanMinutes());
    // Clients recognize a ban by the start of this text. The ban id doesn't fit in, the player gets
    // it when logging in again.
    final String message =
        String.format(
            "You have been banned for %s (%s). Reason: %s",
            duration, infraction.getLevel(), infraction.getReason());
    if (chatters.disconnectIp(InetAddresses.forString(infraction.getIp()), message)) {
      chatMessagingBus.broadcastMessage(
          new ChatEventReceivedMessage(
              String.format(
                  "%s violated lobby rules and was banned for %s",
                  infraction.getUsername(), duration)));
    }
  }

  /**
   * Gives a ban its full length, on behalf of a second moderator.
   *
   * @return False if the ban isn't waiting for confirmation by this moderator.
   */
  public boolean confirmBan(final int moderatorId, final String banId) {
    final String username = userBanDao.confirmBan(banId, moderatorId).orElse(null);
    if (username == null) {
      return false;
    }
    moderatorAuditHistoryDao.addAuditRecord(
        ModeratorAuditHistoryDao.AuditArgs.builder()
            .moderatorUserId(moderatorId)
            .actionName(ModeratorAuditHistoryDao.AuditAction.CONFIRM_USER_BAN)
            .actionTarget(username)
            .build());
    return true;
  }

  public void banUser(final int moderatorId, final BanPlayerRequest banPlayerRequest) {
    apiKeyDaoWrapper
        .lookupPlayerByChatId(banPlayerRequest.getPlayerChatId())
        .map(
            gamePlayerLookup -> toUserBanParams(gamePlayerLookup, banPlayerRequest.getBanMinutes()))
        .ifPresent(banUserParams -> banUser(moderatorId, banUserParams));
  }

  public void banUser(final int moderatorId, final UserBanParams userBanParams) {
    persistUserBanToDatabase(userBanParams);

    if (removePlayerFromChat(userBanParams)) {
      broadcastToChattersPlayerBannedMessage(userBanParams);
    }

    // notify game hosts of the ban
    gameMessagingBus.broadcastMessage(new PlayerBannedMessage(userBanParams.getIp()));

    recordBanInModeratorAuditLog(moderatorId, userBanParams);
  }

  private static UserBanParams toUserBanParams(
      final PlayerIdentifiersByApiKeyLookup gamePlayerLookup, final long banMinutes) {
    return UserBanParams.builder()
        .systemId(gamePlayerLookup.getSystemId().getValue())
        .username(gamePlayerLookup.getUserName().getValue())
        .ip(gamePlayerLookup.getIp())
        .minutesToBan(banMinutes)
        .build();
  }

  private void persistUserBanToDatabase(final UserBanParams userBanParams) {
    if (userBanDao.addBan(
            publicIdSupplier.get(),
            userBanParams.getUsername(),
            userBanParams.getSystemId(),
            userBanParams.getIp(),
            userBanParams.getMinutesToBan())
        != 1) {
      throw new IllegalStateException("Failed to insert ban record:" + userBanParams);
    }
  }

  private boolean removePlayerFromChat(final UserBanParams userBanParams) {
    return chatters.disconnectIp(
        InetAddresses.forString(userBanParams.getIp()),
        String.format(
            "You have been banned for %s for violating lobby rules",
            BanDurationFormatter.formatBanMinutes(userBanParams.getMinutesToBan())));
  }

  private void broadcastToChattersPlayerBannedMessage(final UserBanParams banUserParams) {
    chatMessagingBus.broadcastMessage(
        new ChatEventReceivedMessage(
            String.format(
                "%s violated lobby rules and was banned for %s",
                banUserParams.getUsername(),
                BanDurationFormatter.formatBanMinutes(banUserParams.getMinutesToBan()))));
  }

  private void recordBanInModeratorAuditLog(
      final int moderatorId, final UserBanParams userBanParams) {
    moderatorAuditHistoryDao.addAuditRecord(
        ModeratorAuditHistoryDao.AuditArgs.builder()
            .moderatorUserId(moderatorId)
            .actionName(ModeratorAuditHistoryDao.AuditAction.BAN_USER)
            .actionTarget(
                userBanParams.getUsername() + " " + userBanParams.getMinutesToBan() + " minutes")
            .build());
  }
}
