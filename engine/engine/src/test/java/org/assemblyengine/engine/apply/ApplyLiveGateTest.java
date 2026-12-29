package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyIndexes.indexHolding;
import static org.assemblyengine.engine.apply.ApplyPlans.SHED;
import static org.assemblyengine.engine.apply.ApplyProtections.published;
import static org.assemblyengine.engine.apply.ApplyReplies.PROTECTION_VERSION;
import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.assemblyengine.engine.apply.ApplyReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ApplyReplies.placed;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyReplies.warned;
import static org.assemblyengine.engine.apply.ApplyReplies.warnedMessages;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplyRequests.applyWarned;
import static org.assemblyengine.engine.apply.ApplyReview.record;
import static org.assemblyengine.engine.apply.ApplyReview.render;
import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins live review evidence, protections, and the server settings that gate an apply.
class ApplyLiveGateTest {
  @TempDir Path site;

  private String planId;
  private ApplyFiles files;
  private ApplyPlans plans;
  private ApplyServers servers;
  private ApplyReview review;

  @BeforeEach
  void planTheFloor() throws IOException {
    files = new ApplyFiles(site);
    plans = new ApplyPlans(files);
    servers = new ApplyServers(files);
    review = new ApplyReview(files);

    planId = plans.plan("minecraft:stone");
  }

  @Test
  void refusesALiveApplyWithoutARecordBeforeAnyRequestAndLeavesNoTrace() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      // No record, so nothing reaches the mod.
      assertEquals(List.of("AE6011 no_record"), refusal(outcome));
      assertEquals(List.of(record(planId)), placed(outcome));
      assertEquals(List.of(), live.requests());
      assertEquals(List.of(), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
      assertFalse(Files.exists(site.resolve(".ae/reviews")));
    }
  }

  @Test
  void passesARecordByAnyNameWhateverFileTheSiteHolds() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      String canonical = Files.readString(site.resolve(record(planId)), StandardCharsets.UTF_8);
      files.write(
          record(planId), canonical.replace("\"by\":\"maintainer\"", "\"by\":\"someone-else\""));
      // The gate checks the name against no list, so a file that looks like one is never read.
      files.write("live-appliers.json", "[\"maintainer\"");
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "live", ApplyMode.APPLY));
    }
  }

  @Test
  void refusesARecordThatIsNotCanonicalOrIsOfAnotherSnapshot() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      String canonical = Files.readString(site.resolve(record(planId)), StandardCharsets.UTF_8);
      files.write(record(planId), canonical + "\n");

      assertEquals(
          List.of("AE6011 invalid_record"), refusal(apply(site, planId, "live", ApplyMode.APPLY)));

      String other = "sha256:" + "0".repeat(64);
      files.write(
          record(planId),
          canonical.replaceAll("\"snapshot\":\"[^\"]+\"", "\"snapshot\":\"" + other + "\""));

      assertEquals(
          List.of("AE6011 invalid_record"), refusal(apply(site, planId, "live", ApplyMode.APPLY)));
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void refusesARenderWhoseBytesChangedOrThatIsGonePlacedAtTheRender() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      files.write(render(planId, "iso.change.png"), "another image");

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      assertEquals(List.of("AE6011 render_changed"), refusal(outcome));
      assertEquals(List.of(render(planId, "iso.change.png")), placed(outcome));

      Files.delete(site.resolve(render(planId, "iso.change.png")));

      assertEquals(
          List.of("AE6011 render_changed"), refusal(apply(site, planId, "live", ApplyMode.APPLY)));
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void appliesLiveThroughTheGateToTheTargetAloneAndKeepsTheRecordInTheReceipt() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()))
          .on(
              lookupRoute(planId + ":" + id(1)),
              state(planId + ":" + id(1), 2, 200, 2, new Progress.Done(1728003)));

      byte[] reviewed = Files.readAllBytes(site.resolve(record(planId)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 2),
          outcome);

      // No settings are compared, so the sandbox is never asked, the families are checked against
      // the live server, and the live server is sent the site's protections one version above its
      // info's before the submission.
      assertEquals(
          List.of(
              "GET /v1/info Bearer live-key",
              "GET /v1/registry Bearer live-key",
              "PUT /v1/protections Bearer live-key",
              "POST /v1/transactions Bearer live-key",
              lookupRoute(planId + ":" + id(1)) + " Bearer live-key"),
          live.requests());

      assertEquals(
          List.of(published(PROTECTION_VERSION + 1)),
          live.puts().stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList());

      assertEquals(List.of(), sandbox.requests());
      // The receipt keeps the record the gate read, and the store still reads.
      assertArrayEquals(
          reviewed, Files.readAllBytes(site.resolve("receipts/r-000000000001/review.json")));
      assertInstanceOf(Reading.Accepted.class, new ReceiptStore(site).read());
    }
  }

  @Test
  void keepsTheStageAndTheRecordInEachReceiptOfAStagedLiveApply() throws IOException {
    planId = plans.planInTwoStages();
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(1), 1, 202, 1, new Progress.Done(1728003)),
              ApplyReplies.state(planId + ":" + id(2), 1, 202, 1, new Progress.Done(1728004)));

      byte[] reviewed = Files.readAllBytes(site.resolve(record(planId)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      var staged = assertInstanceOf(ApplyOutcome.Staged.class, outcome);
      assertEquals(List.of(), staged.findings());
      assertEquals(2, staged.sent().size());
      // Each stage's receipt names its stage and keeps the record the gate read.
      for (int stage = 0; stage < 2; stage++) {
        String id = id(stage + 1);
        assertTrue(files.receipt(id).contains("\"stage\":" + stage), files.receipt(id));
        assertArrayEquals(
            reviewed, Files.readAllBytes(site.resolve("receipts/" + id + "/review.json")));
      }
      assertEquals(List.of(), sandbox.requests());
    }
  }

  @Test
  void refusesALiveApplyTheGatePassesThatWritesIntoAProtectionBeforeAnyWriteRequest()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      // The protection covers a cell the noted plan writes; planning again publishes the list.
      files.write(
          "shed.ae", SHED.replace("[5, 0, 5]", "[1, 0, 0]").replace("[6, 1, 6]", "[1, 0, 0]"));
      plans.publish();
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      // Step 4 runs after the gate and the target's info, as for a sandbox.
      assertEquals(List.of("AE5002 protected"), refusal(outcome));
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of(), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesALiveApplyTheGatePassesWhoseRoleTheIndexHoldsWithAnotherClassBeforeAnyWriteRequest()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      // The index's receipt is the site's first, so this apply would be its second.
      indexHolding(site, planId, new IndexManifest.Role("edge", 1, false));
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              ApplyReplies.state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      // The checks of the ownership index run after the gate and the target's info, as for a
      // sandbox, so a live apply the index could not record sends nothing that changes the server:
      // the role the index holds is another class.
      assertEquals(List.of("AE5002 role_changed"), refusal(outcome));
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of(), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts/" + id(2))));
    }
  }

  @Test
  void refusesALiveApplyTheGatePassesWhoseBlockTheLiveServerGivesOtherStates() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.liveServers(sandbox, live);
      var axis = new Registry.States(Map.of("axis", List.of("x", "y", "z")), Map.of("axis", "y"));
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registering("minecraft:stone", family(axis))))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.APPLY);

      // Step 5 runs against the live server as against a sandbox.
      assertEquals(List.of("AE8004 differs"), refusal(outcome));
      assertEquals(
          List.of("GET /v1/info Bearer live-key", "GET /v1/registry Bearer live-key"),
          live.requests());
      assertEquals(List.of(), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void writesNoReviewForASandboxApplyEvenWhenThePlanHasARecord() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      review.noted(planId, "an image");
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // A sandbox apply's receipt keeps no record.
      assertFalse(Files.exists(site.resolve("receipts/r-000000000001/review.json")));
    }
  }

  @Test
  void takesNoServerMarkedAsASandboxAsTheLiveServer() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, true, plans.registry);
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));

      // No warning, so the outcome is the dry run's alone.
      assertEquals(
          new ApplyOutcome.Rehearsed(planId, 2), apply(site, planId, "sandbox", ApplyMode.DRY_RUN));

      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void refusesASandboxThatHasTheLiveServersPortBeforeAnyRequest() throws IOException {
    try (var live = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), live.port()));
      live.on("GET /v1/info", info(1728000, SETTINGS));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6003 same_server"), refusal(outcome));
      var findings = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings();
      assertEquals(
          List.of("The server sandbox cannot take this apply: same_server."),
          findings.stream().map(Finding::message).toList());
      // Both entries reach this one mod, which would answer and take the transaction.
      assertEquals(List.of(), live.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesASandboxOnThePortOfAServerNotMarkedAsASandboxThatIsNotItsLiveServer()
      throws IOException {
    try (var live = new ScriptedMod();
        var creative = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "creative": {"key": "creative-key", "port": %d, "sandbox": false, "sites": ["/home/m/creative"]},
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "creative-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(creative.port(), live.port(), creative.port()));
      // Scripted so that an apply that let the sandbox through would write creative's world.
      live.on("GET /v1/info", info(1728000, SETTINGS));
      creative
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // The rule compares the sandbox with every entry not marked as a sandbox (`AE6003`).
      assertEquals(List.of("AE6003 same_server"), refusal(outcome));
      var findings = assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings();
      assertEquals(
          List.of("The server sandbox cannot take this apply: same_server."),
          findings.stream().map(Finding::message).toList());
      assertEquals(List.of(), live.requests());
      assertEquals(List.of(), creative.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void doesNotRefuseASandboxForSharingItsPortWithAnotherSandbox() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]},
            "scratch": {"key": "scratch-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), sandbox.port(), sandbox.port()));
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      // Only an entry not marked as a sandbox can be the server the sandbox is.
      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
    }
  }

  @Test
  void warnsOfASandboxWhoseSettingsDifferNamingEachSettingThatDoesAndGoesOn() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      var other = new Info.Settings(4, "daily at 04:00", Map.of(), false, false, true);
      sandbox
          .on("GET /v1/info", info(1, other))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6004 random_tick_speed", "AE6004 tile_drops"), warned(applied));
      assertEquals(
          List.of(
              "The sandbox differs from the live server live in random_tick_speed.",
              "The sandbox differs from the live server live in tile_drops."),
          warnedMessages(applied));
      // The warnings change nothing the apply does after the infos.
      assertInstanceOf(ApplyOutcome.Applied.class, applied.outcome());
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests());
    }
  }

  @Test
  void doesNotCompareSavingBecauseItIsAMomentsState() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      var saving = new Info.Settings(3, "daily at 04:00", Map.of(), true, false, false);
      sandbox
          .on("GET /v1/info", info(1, saving))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 0, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
    }
  }

  @Test
  void rejectsAnUnsupportedOrMalformedProtocolBeforePreparingAnApply() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      for (var rejected : ApplyReplies.rejectedProtocols().entrySet()) {
        sandbox.on("GET /v1/info", rejected.getValue());
        assertEquals(
            List.of(rejected.getKey()), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
      }
      assertTrue(
          sandbox.requests().stream().allMatch(request -> request.startsWith("GET /v1/info")));
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesWhenTheSandboxRefusesItsInfoOrAnswersWithSomethingElse() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox.on("GET /v1/info", refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));

      var first = applyWarned(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE6001 unauthorized"), refusal(first.outcome()));
      // A live server that answered has nothing to be compared with when the sandbox did not.
      assertEquals(List.of(), first.batches());

      sandbox.on("GET /v1/info", new Reply(200, "{}"));

      assertEquals(
          List.of("AE6005 invalid_members"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      sandbox.on("GET /v1/info", new Reply(204, ""));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
      // Nothing but the sandbox's info was asked of it, so nothing was written.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/info Bearer sandbox-key"),
          sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesASandboxWhoseInfoCannotBeReadWhereALiveServersWouldOnlyWarn() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      var unauthorized = refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong.");
      live.on("GET /v1/info", unauthorized);
      sandbox.on("GET /v1/info", unauthorized);

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.APPLY);

      // The live server's unreadable info is a warning, handed over though the sandbox's refuses.
      assertEquals(List.of("AE6015 unreadable"), warned(applied));
      assertEquals(List.of("AE6001 unauthorized"), refusal(applied.outcome()));
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
    }
  }

  @Test
  void namesEachSettingThatDiffersFromTheLiveServersWhicheverItIs() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      var chunk = Map.of("minecraft:overworld", List.of(new ChunkPos(0, 0)));
      Map<String, Info.Settings> others =
          Map.of(
              "random_tick_speed",
                  new Info.Settings(4, "daily at 04:00", Map.of(), true, false, true),
              "backup_schedule",
                  new Info.Settings(3, "daily at 05:00", Map.of(), true, false, true),
              "forceloaded", new Info.Settings(3, "daily at 04:00", chunk, true, false, true),
              "tile_drops", new Info.Settings(3, "daily at 04:00", Map.of(), false, false, true),
              "transaction_item_drops",
                  new Info.Settings(3, "daily at 04:00", Map.of(), true, true, true));
      for (var other : others.entrySet()) {
        sandbox.on("GET /v1/info", info(1, other.getValue()));

        var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

        assertEquals(List.of("AE6004 " + other.getKey()), warned(applied), other.getKey());
        assertEquals(
            List.of("The sandbox differs from the live server live in " + other.getKey() + "."),
            warnedMessages(applied));
      }
    }
  }

  @Test
  void reportsAllDifferingSettingsInContractOrder() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      var chunk = Map.of("minecraft:overworld", List.of(new ChunkPos(0, 0)));
      sandbox.on(
          "GET /v1/info",
          info(1, new Info.Settings(4, "daily at 05:00", chunk, false, true, false)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(
          List.of(
              "AE6004 random_tick_speed",
              "AE6004 backup_schedule",
              "AE6004 forceloaded",
              "AE6004 tile_drops",
              "AE6004 transaction_item_drops"),
          warned(applied));
      assertEquals(
          List.of(
              "The sandbox differs from the live server live in random_tick_speed.",
              "The sandbox differs from the live server live in backup_schedule.",
              "The sandbox differs from the live server live in forceloaded.",
              "The sandbox differs from the live server live in tile_drops.",
              "The sandbox differs from the live server live in transaction_item_drops."),
          warnedMessages(applied));
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
    }
  }
}
