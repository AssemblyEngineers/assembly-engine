package org.assemblyengine.engine.kit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/// Checks what a fixture is too small to show: that the time a kit takes to read does not grow with
/// the square of its size.
class KitReaderTest {
  private static final int PARTS = 100_000;
  // Far above what one pass takes on a loaded machine, and far below what walking every part's
  // chain to its end takes at this size.
  private static final int SECONDS = 60;
  private static final String HEADER = "kit k {\n  version = 1\n  roles = {}\n  legend = {}\n}\n";

  @Test
  void rejectsNestedBlocksInKitEntriesAndTheirRecords() {
    var kit =
        new StringBuilder(
            "kit k { version = 1 roles = {} legend = { pulse echo {} } pulse low {} }");
    var refused = assertInstanceOf(Outcome.Refused.class, read(kit));
    var findings = refused.findings();
    assertEquals(2, findings.size(), findings.toString());
    for (int index = 0; index < findings.size(); index++) {
      var finding = assertInstanceOf(Finding.Named.class, findings.get(index));
      int column = kit.indexOf("pulse", index == 0 ? 0 : kit.indexOf("pulse") + 1) + 1;
      assertEquals(Cause.UNKNOWN, finding.cause());
      assertEquals(new Place.Position("kit.aekit", 1, column), finding.place());
    }
  }

  @Test
  @Timeout(
      value = SECONDS,
      unit = TimeUnit.SECONDS,
      threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void aLongChainOfPartsIsReadInOnePass() {
    var kit = new StringBuilder(HEADER);
    for (int i = 0; i < PARTS - 1; i++) {
      part(kit, "p" + i, "p" + (i + 1));
    }
    kit.append("part p").append(PARTS - 1).append(" {\n  cells = []\n}\n");

    var read = assertInstanceOf(Outcome.Done.class, read(kit));

    assertEquals(PARTS, ((Kit) read.value()).parts().size());
  }

  @Test
  @Timeout(
      value = SECONDS,
      unit = TimeUnit.SECONDS,
      threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void aLongRingOfPartsHasOneFindingForEachPartOnIt() {
    var kit = new StringBuilder(HEADER);
    // A part that leads in from ahead of the ring is followed round it and is not on it.
    part(kit, "lead", "p0");
    for (int i = 0; i < PARTS; i++) {
      part(kit, "p" + i, "p" + ((i + 1) % PARTS));
    }

    var refused = assertInstanceOf(Outcome.Refused.class, read(kit));

    List<?> findings = refused.findings();
    assertEquals(PARTS, findings.size());
    assertTrue(
        findings.stream()
            .map(Finding.Named.class::cast)
            .allMatch(f -> f.cause() == Cause.ELSE_LOOP && !f.name().equals("lead")));
  }

  private static void part(StringBuilder kit, String name, String fallback) {
    kit.append("part ")
        .append(name)
        .append(" {\n  cells = []\n  else = ")
        .append(fallback)
        .append("\n}\n");
  }

  private static Outcome<Kit> read(StringBuilder kit) {
    return KitReader.read("kit.aekit", kit.toString().getBytes(StandardCharsets.UTF_8), null, null);
  }
}
