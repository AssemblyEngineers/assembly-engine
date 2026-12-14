package org.assemblyengine.serve;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;

/// Drives the destination queue with symbolic gesture labels while retaining real barrier rules.
public final class ToolQueueFixture {
  private ToolQueueFixture() {}

  /// Returns the labels the worker actually receives after unsent moves coalesce.
  public static List<String> queued(List<String> steps) {
    var queue = new DestinationQueue();
    long id = 1;
    for (String step : steps) {
      var params =
          new JsonObject(
              Map.of(
                  "session",
                  new JsonString("1"),
                  "handle",
                  new JsonString("shape"),
                  "index",
                  new JsonInteger(0)));
      byte[] label = step.getBytes(StandardCharsets.UTF_8);
      if (step.startsWith("move:")) {
        queue.add(
            Relayed.notification(
                label, new ClientProtocol.Notification("ae/tool/move", Optional.of(params))));
      } else {
        queue.add(
            Relayed.request(
                label,
                new ClientProtocol.Request(
                    new JsonInteger(id++), "ae/tool/" + step, Optional.of(params))));
      }
    }
    return queue.drain().stream()
        .map(entry -> {
          var message = (Outbound.Message) entry.outbound();
          return new String(message.body(), StandardCharsets.UTF_8);
        })
        .toList();
  }
}
