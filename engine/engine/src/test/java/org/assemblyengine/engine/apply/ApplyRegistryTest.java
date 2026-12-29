package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.NO_STATES;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.sync.protocol.RegistryFixtures.blockEntity;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.assemblyengine.sync.protocol.RegistryFixtures.plain;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins registry request order and the block families required by a plan's cells.
class ApplyRegistryTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);

    planId = plans.plan("minecraft:stone");
  }

  @Test
  void asksTheSandboxForItsRegistryOnceAfterItsInfoAndBeforeTheSubmission() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      assertInstanceOf(
          ApplyOutcome.Applied.class,
          servers.applyAgainst(plans.registry, planId, sandbox, live, plans.registry));

      // Once, to the target only, after step 2 and before anything is written, the
      // protection list of step 8 included.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests());
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of(List.of("0.4.0")), live.protocols());
      assertEquals(List.of(List.of("0.4.0"), List.of(), List.of(), List.of()), sandbox.protocols());
    }
  }

  @Test
  void refusesAPlanWhoseBlockTheSandboxGivesOtherStatesAndNamesTheBlockAtThePlan()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      var axis = new Registry.States(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y"));

      ApplyOutcome outcome =
          servers.applyAgainst(
              plans.registry,
              planId,
              sandbox,
              live,
              plans.registering("minecraft:stone", family(axis)));

      assertEquals(List.of("AE8004 differs"), refusal(outcome));
      Finding finding = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().getFirst();
      assertEquals(
          "The block minecraft:stone is not registered on the server as the plan was compiled"
              + " against: differs.",
          finding.message());
      assertEquals(
          new org.assemblyengine.engine.core.Place.WholeFile(".ae/plans/" + planId),
          finding.place());
    }
  }

  @Test
  void refusesAPlanWhoseBlockTheSandboxGivesOtherTraits() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      assertEquals(
          List.of("AE8004 differs"),
          refusal(
              servers.applyAgainst(
                  plans.registry,
                  planId,
                  sandbox,
                  live,
                  plans.registering("minecraft:stone", family(NO_STATES, blockEntity())))));
    }
  }

  @Test
  void refusesAPlanWhoseBlockTheSandboxDoesNotRegister() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // For a block that a cell's `to` names.
      assertEquals(
          List.of("AE8004 unlisted_block"),
          refusal(
              servers.applyAgainst(
                  plans.registry, planId, sandbox, live, plans.without("minecraft:stone"))));
    }
  }

  @Test
  void refusesAPlanWhoseRegistryDumpGivesABlockOfItsCellsNoFamily() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // Each cell's `from` is dirt, which the plan's `registry.json` does not list and the
      // sandbox does.
      planId = plans.publish("minecraft:dirt");

      ApplyOutcome outcome =
          servers.applyAgainst(
              plans.registry,
              planId,
              sandbox,
              live,
              plans.registering("minecraft:dirt", family(NO_STATES)));

      assertEquals(List.of("AE8004 unlisted_block"), refusal(outcome));
      assertEquals(
          List.of("minecraft:dirt"),
          assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .toList());
    }
  }

  @Test
  void namesEachChangedBlockOnceInTheCodePointOrderOfTheBlockIds() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // `minecraft:air` is a cell's `from` and `minecraft:stone` its `to`; both changed.
      var dump = plans.without("minecraft:air");
      var blocks = new TreeMap<>(dump.blocks());
      blocks.put("minecraft:stone", family(NO_STATES, blockEntity()));

      ApplyOutcome outcome =
          servers.applyAgainst(
              plans.registry,
              planId,
              sandbox,
              live,
              new Registry(dump.game(), dump.mods(), blocks));

      assertEquals(List.of("AE8004 unlisted_block", "AE8004 differs"), refusal(outcome));
      assertEquals(
          List.of("minecraft:air", "minecraft:stone"),
          assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
              .map(finding -> ((Finding.Named) finding).name())
              .toList());
    }
  }

  @Test
  void appliesAPlanOverAnotherGameOtherModsAndOtherFamiliesOfBlocksItDoesNotName()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // The chest is no block of the stone floor's plan, and the stone's mod differs.
      var blocks = new TreeMap<>(plans.registry.blocks());
      blocks.put("minecraft:chest", family(NO_STATES));
      blocks.put("minecraft:dirt", family(NO_STATES));
      blocks.put("minecraft:stone", new Registry.Family("other", NO_STATES, plain()));
      var dump = new Registry("1.21.1", Map.of("minecraft", "1.21.1", "other", "2.0.0"), blocks);

      assertInstanceOf(
          ApplyOutcome.Applied.class,
          servers.applyAgainst(plans.registry, planId, sandbox, live, dump));
    }
  }

  @Test
  void refusesWhenTheSandboxRefusesItsRegistryOrAnswersWithSomethingElse() throws IOException {
    // Each with nothing sent or written after the registry.
    var answers =
        Map.of(
            "AE6001 fault",
            refusal(500, RefusalCode.FAULT, "A block declares a property with no values."),
            "AE6005 invalid_members",
            new Reply(200, "{}"),
            "AE6005 unexpected_status",
            refusal(404, RefusalCode.TRANSACTION_UNKNOWN, "No transaction has this id."),
            "AE6001 unauthorized",
            refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));

    for (var expected : new TreeMap<>(answers).entrySet()) {
      try (var sandbox = new ScriptedMod();
          var live = new ScriptedMod()) {
        servers.agreeing(
            plans.registry,
            sandbox,
            live,
            state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
        sandbox.on("GET /v1/registry", expected.getValue());

        assertEquals(
            List.of(expected.getKey()),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            expected.getKey());

        assertEquals(
            List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
            sandbox.requests());
        assertFalse(Files.exists(site.resolve("receipts")));
      }
    }
  }
}
