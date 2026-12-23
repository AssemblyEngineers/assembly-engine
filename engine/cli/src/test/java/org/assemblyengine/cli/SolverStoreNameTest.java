package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/// Checks the form of the component id that names a store's directory.
class SolverStoreNameTest {
  @Test
  void anIdIsNamesJoinedByDots() {
    Pattern reference = Pattern.compile("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*");
    var texts = new ArrayList<>(List.of(""));
    for (int at = 0; texts.get(at).length() < 7; at++) {
      for (String piece : List.of("a", "1", "_", ".", "A")) {
        texts.add(texts.get(at) + piece);
      }
    }

    for (String text : texts) {
      assertEquals(
          reference.matcher(text).matches(), SolverStore.COMPONENT.matcher(text).matches(), text);
    }
  }

  @Test
  void anIdOfManyPartsIsMatchedOnASmallStack() throws Exception {
    String id = "a" + ".a".repeat(100_000);

    assertTrue(matchesOnSmallStack(id));
    assertFalse(matchesOnSmallStack(id + ".A"));
  }

  private static boolean matchesOnSmallStack(String text) throws Exception {
    var match = new FutureTask<>(() -> SolverStore.COMPONENT.matcher(text).matches());
    var thread = new Thread(null, match, "small-stack", 256 * 1024);
    thread.start();
    thread.join();
    return match.get();
  }
}
