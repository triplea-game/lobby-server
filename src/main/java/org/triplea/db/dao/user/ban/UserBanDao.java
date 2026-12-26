package org.triplea.db.dao.user.ban;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.mapper.reflect.ConstructorMapper;

/** DAO for managing user bans (CRUD operations). */
@ApplicationScoped
@RequiredArgsConstructor(onConstructor_ = @Inject)
public class UserBanDao {
  private final Jdbi jdbi;

  /** Current bans, and infractions that still count even if their ban is over. */
  public List<UserBanRecord> lookupBans() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    select
                        b.public_id,
                        b.username,
                        b.system_id,
                        b.ip,
                        b.ban_expiry,
                        b.date_created,
                        b.level,
                        b.reason,
                        case when b.ban_expiry > now() then b.unconfirmed_expiry end
                          as unconfirmed_expiry,
                        m.username as moderator_name
                      from banned_user b
                      left join lobby_user m on m.id = b.moderator_id
                      where b.ban_expiry > now()
                        or (b.level is not null and b.date_created > now() - '1 year'::interval)
                      order by b.date_created desc
                    """)
                .map(ConstructorMapper.of(UserBanRecord.class))
                .list());
  }

  public Optional<BanLookupRecord> lookupBan(String ip, String systemId) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    select
                        public_id,
                        ban_expiry,
                        level,
                        reason
                      from banned_user
                      where (ip = :ip::inet or system_id = :systemId)
                        and ban_expiry > now()
                      order by ban_expiry desc
                      limit 1
                    """)
                .bind("ip", ip)
                .bind("systemId", systemId)
                .map(ConstructorMapper.of(BanLookupRecord.class))
                .findOne());
  }

  public boolean isBannedByIp(String ip) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    select exists (
                      select *
                      from banned_user
                      where ip = :ip::inet and ban_expiry > now()
                    )
                    """)
                .bind("ip", ip)
                .mapTo(Boolean.class)
                .one());
  }

  /** Returns the removed ban, or empty if there is no such ban. */
  public Optional<RemovedBanRecord> removeBan(String banId) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    delete from banned_user
                      where public_id = :banId
                      returning username, ip, ban_expiry, date_created
                    """)
                .bind("banId", banId)
                .map(ConstructorMapper.of(RemovedBanRecord.class))
                .findOne());
  }

  public int addBan(String banId, String username, String systemId, String ip, long banMinutes) {
    return jdbi.withHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    insert into banned_user
                    (public_id, username, system_id, ip, ban_expiry) values
                    (:banId, :username, :systemId, :ip::inet, now() + :banMinutes * '1 minute'::interval)
                    """)
                .bind("banId", banId)
                .bind("username", username)
                .bind("systemId", systemId)
                .bind("ip", ip)
                .bind("banMinutes", banMinutes)
                .execute());
  }

  /** The infractions of a player that still count, oldest first. */
  public List<InfractionRecord> lookupInfractions(String systemId) {
    return jdbi.withHandle(handle -> lookupInfractions(handle, systemId));
  }

  private static List<InfractionRecord> lookupInfractions(Handle handle, String systemId) {
    return handle
        .createQuery(
            """
            select level, reason, date_created
              from banned_user
              where system_id = :systemId
                and level is not null
                and date_created > now() - '1 year'::interval
              order by date_created
            """)
        .bind("systemId", systemId)
        .map(ConstructorMapper.of(InfractionRecord.class))
        .list();
  }

  /**
   * Stores an infraction, unless another moderator changed the player's record in the meantime.
   *
   * @param knownInfractionCount How many infractions of the player the penalty is based on.
   * @return False if the player has more or fewer infractions by now, nothing is stored then.
   */
  public boolean addInfraction(NewInfraction infraction, int knownInfractionCount) {
    return jdbi.inTransaction(
        handle -> {
          handle
              .createQuery("select 1 from pg_advisory_xact_lock(hashtext(:systemId))")
              .bind("systemId", infraction.getSystemId())
              .mapTo(Integer.class)
              .one();
          if (lookupInfractions(handle, infraction.getSystemId()).size() != knownInfractionCount) {
            return false;
          }
          handle
              .createUpdate(
                  """
                  insert into banned_user
                    (public_id, username, system_id, ip, level, reason, moderator_id,
                     ban_expiry, unconfirmed_expiry)
                  values
                    (:banId, :username, :systemId, :ip::inet, :level, :reason, :moderatorId,
                     now() + :banMinutes * '1 minute'::interval,
                     now() + :unconfirmedBanMinutes::bigint * '1 minute'::interval)
                  """)
              .bindBean(infraction)
              .execute();
          return true;
        });
  }

  /**
   * Gives a ban its full length. Only works while the player is still banned, and not for the
   * moderator who recorded the infraction.
   *
   * @return The name of the banned player, or empty if the ban can't be confirmed.
   */
  public Optional<String> confirmBan(String banId, int moderatorId) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    update banned_user
                      set ban_expiry = unconfirmed_expiry, unconfirmed_expiry = null
                      where public_id = :banId
                        and unconfirmed_expiry is not null
                        and ban_expiry > now()
                        and moderator_id <> :moderatorId
                      returning username
                    """)
                .bind("banId", banId)
                .bind("moderatorId", moderatorId)
                .mapTo(String.class)
                .findOne());
  }
}
