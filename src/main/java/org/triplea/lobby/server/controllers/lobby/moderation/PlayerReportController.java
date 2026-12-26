package org.triplea.lobby.server.controllers.lobby.moderation;

import com.google.common.base.Preconditions;
import com.google.common.base.Strings;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.security.RolesAllowed;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import org.jdbi.v3.core.Jdbi;
import org.triplea.db.dao.moderator.report.PlayerReportDao;
import org.triplea.db.dao.moderator.report.PlayerReportRecord;
import org.triplea.db.dao.user.role.UserRole;
import org.triplea.http.client.ServerPaths;
import org.triplea.http.client.lobby.LobbyConstants;
import org.triplea.http.client.lobby.report.PlayerReport;
import org.triplea.http.client.lobby.report.ReportPlayerRequest;
import org.triplea.lobby.server.HttpController;
import org.triplea.lobby.server.IpAddressExtractor;
import org.triplea.modules.chat.Chatters;

/** Reports of players about others, and what moderators do with them. */
@ApplicationScoped
@Path("/")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
public class PlayerReportController extends HttpController {
  static final int MAX_REPORTS_PER_DAY = 5;

  @Inject Jdbi jdbi;
  @Inject Chatters chatters;

  private PlayerReportDao playerReportDao;

  @PostConstruct
  void init() {
    playerReportDao = new PlayerReportDao(jdbi);
  }

  /**
   * Needs no login, because a player in a game has no connection to the lobby. Returns 429 if there
   * were too many reports from the same IP.
   */
  @POST
  @Path(ServerPaths.REPORT_PLAYER_PATH)
  public Response reportPlayer(
      @Context final RoutingContext routingContext, final ReportPlayerRequest report) {
    Preconditions.checkArgument(report != null);
    checkText(report.getReporterName(), LobbyConstants.USERNAME_MAX_LENGTH);
    checkText(report.getReportedName(), LobbyConstants.USERNAME_MAX_LENGTH);
    checkText(report.getReason(), ReportPlayerRequest.MAX_REASON_LENGTH);
    Preconditions.checkArgument(report.getChat() != null);
    Preconditions.checkArgument(report.getChat().length() <= ReportPlayerRequest.MAX_CHAT_LENGTH);

    final String reporterIp = IpAddressExtractor.extractIpAddress(routingContext);
    if (playerReportDao.countReportsOfLastDay(reporterIp) >= MAX_REPORTS_PER_DAY) {
      return Response.status(Response.Status.TOO_MANY_REQUESTS).build();
    }
    playerReportDao.addReport(report, reporterIp);
    chatters.sendToModerators(
        report.getReportedName() + " was reported. See Reports in the moderator toolbox.");
    return Response.ok().build();
  }

  private static void checkText(final String text, final int maxLength) {
    Preconditions.checkArgument(!Strings.nullToEmpty(text).isBlank());
    Preconditions.checkArgument(text.length() <= maxLength);
  }

  @GET
  @Path(ServerPaths.FETCH_REPORTS_PATH)
  @RolesAllowed(UserRole.MODERATOR)
  public List<PlayerReport> fetchReports() {
    return playerReportDao.fetchOpenReports().stream()
        .map(PlayerReportRecord::toPlayerReport)
        .toList();
  }

  /** Returns 400 if the report doesn't exist or is closed already. */
  @POST
  @Path(ServerPaths.CLOSE_REPORT_PATH)
  @RolesAllowed(UserRole.MODERATOR)
  public Response closeReport(@Context final SecurityContext sc, final long reportId) {
    final boolean closed = playerReportDao.closeReport(reportId, user(sc).getUserIdOrThrow());
    return Response.status(closed ? 200 : 400).build();
  }
}
