package org.triplea.modules.game.lobby.watcher;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.net.InetAddresses;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;

/**
 * Performs a 'reverse' connection back to a game host to ensure that they can be connected to from
 * the public internet (required if others are to join their game).
 */
@AllArgsConstructor(access = AccessLevel.PACKAGE, onConstructor_ = @VisibleForTesting)
class ConnectivityCheck {

  private final Supplier<Socket> socketSupplier;

  ConnectivityCheck() {
    this(Socket::new);
  }

  /**
   * Checks if the lobby can create a connection to a given game. The poster chooses the address, so
   * one inside our own network is refused; otherwise anyone could use the lobby to find out what
   * runs there. The poster's own address is always fine, eg: a game and a lobby on one machine.
   */
  boolean canDoReverseConnect(
      final String gameHostAddress, final int port, final String posterAddress) {
    final InetSocketAddress address = new InetSocketAddress(gameHostAddress, port);
    if (!address.isUnresolved()
        && isInternal(address.getAddress())
        && !address.getAddress().equals(InetAddresses.forString(posterAddress))) {
      return false;
    }
    try (Socket s = socketSupplier.get()) {
      s.connect(address, (int) TimeUnit.SECONDS.toMillis(10));
      return s.isConnected();
    } catch (final IOException e) {
      return false;
    }
  }

  private static boolean isInternal(final InetAddress address) {
    // Java's check for private IPv6 covers only the deprecated fec0::/10, not fc00::/7
    final boolean uniqueLocalIpv6 =
        address.getAddress().length == 16 && (address.getAddress()[0] & 0xfe) == 0xfc;
    return address.isLoopbackAddress()
        || address.isAnyLocalAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || uniqueLocalIpv6;
  }
}
