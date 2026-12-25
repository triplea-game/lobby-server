package org.triplea.web.socket;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.google.gson.Gson;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import jakarta.websocket.CloseReason;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lombok.Value;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.triplea.http.client.web.socket.MessageEnvelope;
import org.triplea.http.client.web.socket.WebsocketPaths;
import org.triplea.http.client.web.socket.messages.MessageType;
import org.triplea.http.client.web.socket.messages.WebSocketMessage;
import org.triplea.server.qualifier.PlayerConnections;

@QuarkusTest
class ClientAddressIntegrationTest {
  /** Enough that, if connections shared an address, some would always collide. */
  private static final int CONNECTION_COUNT = 1000;

  @TestHTTPResource(WebsocketPaths.PLAYER_CONNECTIONS)
  URI httpUri;

  @Inject @PlayerConnections WebSocketMessagingBus messagingBus;

  private final HttpClient httpClient = HttpClient.newHttpClient();

  /** Sent by each client to tell the server side of the test which address it connected with. */
  @Value
  private static class SentFrom implements WebSocketMessage {
    static final MessageType<SentFrom> TYPE = MessageType.of(SentFrom.class);

    String address;

    @Override
    public MessageEnvelope toEnvelope() {
      return MessageEnvelope.packageMessage(TYPE, this);
    }
  }

  @Test
  @DisplayName("Clients connecting at the same time each keep their own address")
  void simultaneousConnections() {
    final Map<String, String> actualAddressBySentFrom = new ConcurrentHashMap<>();
    messagingBus.addMessageListener(
        SentFrom.TYPE,
        context ->
            actualAddressBySentFrom.put(
                context.getMessage().getAddress(),
                context.getSenderSession().getRemoteAddress().getHostAddress()));
    final List<String> addresses =
        IntStream.range(0, CONNECTION_COUNT)
            .mapToObj(i -> "10.0." + i / 250 + "." + (1 + i % 250))
            .toList();

    final List<CompletableFuture<WebSocket>> connections =
        addresses.stream().map(this::connectAndSendAddress).toList();
    connections.forEach(CompletableFuture::join);
    Awaitility.await()
        .atMost(Duration.ofSeconds(20))
        .until(actualAddressBySentFrom::size, is(CONNECTION_COUNT));
    connections.forEach(connection -> connection.join().abort());

    assertThat(
        actualAddressBySentFrom,
        is(addresses.stream().collect(Collectors.toMap(Function.identity(), Function.identity()))));
  }

  private CompletableFuture<WebSocket> connectAndSendAddress(final String address) {
    return httpClient
        .newWebSocketBuilder()
        .header("X-Forwarded-For", address)
        .buildAsync(websocketUri(), new WebSocket.Listener() {})
        .thenCompose(
            webSocket ->
                webSocket.sendText(new Gson().toJson(new SentFrom(address).toEnvelope()), true));
  }

  @Test
  @DisplayName("A client without an address is refused, even right after a client that has one")
  void connectionWithoutAddress() {
    httpClient
        .newWebSocketBuilder()
        .header("X-Forwarded-For", "10.1.0.1")
        .buildAsync(websocketUri(), new WebSocket.Listener() {})
        .join()
        .abort();

    final CompletableFuture<Integer> closeCode = new CompletableFuture<>();
    httpClient
        .newWebSocketBuilder()
        .buildAsync(
            websocketUri(),
            new WebSocket.Listener() {
              @Override
              public CompletionStage<?> onClose(
                  final WebSocket webSocket, final int statusCode, final String reason) {
                closeCode.complete(statusCode);
                return null;
              }
            })
        .join();

    assertThat(
        closeCode.orTimeout(5, TimeUnit.SECONDS).join(),
        is(CloseReason.CloseCodes.UNEXPECTED_CONDITION.getCode()));
  }

  private URI websocketUri() {
    return URI.create(httpUri.toString().replaceFirst("^http", "ws"));
  }
}
