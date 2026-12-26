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
    final JsonObject response =
        post("/api/v3/topics", Map.of("cid", categoryId, "title", title, "content", content));
    return response.has("tid") ? response.get("tid").getAsInt() : 0;
  }

  void reply(final int topicId, final String content) throws IOException, InterruptedException {
    post("/api/v3/topics/" + topicId, Map.of("content", content));
  }

  private JsonObject post(final String path, final Map<String, Object> body)
      throws IOException, InterruptedException {
    final HttpResponse<String> response =
        httpClient.send(
            HttpRequest.newBuilder(forumUri.resolve(path))
                .timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    if (response.statusCode() != 200) {
      throw new IOException("Forum answered with status " + response.statusCode());
    }
    return GSON.fromJson(response.body(), JsonObject.class).getAsJsonObject("response");
  }
}
