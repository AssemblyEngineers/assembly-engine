package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyPlans.SHED;
import static org.assemblyengine.engine.apply.ApplyProtections.box;
import static org.assemblyengine.engine.apply.ApplyProtections.protections;
import static org.assemblyengine.engine.apply.ApplyProtections.published;
import static org.assemblyengine.engine.apply.ApplyReplies.PROTECTION_VERSION;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins protection publication and refusal before transaction submission.
class ApplyProtectionTest {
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
  void publishesTheSitesProtectionsWithTheNextVersionBeforeItSendsTheTransaction()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      files.write("shed.ae", SHED);
      planId = plans.plan("minecraft:stone");
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      // The complete list of `.ae/protections.json`, as the list of the site its `site` names, one
      // version above the info's.
      assertEquals(
          List.of(published(PROTECTION_VERSION + 1, box("[5,0,5]", "[6,1,6]"))),
          sandbox.puts().stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList());
      assertArrayEquals(
          Files.readAllBytes(site.resolve("receipts/r-000000000001/request.json")),
          sandbox.posted().get(0));
    }
  }

  @Test
  void publishesAnEmptyListForASiteWithNoProtection() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertEquals(
          List.of(published(PROTECTION_VERSION + 1)),
          sandbox.puts().stream().map(body -> new String(body, StandardCharsets.UTF_8)).toList());
    }
  }

  @Test
  void publishesTheListUnderTheSiteTheProtectionsFileNames() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // Every other scenario names its site `hall`, so only a file that names another site shows
      // that the name sent is the file's and not a constant.
      Files.writeString(
          site.resolve(".ae/protections.json"),
          "{\"protections\":[],\"site\":\"yard\"}",
          StandardCharsets.UTF_8);
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertEquals(
          List.of(
              "{\"protections\":[],\"site\":\"yard\",\"version\":"
                  + (PROTECTION_VERSION + 1)
                  + "}"),
          sandbox.putText());
    }
  }

  @Test
  void refusesAnOlderPlanThatWritesIntoAProtectionAddedSinceBeforeAnythingIsSent()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      String older = planId;
      // The protection covers a cell the older plan writes; planning again publishes the list.
      files.write(
          "shed.ae", SHED.replace("[5, 0, 5]", "[1, 0, 0]").replace("[6, 1, 6]", "[1, 0, 0]"));
      plans.publish();
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      ApplyOutcome outcome = apply(site, older, "sandbox", ApplyMode.APPLY);

      assertEquals(List.of("AE5002 protected"), refusal(outcome));
      assertEquals(
          List.of("The plan " + older + " cannot be applied: protected."),
          assertInstanceOf(ApplyOutcome.Refused.class, outcome).findings().stream()
              .map(Finding::message)
              .toList());
      assertEquals(List.of("GET /v1/info Bearer sandbox-key"), sandbox.requests());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAProtectionsFileItCannotTrustBeforeAnythingIsSent() throws IOException {
    // The cause each file is refused with; no text stands for no file.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("not_canonical", "{ \"protections\": [] }");
    files.put("invalid_members", "{\"protections\":3,\"site\":\"hall\"}");
    files.put("missing", null);
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      for (var file : files.entrySet()) {
        Path protections = site.resolve(".ae/protections.json");
        if (file.getValue() == null) {
          Files.delete(protections);
        } else {
          Files.writeString(protections, file.getValue(), StandardCharsets.UTF_8);
        }

        assertEquals(
            List.of("AE6012 " + file.getKey()),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            file.getKey());
      }
      assertTrue(sandbox.requests().stream().allMatch(r -> r.startsWith("GET /v1/info ")));
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAProtectionsFileWhoseBoxesAreInvertedShareACellOrAreOutOfOrder() throws IOException {
    // Each file breaks one check alone, with its boxes high above the plan's cells, so a file the
    // check let through would be applied.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("inverted", protections(box("[1,100,0]", "[0,100,0]")));
    files.put(
        "sharing a cell",
        protections(box("[0,100,0]", "[1,100,0]"), box("[1,100,0]", "[2,100,0]")));
    files.put(
        "out of order by x",
        protections(box("[5,100,0]", "[5,100,0]"), box("[0,100,0]", "[0,100,0]")));
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      for (var file : files.entrySet()) {
        Files.writeString(
            site.resolve(".ae/protections.json"), file.getValue(), StandardCharsets.UTF_8);

        assertEquals(
            List.of("AE6012 invalid_members"),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            file.getKey());
      }
      assertTrue(sandbox.requests().stream().allMatch(r -> r.startsWith("GET /v1/info ")));
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAProtectionsFileWhoseSiteIsMissingOrIsNotTheNameOfASiteBlock() throws IOException {
    // Each file is valid but for its site, so a file the check let through would be published as
    // the list of a site no `site` block names.
    Map<String, String> files = new LinkedHashMap<>();
    files.put("missing", "{\"protections\":[]}");
    files.put("a path", "{\"protections\":[],\"site\":\"/work/hall\"}");
    files.put("not a string", "{\"protections\":[],\"site\":3}");
    files.put("empty", "{\"protections\":[],\"site\":\"\"}");
    files.put("too long", "{\"protections\":[],\"site\":\"" + "a".repeat(4097) + "\"}");
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      for (var file : files.entrySet()) {
        Files.writeString(
            site.resolve(".ae/protections.json"), file.getValue(), StandardCharsets.UTF_8);

        assertEquals(
            List.of("AE6012 invalid_members"),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            file.getKey());
      }
      assertTrue(sandbox.requests().stream().allMatch(r -> r.startsWith("GET /v1/info ")));
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void appliesAPlanWhoseCellsAreInAProtectionOfAnotherDimension() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // The box holds the plan's cell [1, 0, 0], but in the nether, and the plan is of the
      // overworld, so the box protects none of its cells.
      Files.writeString(
          site.resolve(".ae/protections.json"),
          protections(
              box("[1,0,0]", "[1,0,0]").replace("minecraft:overworld", "minecraft:the_nether")),
          StandardCharsets.UTF_8);
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
    }
  }

  @Test
  void refusesAProtectionListTheSandboxRefusesAndPreparesNoReceipt() throws IOException {
    Map<RefusalCode, String> refusals = new LinkedHashMap<>();
    refusals.put(RefusalCode.STALE_VERSION, "AE6001 stale_version");
    refusals.put(RefusalCode.TRANSACTION_ACTIVE, "AE6001 transaction_active");
    refusals.put(RefusalCode.BODY_TOO_LARGE, "AE6001 body_too_large");
    refusals.put(RefusalCode.FAULT, "AE6001 fault");
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      for (var refused : refusals.entrySet()) {
        RefusalCode code = refused.getKey();
        sandbox.on("PUT /v1/protections", refusal(code.status(), code, "Refused."));

        assertEquals(
            List.of(refused.getValue()),
            refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)),
            code.toString());
      }
      assertTrue(sandbox.posted().isEmpty());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }

  @Test
  void refusesAnAnswerToTheProtectionListThatIsNotTheListItWasSent() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.agreeing(
          plans.registry,
          sandbox,
          live,
          state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));
      sandbox.on("PUT /v1/protections", new Reply(200, "{\"protections\":[],\"version\":9}"));

      assertEquals(
          List.of("AE6005 invalid_members"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      // A refusal code sent with a status that is not its own (a stale version is a 409).
      sandbox.on(
          "PUT /v1/protections", refusal(500, RefusalCode.STALE_VERSION, "The version is stale."));

      assertEquals(
          List.of("AE6005 unexpected_status"),
          refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
      assertTrue(sandbox.posted().isEmpty());
      assertFalse(Files.exists(site.resolve("receipts")));
    }
  }
}
