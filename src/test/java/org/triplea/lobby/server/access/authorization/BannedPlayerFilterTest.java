package org.triplea.lobby.server.access.authorization;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.core.StringContains.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.triplea.db.dao.user.ban.BanLookupRecord;
import org.triplea.db.dao.user.ban.UserBanDao;
import org.triplea.http.client.lobby.login.LobbyLoginResponse;
import org.triplea.http.client.lobby.moderator.InfractionLevel;
import org.triplea.lobby.server.LobbyHeaders;

@SuppressWarnings("SameParameterValue")
@ExtendWith(MockitoExtension.class)
class BannedPlayerFilterTest {

  private static final Instant NOW_TIME = Instant.parse("2001-01-01T23:59:59.0Z");
  private static final String BAN_ID = "public-id";
  private static final String IP = "sample-ip";
  private static final String SYSTEM_ID = "system-id";

  @Mock private UserBanDao userBanDao;
  @Mock private Clock clock;
  @Mock private RoutingContext routingContext;
  @Mock private HttpServerRequest httpServerRequest;

  private BannedPlayerFilter bannedPlayerFilter;
  @Mock private ContainerRequestContext containerRequestContext;

  @BeforeEach
  void setup() {
    when(routingContext.request()).thenReturn(httpServerRequest);
    bannedPlayerFilter = new BannedPlayerFilter(userBanDao, clock, routingContext);
  }

  void givenIpAndSystemId() {
    when(httpServerRequest.remoteAddress())
        .thenReturn(io.vertx.core.net.SocketAddress.inetSocketAddress(0, IP));
    when(httpServerRequest.getHeader(LobbyHeaders.SYSTEM_ID_HEADER)).thenReturn(SYSTEM_ID);
  }

  @Nested
  class NotBanned {
    @Test
    @DisplayName("IP and System ID are ok, verify request is *not* aborted")
    void notBanned() {
      givenIpAndSystemId();
      givenIpIsNotBanned();

      bannedPlayerFilter.filter(containerRequestContext);

      verifyRequestIsAllowed();
    }

    private void givenIpIsNotBanned() {
      when(userBanDao.lookupBan(IP, SYSTEM_ID)).thenReturn(Optional.empty());
    }

    private void verifyRequestIsAllowed() {
      verify(containerRequestContext, never()).abortWith(any());
    }
  }

  @Nested
  class Banned {
    @Test
    @DisplayName("IP or System ID are banned, verify request is aborted")
    void ipIsBanned() {
      givenIpAndSystemId();
      givenCurrentTimeIs(NOW_TIME);
      givenBannedWithExpiryAndBanIdentifier(NOW_TIME.plus(5, ChronoUnit.MINUTES), BAN_ID);

      bannedPlayerFilter.filter(containerRequestContext);

      verifyForbiddenRequest();
    }

    @Test
    @DisplayName("Login is answered with a fail reason, clients can't read the text of a 401")
    void bannedPlayerSeesTheReasonWhenLoggingIn() {
      givenIpAndSystemId();
      givenCurrentTimeIs(NOW_TIME);
      givenBannedWithExpiryAndBanIdentifier(NOW_TIME.plus(5, ChronoUnit.MINUTES), BAN_ID);
      when(httpServerRequest.path()).thenReturn("/lobby/user-login/authenticate");

      bannedPlayerFilter.filter(containerRequestContext);

      final ArgumentCaptor<Response> responseCaptor = ArgumentCaptor.forClass(Response.class);
      verify(containerRequestContext).abortWith(responseCaptor.capture());
      final var loginResponse = (LobbyLoginResponse) responseCaptor.getValue().getEntity();
      assertThat(loginResponse.getFailReason(), containsString(BAN_ID));
      assertThat(loginResponse.getFailReason(), containsString("spamming the chat"));
      assertThat(loginResponse.getApiKey(), is(nullValue()));
    }

    private void givenCurrentTimeIs(final Instant nowTime) {
      when(clock.instant()).thenReturn(nowTime);
    }

    private void givenBannedWithExpiryAndBanIdentifier(
        final Instant banExpiry, final String banId) {
      when(userBanDao.lookupBan(IP, SYSTEM_ID))
          .thenReturn(
              Optional.of(
                  BanLookupRecord.builder()
                      .banExpiry(banExpiry)
                      .publicBanId(banId)
                      .level(InfractionLevel.HOSTILE)
                      .reason("spamming the chat")
                      .build()));
    }

    private void verifyForbiddenRequest() {
      final ArgumentCaptor<Response> responseCaptor = ArgumentCaptor.forClass(Response.class);
      verify(containerRequestContext).abortWith(responseCaptor.capture());

      final Response response = responseCaptor.getValue();
      assertThat(response.getStatus(), is(Response.Status.UNAUTHORIZED.getStatusCode()));
      assertThat((String) response.getEntity(), containsString("5 minutes"));
      assertThat((String) response.getEntity(), containsString(BAN_ID));
      assertThat((String) response.getEntity(), containsString("spamming the chat"));
      assertThat((String) response.getEntity(), containsString("HOSTILE"));
    }
  }

  @Nested
  class MissingSystemId {
    @Test
    @DisplayName("Missing system ID is a bad request and should be rejected")
    void noSystemId() {
      when(httpServerRequest.getHeader(LobbyHeaders.SYSTEM_ID_HEADER)).thenReturn(null);

      bannedPlayerFilter.filter(containerRequestContext);

      verifyForbiddenRequest();
    }

    private void verifyForbiddenRequest() {
      final ArgumentCaptor<Response> responseCaptor = ArgumentCaptor.forClass(Response.class);
      verify(containerRequestContext).abortWith(responseCaptor.capture());

      final Response response = responseCaptor.getValue();
      assertThat(response.getStatus(), is(Response.Status.UNAUTHORIZED.getStatusCode()));
    }
  }
}
