package org.assemblyengine.engine.apply;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.engine.plan.ModelHash;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins how the check compares the designs with the applied plan's model hash when the plan lists
/// data files: it reads exactly the files the plan lists, as bytes, and counts one that changed or
/// is gone as changed designs, without a component to say which files the designs name.
class DesignsChangedTest {
  private static final String SITE =
      """
      site hall {
        language = 1
        dimension = "minecraft:overworld"
        bounds = {
          min = [0, 0, 0]
          max = [15, 15, 15]
        }
      }
      """;
  private static final List<String> LISTED = List.of("data/roads/curve.txt");

  @TempDir Path site;

  private void write(String path, String content) throws IOException {
    Files.createDirectories(site.resolve(path).getParent());
    Files.writeString(site.resolve(path), content, StandardCharsets.UTF_8);
  }

  // The plan that the site's designs and the files in `listed` make, as the plan reader gives it.
  private PlanReading.Accepted planOf(List<String> listed) throws Exception {
    String model = ModelHash.read(site, listed).orElseThrow();

    return new PlanReading.Accepted(
        "p-0000000000000000",
        "minecraft:overworld",
        new PlanReading.Origin(model, "sha256:" + "0".repeat(64)),
        false,
        new PlanReading.Cells(List.of(), List.of(), List.of(), Map.of(), Map.of()),
        new PlanReading.Declared(new TreeSet<>(), new TreeMap<>()),
        new PlanReading.Supports(List.of(), List.of()),
        Optional.empty(),
        new PlanReading.Releases(List.of(), 0),
        new PlanReading.PlanMetadata(new TreeMap<>(), listed, List.of()));
  }

  @Test
  void aListedDataFileThatChangedOrIsGoneCountsAsChangedDesigns() throws Exception {
    write("site.ae", SITE);
    write("data/roads/curve.txt", "a\n");

    PlanReading.Accepted plan = planOf(LISTED);

    assertFalse(Verifier.designsChanged(site, plan));

    write("data/roads/curve.txt", "b\n");

    assertTrue(Verifier.designsChanged(site, plan));

    write("data/roads/curve.txt", "a\n");

    assertFalse(Verifier.designsChanged(site, plan));

    Files.delete(site.resolve("data/roads/curve.txt"));

    assertTrue(Verifier.designsChanged(site, plan));
  }

  @Test
  void aDataFileThePlanDoesNotListIsNoChange() throws Exception {
    write("site.ae", SITE);
    write("data/roads/curve.txt", "a\n");

    PlanReading.Accepted plan = planOf(LISTED);

    write("data/spare.txt", "added after the apply\n");
    write("data/roads/other.txt", "so is this\n");

    assertFalse(Verifier.designsChanged(site, plan));
  }

  @Test
  void aPlanThatListsNoDataFileIgnoresTheDataDirectory() throws Exception {
    write("site.ae", SITE);

    PlanReading.Accepted plan = planOf(List.of());

    write("data/spare.txt", "added after the apply\n");

    assertFalse(Verifier.designsChanged(site, plan));
  }
}
