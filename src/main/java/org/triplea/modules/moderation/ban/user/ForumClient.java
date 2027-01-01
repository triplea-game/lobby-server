package org.triplea.modules.moderation.ban.user;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import lombok.RequiredArgsConstructor;

/** Writes to a NodeBB forum, see https://docs.nodebb.org/api/write. */
@RequiredArgsConstructor
class ForumClient {
  private static final Gson GSON = new Gson();
  private static final Duration TIMEOUT = Duration.ofSeconds(20);

  private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
  private final URI forumUri;
  private final String token;

  /** Returns the id of the new topic, or zero if the forum holds it back for approval. */
  int createTopic(final int categoryId, final String title, final String content)
      throws IOException, InterruptedException {
    final HttpResponse<String> response =
        post("/api/v3/topics", Map.of("cid", categoryId, "title", title, "content", content));
    // 202 if the topic waits for approval
    if (response.statusCode() != 200 && response.statusCode() != 202) {
      throw new IOException("Forum answered with status " + response.statusCode());
    }
    final JsonObject topic =
        GSON.fromJson(response.body(), JsonObject.class).getAsJsonObject("response");
    return topic.has("tid") ? topic.get("tid").getAsInt() : 0;
  }

  /** Returns false if the forum refuses replies to the topic, EG: because it was deleted. */
  boolean reply(final int topicId, final String content) throws IOException, InterruptedException {
    final int status = post("/api/v3/topics/" + topicId, Map.of("content", content)).statusCode();
    if (status != 200 && status / 100 != 4) {
      throw new IOException("Forum answered with status " + status);
    }
    return status == 200;
  }

  private HttpResponse<String> post(final String path, final Map<String, Object> body)
      throws IOException, InterruptedException {
    return httpClient.send(
        HttpRequest.newBuilder(forumUri.resolve(path))
            .timeout(TIMEOUT)
            .header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }
}
