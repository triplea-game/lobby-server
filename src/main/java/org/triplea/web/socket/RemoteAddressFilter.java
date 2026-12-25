package org.triplea.web.socket;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import io.quarkus.vertx.http.runtime.filters.Filters;
import io.undertow.websockets.UndertowSession;
import io.vertx.core.net.impl.ConnectionBase;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.websocket.Session;
import java.util.Optional;

/**
 * Remembers the client IP of each request on its network connection, where the WebSocket session
 * opened by that request can find it.
 *
 * <p>The usual place to do this is {@code ServerEndpointConfig.Configurator#modifyHandshake}, but
 * the user properties available there are shared by all connections to the endpoint, so clients
 * connecting at the same time would get each other's IP.
 *
 * <p>The IP is read from the {@code X-Forwarded-For} header set by the reverse proxy. If the header
 * is absent, {@link GenericWebSocket#onOpen} rejects the connection.
 */
@ApplicationScoped
public class RemoteAddressFilter {
  private static final AttributeKey<String> IP_ADDRESS =
      AttributeKey.valueOf(RemoteAddressFilter.class, "ipAddress");

  /** Higher runs first; Quarkus accepts WebSocket connections in a filter of priority 101. */
  private static final int PRIORITY = 1000;

  void register(@Observes final Filters filters) {
    filters.register(RemoteAddressFilter::rememberIpAddress, PRIORITY);
  }

  private static void rememberIpAddress(final RoutingContext context) {
    final Channel channel = ((ConnectionBase) context.request().connection()).channel();
    final String forwardedFor = context.request().getHeader("X-Forwarded-For");
    if (forwardedFor == null) {
      // The proxy may have used this connection for another client before
      channel.attr(IP_ADDRESS).set(null);
    } else {
      // X-Forwarded-For may be "client, proxy1, proxy2" — take the leftmost (original client)
      channel.attr(IP_ADDRESS).set(forwardedFor.split(",")[0].trim());
    }
    context.next();
  }

  static Optional<String> getIpAddress(final Session session) {
    return Optional.ofNullable(((UndertowSession) session).getChannel().attr(IP_ADDRESS).get());
  }
}
