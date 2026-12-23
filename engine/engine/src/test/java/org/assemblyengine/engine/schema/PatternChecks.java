package org.assemblyengine.engine.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// Compares a form with the expression it has to agree with over generated texts, and matches long
/// texts on a stack too small for a matcher that recurses once for each part.
public final class PatternChecks {
  private static final long SMALL_STACK = 256 * 1024;

  private PatternChecks() {}

  /// Every text of at most `length` of the pieces, the empty one among them, each piece as often as
  /// it fits.
  public static List<String> texts(int length, String... pieces) {
    var all = new ArrayList<String>();
    all.add("");
    int from = 0;
    for (int i = 0; i < length; i++) {
      int to = all.size();
      for (int at = from; at < to; at++) {
        for (String piece : pieces) {
          all.add(all.get(at) + piece);
        }
      }
      from = to;
    }
    return all;
  }

  /// Checks that the two accept the same texts and give the same text for each group listed. The
  /// texts must hold some that are accepted and some that are not.
  public static void assertAgree(
      String reference, Pattern form, List<String> texts, int... groups) {
    Pattern expected = Pattern.compile(reference);
    int accepted = 0;
    for (String text : texts) {
      Matcher want = expected.matcher(text);
      Matcher got = form.matcher(text);
      boolean matches = want.matches();
      assertEquals(matches, got.matches(), text);
      if (!matches) continue;
      accepted++;
      for (int group : groups) {
        assertEquals(want.group(group), got.group(group), text);
      }
    }
    assertTrue(accepted > 0 && accepted < texts.size(), "texts of both kinds");
  }

  /// Whether the form accepts the text, matched on a thread with a small stack.
  public static boolean matches(Pattern form, String text)
      throws InterruptedException, ExecutionException {
    return onSmallStack(() -> form.matcher(text).matches());
  }

  /// The value of the work, done on a thread with a small stack.
  public static <T> T onSmallStack(Supplier<T> work)
      throws InterruptedException, ExecutionException {
    var task = new FutureTask<T>(work::get);
    var thread = new Thread(null, task, "small-stack", SMALL_STACK);
    thread.start();
    thread.join();
    return task.get();
  }
}
