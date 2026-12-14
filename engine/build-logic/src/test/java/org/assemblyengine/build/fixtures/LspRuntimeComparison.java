package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.build.reference.ReferenceJson;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// Compares complete JSON messages without depending on member serialization order.
final class LspRuntimeComparison {
  private static final ObjectMapper JSON = new ObjectMapper();

  private LspRuntimeComparison() {}

  /// Matches response IDs independently while preserving the order of notifications.
  static void requireTurn(List<String> expected, List<String> actual) throws IOException {
    Messages wanted = partition(expected);
    Messages received = partition(actual);
    if (!wanted.responses().keySet().equals(received.responses().keySet())
        || wanted.notifications().size() != received.notifications().size()) {
      throw new IOException(
          "unexpected or missing response IDs or notifications; expected "
              + expected
              + ", got "
              + actual);
    }
    for (var entry : wanted.responses().entrySet()) {
      requireEqual(entry.getValue(), received.responses().get(entry.getKey()));
    }
    for (int i = 0; i < wanted.notifications().size(); i++) {
      requireEqual(wanted.notifications().get(i), received.notifications().get(i));
    }
  }

  /// Separates uniquely identified replies from ordered notifications.
  private static Messages partition(List<String> messages) throws IOException {
    Map<JsonNode, String> responses = new LinkedHashMap<>();
    var notifications = new ArrayList<String>();
    for (String message : messages) {
      canonical(message);
      JsonNode json = JSON.readTree(message);
      if (!json.isObject()) {
        throw new IOException("server message is not an object");
      }
      if (json.has("id")) {
        if (responses.putIfAbsent(json.path("id"), message) != null) {
          throw new IOException("duplicate response ID " + json.path("id"));
        }
      } else {
        notifications.add(message);
      }
    }
    return new Messages(Collections.unmodifiableMap(responses), List.copyOf(notifications));
  }

  /// The response and notification streams in one turn.
  private record Messages(Map<JsonNode, String> responses, List<String> notifications) {}

  /// Requires the actual message to have the same complete JSON value as the expected message.
  static void requireEqual(String expected, String actual) throws IOException {
    if (!Arrays.equals(canonical(expected), canonical(actual))) {
      throw new IOException("message differs; expected " + expected + ", got " + actual);
    }
  }

  private static byte[] canonical(String message) throws IOException {
    try {
      return ReferenceJson.write(ReferenceJson.parse(message.getBytes(StandardCharsets.UTF_8)));
    } catch (ReferenceJson.Refused failure) {
      throw new IOException("invalid JSON message", failure);
    }
  }
}
