package org.triplea.modules.chat.event.processing;

import com.google.common.base.Ascii;
import java.util.function.Consumer;
import lombok.AllArgsConstructor;
import org.triplea.domain.data.UserName;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.PlayerStatusUpdateReceivedMessage;
import org.triplea.http.client.lobby.web.socket.messages.envelopes.chat.PlayerStatusUpdateSentMessage;
import org.triplea.modules.chat.ChatterSession;
import org.triplea.modules.chat.Chatters;
import org.triplea.web.socket.WebSocketMessageContext;

@AllArgsConstructor
public class StatusUpdateListener
    implements Consumer<WebSocketMessageContext<PlayerStatusUpdateSentMessage>> {

  /** Well above the 25 characters that game clients show. */
  private static final int MAX_STATUS_LENGTH = 240;

  private final Chatters chatters;

  @Override
  public void accept(final WebSocketMessageContext<PlayerStatusUpdateSentMessage> messageContext) {
    chatters
        .lookupPlayerBySession(messageContext.getSenderSession())
        .map(ChatterSession::getChatParticipant)
        .ifPresent(
            chatParticipant -> {
              final String status =
                  Ascii.truncate(messageContext.getMessage().getStatus(), MAX_STATUS_LENGTH, "");
              chatters.updateStatus(UserName.of(chatParticipant.getUserName()), status);
              messageContext.broadcastMessage(
                  new PlayerStatusUpdateReceivedMessage(chatParticipant.getUserName(), status));
            });
  }
}
