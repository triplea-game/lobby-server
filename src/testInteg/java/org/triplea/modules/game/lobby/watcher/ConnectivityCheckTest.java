package org.triplea.modules.game.lobby.watcher;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.core.Is.is;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ConnectivityCheckTest {
  @Mock private Socket socket;

  private ConnectivityCheck connectivityCheck;

  @BeforeEach
  void setUp() {
    connectivityCheck = new ConnectivityCheck(() -> socket);
  }

  @Test
  void connectionSuccess() throws IOException {
    when(socket.isConnected()).thenReturn(true);

    final boolean result =
        connectivityCheck.canDoReverseConnect("game-host-address", 123, "203.0.113.5");

    assertThat(result, is(true));
    verify(socket).close();
  }

  @Test
  void connectionFailure() throws IOException {
    doThrow(new IOException("simulated exception"))
        .when(socket)
        .connect(eq(new InetSocketAddress("game-host-address", 123)), anyInt());

    final boolean result =
        connectivityCheck.canDoReverseConnect("game-host-address", 123, "203.0.113.5");

    assertThat(result, is(false));
    verify(socket).close();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "127.0.0.1",
        "0.0.0.0",
        "10.0.0.1",
        "172.17.0.1",
        "192.168.1.1",
        "169.254.169.254",
        "::1",
        "fe80::1",
        "fd00::1",
        "::ffff:127.0.0.1"
      })
  void internalAddressIsRefusedWithoutConnecting(final String gameHostAddress) {
    final boolean result =
        connectivityCheck.canDoReverseConnect(gameHostAddress, 5432, "203.0.113.5");

    assertThat(result, is(false));
    verifyNoInteractions(socket);
  }

  @ParameterizedTest
  @ValueSource(strings = {"203.0.113.77", "2001:db8::77"})
  void publicAddressOtherThanThePostersIsChecked(final String gameHostAddress) {
    when(socket.isConnected()).thenReturn(true);

    assertThat(
        connectivityCheck.canDoReverseConnect(gameHostAddress, 3300, "203.0.113.5"), is(true));
  }

  @Test
  void internalAddressIsCheckedIfItIsThePostersOwn() {
    when(socket.isConnected()).thenReturn(true);

    assertThat(connectivityCheck.canDoReverseConnect("127.0.0.1", 3300, "127.0.0.1"), is(true));
  }
}
