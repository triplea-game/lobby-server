package org.triplea.db.dao.moderator.report;

import java.time.Instant;
import javax.annotation.Nullable;
import org.jdbi.v3.core.mapper.reflect.ColumnName;
import org.triplea.http.client.lobby.report.PlayerReport;

public record PlayerReportRecord(
    @ColumnName("id") long id,
    @ColumnName("date_created") Instant dateCreated,
    @ColumnName("reporter_name") String reporterName,
    @ColumnName("reported_name") String reportedName,
    @ColumnName("reported_system_id") @Nullable String reportedSystemId,
    @ColumnName("reported_ip") @Nullable String reportedIp,
    @ColumnName("reason") String reason,
    @ColumnName("chat") String chat) {

  public PlayerReport toPlayerReport() {
    return PlayerReport.builder()
        .id(id)
        .epochMilliDate(dateCreated.toEpochMilli())
        .reporterName(reporterName)
        .reportedName(reportedName)
        .reportedSystemId(reportedSystemId)
        .reportedIp(reportedIp)
        .reason(reason)
        .chat(chat)
        .build();
  }
}
