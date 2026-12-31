package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.WorldLayout;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.index.IndexFiles;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.directory.PlanPaths;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.store.NameMatch;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks world publication and the read-only projection of a byte-identical imported plan.
class WorldPlanTest {
  private static final Position AT = new Position(0, 0, 0);
  private static final String SNAPSHOT = "sha256:" + "a".repeat(64);
  private static final String PROTECTIONS = "{\"protections\":[],\"site\":\"sample\"}";

  @TempDir Path root;

  @BeforeEach
  void create() throws IOException {
    Files.createDirectories(root.resolve("part"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world sample { format = 2 language = 1 }");
    Files.writeString(
        root.resolve("part/assembly.ae"),
        "assembly part { dimension = \"minecraft:overworld\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"sample\"}");
  }

  /// A primary owner, a co-owner and a release exercise the three identity paths independently.
  private static PlanFiles.Built plan(PlanFiles.Source source) {
    var owner = new PlanCell.Owner("first", PlanCell.Role.BASE);
    var cell =
        new WriteCell(AT, PlanData.AIR, PlanData.STONE, Optional.of(owner), List.of("second"));
    var planned =
        new CellPlanner.Planned(
            List.of(cell),
            List.of(),
            List.of(),
            List.of(),
            Collections.emptySortedMap(),
            List.of());
    var planning =
        new PlanFiles.Planning(
            List.of(List.of(cell)),
            Optional.empty(),
            planned,
            new Releases(List.of("removed"), 1),
            OptionalInt.empty());
    return CompiledPlan.of(source, planning, "sha256:" + "b".repeat(64)).files();
  }

  private static PlanFiles.Source source(@Nullable WorldLayout layout) {
    var site =
        PlanData.site(
            PlanData.element("first", "minecraft:stone", AT, AT),
            PlanData.element("second", "minecraft:stone", AT, AT));
    return new PlanFiles.Source(layout, site, List.of(), SNAPSHOT, PlanData.registry().toBytes());
  }

  private static void owners(PlanReading.Accepted plan) {
    assertEquals(List.of("part.first", "part.second"), List.copyOf(plan.declared().elements()));
    var position = plan.cells().units().getFirst().getFirst().at();
    assertEquals(
        "part.first", Objects.requireNonNull(plan.cells().owners().get(position)).element());
    assertEquals(List.of("part.second"), plan.cells().coOwners().get(position));
    assertEquals(List.of("part.removed"), plan.releases().names());
  }

  @Test
  void publicationUsesTheWorldStoreAndChecksBothIdentities() throws IOException {
    var layout = WorldLayout.open(root);
    var plan = plan(source(layout));
    try (var _ = IndexFiles.lock(layout)) {
      var published =
          new PlanPublisher(layout).publish(plan, PROTECTIONS.getBytes(StandardCharsets.UTF_8));
      assertEquals(".ae-world/plans/" + plan.planId(), published.path());
    }
    assertFalse(Files.exists(root.resolve(".ae")));
    assertEquals(
        "sample",
        ((Reading.Accepted<ProtectionsFile.Content>) ProtectionsFile.read(layout)).value().site());
    owners(checked(layout, plan.planId()));
    assertTrue(PlanReader.read(root, plan.planId()) instanceof Reading.Refused<?>);
    Files.writeString(root.resolve("world.ae"), "world other { format = 2 language = 1 }");
    Files.writeString(
        root.resolve(".ae-world/format.json"),
        "{\"features\":[],\"format\":2,\"world\":\"other\"}");
    var other = WorldLayout.open(root);
    assertTrue(PlanReader.read(other, plan.planId()) instanceof Reading.Refused<?>);
    assertTrue(ProtectionsFile.read(other) instanceof Reading.Refused<?>);
  }

  @Test
  void importedPlanKeepsItsBytesAndCompetesForTheSamePrefix() throws IOException {
    var old = plan(source(null));
    byte[] manifest = Objects.requireNonNull(old.files().get(PlanPaths.MANIFEST));
    String id = old.planId();
    String declaration =
        "{\"features\":[],\"format\":2,\"legacy\":{\"acceptances\":0,\"archive\":\""
            + SNAPSHOT
            + "\",\"assembly\":\"part\",\"manifest\":null,\"plans\":{\""
            + id
            + "\":\""
            + Fingerprint.of(manifest).text()
            + "\"},\"receipts\":0},\"world\":\"sample\"}";
    Files.writeString(root.resolve(".ae-world/format.json"), declaration);
    var layout = WorldLayout.open(root);
    Path directory = root.resolve(PlanPaths.source(layout, id));
    for (var file : old.files().entrySet()) {
      Path target = directory.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
    owners(checked(layout, id));
    assertArrayEquals(manifest, Files.readAllBytes(directory.resolve(PlanPaths.MANIFEST)));
    var prefix = new DigestPrefix(id.substring(2));
    assertEquals(new NameMatch.One(id), PlanReader.find(layout, prefix));
    Files.createDirectories(root.resolve(PlanPaths.directory(layout, id)));
    assertEquals(new NameMatch.Several(), PlanReader.find(layout, prefix));
    assertTrue(PlanReader.read(layout, id) instanceof Reading.Refused<?>);
  }

  private static PlanReading.Accepted checked(WorldLayout layout, String id) throws IOException {
    return switch (PlanReader.read(layout, id)) {
      case Reading.Accepted<PlanReading.Accepted>(var plan) -> plan;
      case Reading.Refused<PlanReading.Accepted>(var refusal) -> throw new AssertionError(refusal);
    };
  }
}
