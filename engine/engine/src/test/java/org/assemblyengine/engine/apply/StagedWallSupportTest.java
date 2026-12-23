package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.NO_STATES;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.described;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplySnapshots.AIR;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.layered;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.assemblyengine.engine.apply.RollbackReplies.info;
import static org.assemblyengine.engine.apply.ShapingGame.wall;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.Consumer;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.TransactionRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/// Pins what an apply reads before a request of cells whose post the game has set otherwise than
/// planned: the supports an earlier stage wrote, and the cells a plan confirms. The stages are a run
/// of walls and then a torch on its middle, whose post the run's last wall lowers until the torch
/// stands on it.
class StagedWallSupportTest {
  private static final Position MIDDLE = new Position(2, 0, 9);
  private static final Position TORCH = new Position(2, 1, 9);
  private static final String WALL_BLOCK = "minecraft:cobblestone_wall";
  private static final String RUN_AND_TORCH =
      """
      cells under_torch {
        box = {
          min = [1, 0, 9]
          max = [3, 0, 9]
        }
        block = "minecraft:cobblestone_wall"
      }
      cells torch {
        box = {
          min = [2, 1, 9]
          max = [2, 1, 9]
        }
        block = "minecraft:torch"
      }
      """;
  private static final String KEPT_WALL =
      """
      cells kept {
        box = {
          min = [2, 0, 9]
          max = [2, 0, 9]
        }
        block = "minecraft:cobblestone_wall"
        adopt = in_place
      }
      cells floor {
        box = {
          min = [5, 0, 9]
          max = [5, 0, 9]
        }
        block = "minecraft:stone"
      }
      """;

  @TempDir Path site;
  private ApplyFiles files;
  private ApplyPlans plans;

  @BeforeEach
  void lockThePack() throws IOException {
    new RollbackSite(site).lockVanilla();
    files = new ApplyFiles(site);
    files.write("site.ae", ApplyPlans.SITE);
    plans = new ApplyPlans(files);
  }

  private static Map<String, Registry.Family> blocks() {
    var standing = List.of(new Registry.Rule(Registry.Direction.DOWN, Map.of()));
    var torch =
        family(NO_STATES, new Registry.Traits(false, standing, List.of(), List.of(), false, false));

    // A wall alone and dry, its post up, as the game places one.
    var sides = List.of("none", "low", "tall");
    var either = List.of("true", "false");
    var walls =
        new Registry.States(
            Map.of(
                "east", sides,
                "north", sides,
                "south", sides,
                "up", either,
                "waterlogged", either,
                "west", sides),
            Map.of(
                "east", "none",
                "north", "none",
                "south", "none",
                "up", "true",
                "waterlogged", "false",
                "west", "none"));

    return Map.of(WALL_BLOCK, family(walls), "minecraft:torch", torch);
  }

  private static Snapshot air() {
    return snapshotOf(new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), AIR)));
  }

  private static Snapshot holding(Map<Position, Content> cells) {
    var image = new WorldImage(air());
    cells.forEach(image::set);

    return image.snapshot(1728100);
  }

  private String planTheRunAndItsTorch() throws IOException {
    files.write("walls.ae", RUN_AND_TORCH);
    plans.stage = OptionalInt.of(3);
    String planId = plans.publish(air(), blocks());

    var plan = files.readPlan(planId);
    assertEquals(3, plan.stageUnits(0).size());
    assertEquals(1, plan.stageUnits(1).size());

    return planId;
  }

  // A sandbox of the protocol whose game writes each request it is sent, after which the test
  // changes what it likes, and whose snapshots show what the game then holds.
  private void play(
      ScriptedMod sandbox,
      ShapingGame game,
      String planId,
      String protocol,
      Consumer<ShapingGame> then)
      throws IOException {
    new RollbackSite(site).servers(sandbox, RollbackSite.Sandbox.YES);
    sandbox
        .on("GET /v1/info", info(1, protocol))
        .on("GET /v1/registry", answer(plans.registry))
        .on("GET /v1/snapshot", answer(holding(game.world())))
        .on(
            "POST /v1/transactions",
            ApplyReplies.state(planId + ":" + id(1), 3, 202, 3, new Progress.Done(1728101)),
            ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728102)));
    runsEveryRequest(sandbox, game, then);
  }

  // The action a scripted mod runs before an answer runs once, so it sets itself again.
  private static void runsEveryRequest(
      ScriptedMod sandbox, ShapingGame game, Consumer<ShapingGame> then) {
    sandbox.before(
        "POST /v1/transactions",
        () -> {
          assertEquals(Optional.empty(), game.run(lastPosted(sandbox)));
          then.accept(game);
          sandbox.on("GET /v1/snapshot", answer(holding(game.world())));
          runsEveryRequest(sandbox, game, then);
        });
  }

  private static TransactionRequest lastPosted(ScriptedMod sandbox) {
    return (TransactionRequest)
        assertInstanceOf(
                Parsed.Accepted.class, TransactionRequest.read(sandbox.posted().getLast()))
            .value();
  }

  private static List<Integer> stages(ApplyOutcome.Staged staged) {
    return staged.sent().stream().map(ApplyOutcome.Sent::stage).toList();
  }

  private ApplyOutcome.Staged applyStaged(String planId) throws IOException {
    return assertInstanceOf(
        ApplyOutcome.Staged.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
  }

  @Test
  void standsATorchOnAWallWhosePostTheRunLowered() throws IOException {
    String planId = planTheRunAndItsTorch();
    var game = new ShapingGame(Map.of());

    try (var sandbox = new ScriptedMod()) {
      play(sandbox, game, planId, Info.PROTOCOL, _ -> {});
      ApplyOutcome.Staged outcome = applyStaged(planId);

      assertEquals(List.of(), described(outcome.findings()));
      assertEquals(List.of(0, 1), stages(outcome));
      assertEquals(wall("cobblestone", true, "east", "west"), game.world().get(MIDDLE));
      assertEquals(new Content.Plain("minecraft:torch", Map.of()), game.world().get(TORCH));
    }
  }

  private static List<Content> replacements() {
    return List.of(AIR, STONE, wall("mossy_cobblestone", false, "east", "west"));
  }

  @ParameterizedTest
  @MethodSource("replacements")
  void stopsATorchWhoseWallWasChangedAndResumesOnceItIsBack(Content replacement)
      throws IOException {
    String planId = planTheRunAndItsTorch();
    var game = new ShapingGame(Map.of());
    var held = new Content[1];
    Consumer<ShapingGame> changeTheWallOnce =
        played -> {
          if (held[0] == null) {
            held[0] = played.world().get(MIDDLE);
            played.place(MIDDLE, replacement);
          }
        };

    try (var sandbox = new ScriptedMod()) {
      play(sandbox, game, planId, Info.PROTOCOL, changeTheWallOnce);
      ApplyOutcome.Staged stopped = applyStaged(planId);

      assertEquals(List.of("AE5002 stage_support_changed"), described(stopped.findings()));
      assertEquals(List.of(0), stages(stopped));

      // The wall as the run left it, with its post lowered.
      assertEquals(wall("cobblestone", false, "east", "west"), held[0]);
      game.place(MIDDLE, held[0]);
      sandbox.on("GET /v1/snapshot", answer(holding(game.world())));
      ApplyOutcome.Staged resumed = applyStaged(planId);

      assertEquals(List.of(), described(resumed.findings()));
      assertEquals(List.of(1), stages(resumed));
    }
  }

  @Test
  void stopsATorchOnALoweredPostOnAModThatTakesNoPredicted() throws IOException {
    String planId = planTheRunAndItsTorch();

    try (var sandbox = new ScriptedMod()) {
      play(sandbox, new ShapingGame(Map.of()), planId, Info.PROTOCOL_WITHOUT_PREDICTED, _ -> {});
      ApplyOutcome.Staged stopped = applyStaged(planId);

      assertEquals(List.of("AE5002 stage_support_changed"), described(stopped.findings()));
      assertEquals(List.of(0), stages(stopped));
    }
  }

  // A plan that adopts a wall with its post up, applied to a world whose post is down.
  private ApplyOutcome applyOverALoweredPost(ScriptedMod sandbox, String protocol)
      throws IOException {
    files.write("walls.ae", KEPT_WALL);
    String planId = plans.publish(holding(Map.of(MIDDLE, wall("cobblestone", true))), blocks());

    var game = new ShapingGame(Map.of(MIDDLE, wall("cobblestone", false)));
    play(sandbox, game, planId, protocol, _ -> {});
    sandbox.on(
        "POST /v1/transactions",
        ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728101)));

    return apply(site, planId, "sandbox", ApplyMode.APPLY);
  }

  @Test
  void confirmsAnAdoptedWallWhosePostAloneDiffers() throws IOException {
    try (var sandbox = new ScriptedMod()) {
      assertInstanceOf(
          ApplyOutcome.Applied.class, applyOverALoweredPost(sandbox, Info.PROTOCOL));
    }
  }

  @Test
  void refusesAnAdoptedWallWhosePostDiffersOnAModThatTakesNoPredicted() throws IOException {
    try (var sandbox = new ScriptedMod()) {
      assertEquals(
          List.of("AE8009 differs"),
          refusal(applyOverALoweredPost(sandbox, Info.PROTOCOL_WITHOUT_PREDICTED)));
    }
  }
}
