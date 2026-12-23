package org.assemblyengine.serve;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/// Pins which unsent preview of a tool session a newer one takes the place of.
class CoalescingTest {
  /// Puts a session's preview in the queue under its own key, as the router does.
  private static void preview(ClientQueue queue, String label, String lines) {
    String body =
        "{\"method\":\"ae/tool/preview\",\"params\":{\"session\":\"1\",\"label\":\""
            + label
            + "\""
            + lines
            + "}}";
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    var notice = (Messages.Notice) Messages.sent(bytes).orElseThrow();
    queue.replace(label.getBytes(StandardCharsets.UTF_8), Coalescing.key(notice).orElseThrow());
  }

  private static List<String> waiting(ClientQueue queue) {
    return queue.waiting().stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList();
  }

  @Test
  void aPreviewWithLinesIsReplacedOnlyByANewerOneWithLines() {
    var queue = new ClientQueue();

    preview(queue, "first", ",\"lines\":[]");
    preview(queue, "second", "");
    preview(queue, "third", "");
    assertEquals(List.of("first", "third"), waiting(queue));

    preview(queue, "fourth", ",\"lines\":[]");
    assertEquals(List.of("third", "fourth"), waiting(queue));
  }
}
