package org.triplea.modules.moderation.report;

import java.util.function.Supplier;
import lombok.AllArgsConstructor;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.moderator.report.PlayerReportDao;

/** Tells a moderator who logs in how many reports wait for one, or nothing if there are none. */
@AllArgsConstructor
public class ModeratorTasks implements Supplier<String> {
  private final PlayerReportDao playerReportDao;

  public static ModeratorTasks build(final Jdbi jdbi) {
    return new ModeratorTasks(new PlayerReportDao(jdbi));
  }

  @Override
  public String get() {
    final int reports = playerReportDao.countOpenReports();
    return reports == 0
        ? ""
        : "\nReports waiting for a moderator: " + reports + ". See Reports in the toolbox.";
  }
}
