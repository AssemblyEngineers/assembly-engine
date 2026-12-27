package org.assemblyengine.engine.plan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.cells.CellPlanner;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.compose.PlanCell;
import org.assemblyengine.engine.plan.compose.WriteCell;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.engine.plan.core.Reports;
import org.assemblyengine.engine.plan.core.Rules;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.Coordinates;
import org.assemblyengine.world.snapshot.StoredSnapshot;

/// Offline measurement of cell planning and plan serialization for a fixed strip. Compile against
/// the engine's test classes and the packaged modules. Run each distance in its own JVM, with the
/// same heap, recording peak RSS for each process.
public final class FinishedStrip {
  private static final int LENGTH = 4096;
  private static final int WIDTH = 7;
  private static final int Y = 65;
  private static final String BUILD = Fingerprint.of(new byte[0]).text();
  private static final String COMPONENT = "fixture.strip";
  private final Site site;
  private final CellPlanner.SiteInput input;
  private final CellPlanner.Stored stored;
  private final Rules rules;
  private long reads;

  private FinishedStrip(int distance) {
    var strip =
        new Site.Extension(
            "deck", new Place.Position("deck.ae", 1, 7), COMPONENT, "strip", Map.of(), Map.of());
    var bounds = new Box(new Position(0, 64, 0), new Position(LENGTH - 1, 143, 15));
    site = new Site("minecraft:overworld", bounds, List.of(), List.of(strip), List.of(), List.of());
    var cells = new TreeMap<Position, Lowered.SetCell>(Coordinates.BOTTOM_UP);
    var owner = new PlanCell.Owner("deck", new PlanCell.Role("strip:body", "body", false));
    var set =
        new Lowered.SetCell(
            "minecraft:stone",
            Map.of(),
            Optional.of(owner),
            Lowered.Standing.STRUCTURE,
            Optional.empty());
    for (int x = 0; x < LENGTH; x++) {
      for (int z = 0; z < WIDTH; z++) cells.put(new Position(x, Y, z), set);
    }
    input = new CellPlanner.SiteInput(site, List.of(PlanData.composed(strip, cells, false)));
    var chunks = new ArrayList<SnapshotChunk>();
    for (int x = 0; x < LENGTH / 16; x++) chunks.add(PlanData.air(x, 0, 80));
    var snapshot =
        new StoredSnapshot(
            "minecraft:overworld", 0, 64, 80, new Snapshot.Area(0, 0, LENGTH / 16, 1), chunks);
    stored = new CellPlanner.Stored(snapshot, PlanData.registry());
    rules =
        distance == 0
            ? Rules.NONE
            : new Rules(
                List.of(
                    new Rules.Registered(
                        COMPONENT,
                        "strip",
                        "clear",
                        distance,
                        (element, view) -> {
                          for (int x = 0; x < LENGTH; x++) {
                            for (int z = 0; z < WIDTH; z++) {
                              for (int d = 1; d <= distance; d++) {
                                if (!view.block(x, Y + d, z).equals("minecraft:air"))
                                  throw new AssertionError();
                                reads++;
                              }
                            }
                          }
                          return List.of();
                        },
                        List.of(),
                        List.of(),
                        List.of(),
                        true)),
                Map.of());
  }

  private PlanFiles.Built plan() {
    var result =
        CellPlanner.plan(
            input,
            stored,
            FamilyDeclarations.NONE,
            new CellPlanner.Declared(Conditions.NONE, rules, Reports.NONE));
    if (result.cells().size() != LENGTH * WIDTH) throw new AssertionError(result.cells().size());
    var capture = new WriteOrder.Capture(143, ignored -> Optional.of(WriteCell.AIR));
    var order =
        (WriteOrder.Result.Ordered)
            WriteOrder.of(result.cells(), stored.registry(), Set.of(), capture);
    var planning =
        new PlanFiles.Planning(
            order.units(), Optional.empty(), result, Releases.NONE, rules.margin(Conditions.NONE));
    var source =
        new PlanFiles.Source(
            site, List.of(), BUILD, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return CompiledPlan.of(source, planning, BUILD).files();
  }

  public static void main(String[] args) {
    int distance = Integer.parseInt(args[0]);
    var trial = new FinishedStrip(distance);
    for (int run = 0; run < 4; run++) {
      trial.reads = 0;
      long start = System.nanoTime();
      var plan = trial.plan();
      long elapsed = System.nanoTime() - start;
      if (trial.reads != (long) LENGTH * WIDTH * distance) throw new AssertionError(trial.reads);
      var bytes = new java.io.ByteArrayOutputStream();
      plan.files().forEach((path, file) -> bytes.writeBytes(file));
      System.out.println(
          distance
              + " "
              + run
              + " "
              + trial.reads
              + " "
              + elapsed
              + " "
              + plan.planId()
              + " "
              + Fingerprint.of(bytes.toByteArray()).text()
              + " "
              + plan.findings().stream().map(f -> f.code().text()).toList());
    }
  }
}
