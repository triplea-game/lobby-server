package org.triplea.db.dao.moderator.report;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.mapper.reflect.ConstructorMapper;
import org.triplea.http.client.lobby.report.ReportPlayerRequest;

@RequiredArgsConstructor
public class PlayerReportDao {
  private final Jdbi jdbi;

  /** Stores a report, and who last logged in under the reported name. */
  public void addReport(ReportPlayerRequest report, String reporterIp) {
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    insert into player_report
                      (reporter_name, reporter_ip, reported_name, reason, chat,
                       reported_system_id, reported_ip)
                    select :reporterName, :reporterIp::inet, :reportedName, :reason, :chat,
                        login.system_id, login.ip
                      from (values (1)) one_row
                      left join lateral (
                        select system_id, ip
                          from access_log
                          where username = :reportedName
                            and access_time > now() - '2 day'::interval
                          order by access_time desc
                          limit 1
                      ) login on true
                    """)
                .bindBean(report)
                .bind("reporterIp", reporterIp)
                .execute());
  }

  public int countReportsOfLastDay(String reporterIp) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    select count(*) from player_report
                      where reporter_ip = :reporterIp::inet
                        and date_created > now() - '1 day'::interval
                    """)
                .bind("reporterIp", reporterIp)
                .mapTo(Integer.class)
                .one());
  }

  /** The reports that no moderator has closed, newest first. */
  public List<PlayerReportRecord> fetchOpenReports() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    """
                    select id, date_created, reporter_name, reported_name, reported_system_id,
                        reported_ip, reason, chat
                      from player_report
                      where date_closed is null
                      order by date_created desc
                    """)
                .map(ConstructorMapper.of(PlayerReportRecord.class))
                .list());
  }

  public int countOpenReports() {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery("select count(*) from player_report where date_closed is null")
                .mapTo(Integer.class)
                .one());
  }

  /** Returns false if there is no such report, or somebody has closed it already. */
  public boolean closeReport(long reportId, int moderatorId) {
    return jdbi.withHandle(
        handle ->
            handle
                    .createUpdate(
                        """
                        update player_report
                          set closed_by = :moderatorId, date_closed = now()
                          where id = :reportId and date_closed is null
                        """)
                    .bind("moderatorId", moderatorId)
                    .bind("reportId", reportId)
                    .execute()
                == 1);
  }
}
