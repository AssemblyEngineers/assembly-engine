package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Lowers a guarded solid that skips every cell of a large box, in a JVM whose heap is small, so a
/// lowering that keeps something for each cell it skips runs out of heap. The lowering runs in a
/// separate JVM with a fixed heap, so that the outcome does not depend on the test JVM's heap.
class GuardedFillHeapTest {
  // The box holds over four million cells. A position kept for each of them takes several times
  // this heap, and the lowering without them a small part of it.
  private static final String HEAP = "-Xmx128m";

  @TempDir Path logs;

  /// The program of the JVM. It says whether the lowered element skipped a cell.
  static final class Lay {
    private Lay() {}

    public static void main(String[] arguments) {
      var body = new Role(new RoleName("fills:body"), SpatialClass.BODY, Scope.UNSCOPED);
      Part part = Part.of(body, "a", new BlockState("minecraft:dirt", Map.of()));
      var box = new Box(new Position(0, 0, 0), new Position(255, 63, 255));
      Form guard = new Form.GuardedSolid(box, part, List.of("minecraft:air"));
      var roles = new TreeMap<>(Map.of(body.name().text(), body));
      var kind =
          new Registration(
              "fill",
              "fixture.fills",
              List.of(),
              List.of(),
              List.of(),
              new Lowers.Forms(_ -> List.of(guard)),
              roles);

      var chunks = new ArrayList<SnapshotChunk>();
      for (int z = 0; z < 16; z++) {
        for (int x = 0; x < 16; x++) {
          chunks.add(
              new SnapshotChunk.Ok(
                  new ChunkPos(x, z),
                  List.of(PlanData.STONE),
                  List.of(new SnapshotChunk.Run(0, 256 * 64))));
        }
      }
      var snapshot =
          new StoredSnapshot(
              "minecraft:overworld", 0, 0, 64, new Snapshot.Area(0, 0, 16, 16), chunks);
      var element =
          new Site.Extension(
              "fill",
              new Place.Position("fill.ae", 1, 7),
              "fixture.fills",
              "fill",
              Map.of(),
              Map.of());
      var site =
          new Site(
              "minecraft:overworld",
              box,
              List.of(),
              List.of(element),
              List.of(),
              List.of(),
              Map.of());

      var inputs =
          new Lowering.Inputs(site, snapshot, PlanData.registry(), Map.of(), Map.of(), Map.of());
      Lowered lowered = Lowering.lower(List.of(kind), inputs).getFirst();

      System.out.println(
          lowered instanceof Lowered.Composed composed
              ? "skipped " + composed.guardedFill().skipped()
              : "refused");
    }
  }

  @Test
  void aGuardThatSkipsMillionsOfCellsKeepsNoneOfThem() throws IOException, InterruptedException {
    Path output = logs.resolve("output.txt");
    Path errors = logs.resolve("errors.txt");
    var command =
        List.of(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            HEAP,
            "-XX:+UseG1GC",
            "-cp",
            System.getProperty("java.class.path"),
            Lay.class.getName());

    Process process =
        new ProcessBuilder(command)
            .redirectOutput(output.toFile())
            .redirectError(errors.toFile())
            .start();
    if (!process.waitFor(2, TimeUnit.MINUTES)) {
      process.destroyForcibly().waitFor();
      fail("the JVM did not end: " + Files.readString(errors, StandardCharsets.UTF_8));
    }

    assertEquals(0, process.exitValue(), Files.readString(errors, StandardCharsets.UTF_8));
    assertEquals("skipped true", Files.readString(output, StandardCharsets.UTF_8).strip());
  }
}
