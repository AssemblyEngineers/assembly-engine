package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.assemblyengine.engine.apply.ApplyReplies.lookupRoute;
import static org.assemblyengine.engine.apply.ApplyReplies.refusal;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyReplies.warned;
import static org.assemblyengine.engine.apply.ApplyReplies.warnedMessages;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.assemblyengine.engine.apply.ApplyRequests.applyWarned;
import static org.assemblyengine.engine.apply.ApplySnapshots.STONE;
import static org.assemblyengine.engine.apply.ApplySnapshots.layered;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotOf;
import static org.assemblyengine.engine.apply.ApplySnapshots.snapshotRoute;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.Snapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Pins server selection, request order, expiry, and dry runs against scripted sync mods.
class ApplyHandshakeTest {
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
  void asksTheLiveServerThenTheSandboxThenSendsOnceAndWaitsUntilTheTransactionEnds()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 0, new Progress.Queued()))
          .on(
              lookupRoute(planId + ":" + id(1)),
              state(planId + ":" + id(1), 2, 200, 0, new Progress.Queued()),
              state(planId + ":" + id(1), 2, 200, 1, new Progress.Running()),
              state(planId + ":" + id(1), 2, 200, 2, new Progress.Done(1728003)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      var applied = assertInstanceOf(ApplyOutcome.Applied.class, outcome);
      assertEquals(
          new ApplyOutcome.Applied(planId, "r-000000000001", "receipts/r-000000000001", 2),
          applied);
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());

      // The protection list, one submission, a lookup until the end, and no second submission.
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key",
              lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key",
              lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key",
              lookupRoute(planId + ":" + id(1)) + " Bearer sandbox-key"),
          sandbox.requests());

      assertTrue(files.receipt("r-000000000001").contains("\"state\":\"done\""));
      assertTrue(files.receipt("r-000000000001").contains("\"finished_tick\":1728003"));
    }
  }

  @Test
  void expiresTheRequestSixHundredTicksAfterTheSandboxsLastInfo() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 0, new Progress.Done(1728001)));

      apply(site, planId, "sandbox", ApplyMode.APPLY);

      assertTrue(
          Files.readString(
                  site.resolve("receipts/r-000000000001/request.json"), StandardCharsets.UTF_8)
              .contains("\"not_after_tick\":1728600"));
    }
  }

  // A `servers.json` whose entries serve the sites given, each as a JSON array of strings.
  private void sited(ScriptedMod sandbox, String sandboxSites, ScriptedMod live, String liveSites)
      throws IOException {
    files.write(
        "servers.json",
        """
        {
          "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": %s},
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": %s}
        }
        """
            .formatted(live.port(), liveSites, sandbox.port(), sandboxSites));
  }

  @Test
  void appliesToASandboxNoLiveServerSharesASiteWithAndSendsNoLiveServerARequest()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // A path that is below the other's is another site.
      sited(sandbox, "[\"{site}\"]", live, "[\"{site}/sub\", \"/home/m/other\"]");
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.APPLY);

      // Not warned: with no live server there is nothing to compare with.
      assertInstanceOf(ApplyOutcome.Applied.class, outcome);
      assertEquals(List.of(), live.requests());
    }
  }

  @Test
  void takesAsLiveTheServerWhoseSiteIsTheTargetsUnderAnotherSpelling() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      // The same directory spelled with a trailing slash and with `.` and `..` segments.
      sited(sandbox, "[\"{site}/sub/..\"]", live, "[\"{site}/\"]");
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      live.on(
          "GET /v1/info",
          info(1728000, new Info.Settings(3, "daily at 04:00", Map.of(), true, true, true)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6004 transaction_item_drops"), warned(applied));
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
    }
  }

  // A port nothing listens on: the port a mod had before it was closed.
  private static int closedPort() throws IOException {
    try (var mod = new ScriptedMod()) {
      return mod.port();
    }
  }

  @Test
  void warnsOfALiveServerNothingListensOnAndGoesOn() throws IOException {
    try (var sandbox = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(closedPort(), sandbox.port()));
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6015 unreadable"), warned(applied));
      assertEquals(
          List.of("The live server live was not compared with the sandbox: unreadable."),
          warnedMessages(applied));
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
    }
  }

  @Test
  void failsWithNoComparisonWhenTheSandboxsOwnInfoRequestGetsNoAnswer() throws IOException {
    try (var live = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), closedPort()));
      live.on("GET /v1/info", refusal(401, RefusalCode.UNAUTHORIZED, "The key is wrong."));
      var batches = new ArrayList<List<Finding>>();

      assertThrows(
          EngineIoException.class,
          () -> apply(site, planId, "sandbox", ApplyMode.APPLY, batches::add));

      // The live server was asked and could not be read, yet with no sandbox info there was
      // nothing to compare, so no warning was handed over.
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of(), batches);
    }
  }

  @Test
  void warnsOfALiveServerThatAnswersItsInfoRequestWithAnErrorStatus() throws IOException {
    warnsOfALiveServerWhoseAnswerIs(
        refusal(500, RefusalCode.FAULT, "The settings could not be read."));
  }

  @Test
  void warnsOfALiveServerThatDoesNotAcceptTheKey() throws IOException {
    warnsOfALiveServerWhoseAnswerIs(
        refusal(401, RefusalCode.UNAUTHORIZED, "The request does not carry the configured key."));
  }

  @Test
  void warnsOfALiveServerWhoseInfoIsNotAnInfo() throws IOException {
    warnsOfALiveServerWhoseAnswerIs(new Reply(200, "{}"));
  }

  // The live server answers its info request with `answer`; the apply warns and goes on to the
  // sandbox's own reads.
  private void warnsOfALiveServerWhoseAnswerIs(Reply answer) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      sited(sandbox, "[\"{site}\"]", live, "[\"{site}\"]");
      live.on("GET /v1/info", answer);
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6015 unreadable"), warned(applied));
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
    }
  }

  // The limit is 5 seconds on the whole answer, so a live server that never answers, or stops in
  // the middle of its answer, is given up within the timeout and not after the 10 minutes a
  // sandbox's own reads wait. The bound is above 5 seconds by the time a loaded machine may lose.
  private static final Duration LIVE_LIMIT_PLUS_SLACK = Duration.ofSeconds(9);

  // A dry run to a sandbox whose one live server listens on `livePort`, which gives up on that
  // server within the limit, warns that it is unreadable and goes on with the sandbox's reads.
  private void givesUpOnTheLiveServerAt(int livePort, ScriptedMod sandbox) throws IOException {
    files.write(
        "servers.json",
        """
        {
          "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
        }
        """
            .formatted(livePort, sandbox.port()));
    sandbox.on("GET /v1/registry", answer(plans.registry));
    sandbox.on("GET /v1/info", info(1728000, SETTINGS));

    var applied =
        Objects.requireNonNull(
            assertTimeout(
                LIVE_LIMIT_PLUS_SLACK,
                () -> applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN)));

    assertEquals(List.of("AE6015 unreadable"), warned(applied));
    assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
  }

  @Test
  @Timeout(30)
  void givesUpOnALiveServerThatNeverAnswersItsInfoRequest() throws IOException {
    try (var sandbox = new ScriptedMod();
        var silent = new ServerSocket(0, 1, InetAddress.getByAddress(new byte[] {127, 0, 0, 1}))) {
      givesUpOnTheLiveServerAt(silent.getLocalPort(), sandbox);
    }
  }

  @Test
  @Timeout(30)
  void givesUpOnALiveServerThatStopsPartwayThroughItsInfo() throws IOException {
    try (var sandbox = new ScriptedMod();
        var stalled =
            new StalledServer("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n{\"version\":")) {
      givesUpOnTheLiveServerAt(stalled.port(), sandbox);
    }
  }

  @Test
  @Timeout(30)
  void givesUpOnALiveServerThatStopsPartwayThroughAChunkedInfo() throws IOException {
    try (var sandbox = new ScriptedMod();
        var stalled =
            new StalledServer(
                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\na\r\n{\"version\"\r\n")) {
      givesUpOnTheLiveServerAt(stalled.port(), sandbox);
    }
  }

  // Waits on the mod's thread, as a server that is busy does.
  private static Runnable pause(Duration time) {
    return () -> {
      try {
        Thread.sleep(time);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    };
  }

  @Test
  @Timeout(30)
  void comparesWithALiveServerThatAnswersLateWithinTheLimit() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      sited(sandbox, "[\"{site}\"]", live, "[\"{site}\"]");
      live.on("GET /v1/info", info(1728000, SETTINGS));
      live.before("GET /v1/info", pause(Duration.ofSeconds(3)));
      var other = new Info.Settings(4, "daily at 04:00", Map.of(), true, false, true);
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, other));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6004 random_tick_speed"), warned(applied));
    }
  }

  @Test
  @Timeout(30)
  void doesNotLimitTheSandboxsOwnInfoToTheLiveServersTime() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      sited(sandbox, "[\"{site}\"]", live, "[\"{site}\"]");
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.before("GET /v1/info", pause(Duration.ofSeconds(6)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of(), applied.batches());
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
    }
  }

  @Test
  void asksEveryLiveServerForItsInfoBeforeTheSandbox() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod();
        var harbor = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "harbor": {"key": "harbor-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(harbor.port(), live.port(), sandbox.port()));
      // One list for the three mods, since each keeps its own log, which cannot show the order
      // across them. A sandbox read first would age the tick behind every live server's wait.
      var order = Collections.synchronizedList(new ArrayList<String>());
      harbor.observing(request -> order.add("harbor " + request));
      live.observing(request -> order.add("live " + request));
      sandbox.observing(request -> order.add("sandbox " + request));
      harbor.on("GET /v1/info", info(1728000, SETTINGS));
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.on("GET /v1/registry", answer(plans.registry));

      apply(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(
          List.of(
              "harbor GET /v1/info",
              "live GET /v1/info",
              "sandbox GET /v1/info",
              "sandbox GET /v1/registry"),
          order);
    }
  }

  @Test
  void takesTheLiveServerByAnySiteTheSandboxServesWhereverItIsInEitherList() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      sited(sandbox, "[\"/home/m/dock\", \"{site}\"]", live, "[\"{site}\", \"/home/m/yard\"]");
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
    }
  }

  @Test
  void comparesASandboxWithEachOfSeveralLiveServersInTheOrderOfTheirNames() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod();
        var harbor = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "harbor": {"key": "harbor-key", "port": %d, "sandbox": false, "sites": ["/home/m/dock"]},
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}", "/home/m/dock"]}
          }
          """
              .formatted(harbor.port(), live.port(), sandbox.port()));
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      // Each live server differs from the sandbox in a setting of its own.
      harbor.on(
          "GET /v1/info",
          info(1728000, new Info.Settings(4, "daily at 04:00", Map.of(), true, false, true)));
      live.on(
          "GET /v1/info",
          info(1728000, new Info.Settings(3, "daily at 04:00", Map.of(), true, true, true)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(
          List.of("AE6004 random_tick_speed", "AE6004 transaction_item_drops"), warned(applied));
      assertEquals(
          List.of(
              "The sandbox differs from the live server harbor in random_tick_speed.",
              "The sandbox differs from the live server live in transaction_item_drops."),
          warnedMessages(applied));
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
      assertEquals(List.of("GET /v1/info Bearer harbor-key"), harbor.requests());
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
    }
  }

  @Test
  void warnsOfAnUnreadableLiveServerAndComparesWithTheOthers() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      files.write(
          "servers.json",
          """
          {
            "harbor": {"key": "harbor-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(closedPort(), live.port(), sandbox.port()));
      sandbox.on("GET /v1/registry", answer(plans.registry));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      live.on(
          "GET /v1/info",
          info(1728000, new Info.Settings(3, "daily at 05:00", Map.of(), true, false, true)));

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6015 unreadable", "AE6004 backup_schedule"), warned(applied));
      assertEquals(
          List.of(
              "The live server harbor was not compared with the sandbox: unreadable.",
              "The sandbox differs from the live server live in backup_schedule."),
          warnedMessages(applied));
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), applied.outcome());
    }
  }

  @Test
  void refusesSameServerBeforeAnyRequestWhateverLiveServersTheSandboxHas() throws IOException {
    try (var live = new ScriptedMod();
        var other = new ScriptedMod()) {
      // The sandbox has the live server's port, which alone is `same_server`, and no live server.
      sited(live, "[\"{site}\"]", live, "[\"/home/m/other\"]");

      assertEquals(
          List.of("AE6003 same_server"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));

      files.write(
          "servers.json",
          """
          {
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "other": {"key": "other-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(live.port(), other.port(), live.port()));

      assertEquals(
          List.of("AE6003 same_server"), refusal(apply(site, planId, "sandbox", ApplyMode.APPLY)));
      assertEquals(List.of(), live.requests());
      assertEquals(List.of(), other.requests());
    }
  }

  @Test
  void sendsNoRequestToAServerThatIsNotTheSandboxOrItsLiveServer() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod();
        var other = new ScriptedMod()) {
      // The entry that serves no site of the sandbox comes first, so an apply that took the first
      // entry not marked as a sandbox, whatever its sites, would compare with it.
      files.write(
          "servers.json",
          """
          {
            "creek": {"key": "creek-key", "port": %d, "sandbox": false, "sites": ["/home/m/creek"]},
            "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
            "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
          }
          """
              .formatted(other.port(), live.port(), sandbox.port()));
      live.on("GET /v1/info", info(1728000, SETTINGS));
      // Settings the sandbox does not have, which would refuse the apply if they were compared.
      other.on(
          "GET /v1/info",
          info(1728000, new Info.Settings(9, "never", Map.of(), false, true, true)));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));

      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(List.of(), other.requests());
    }
  }

  @Test
  void aSandboxDryRunSendsTheReadsBeforeStepEightAndNothingElseAndChangesNoFile()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox
          .on("GET /v1/info", info(1728000, SETTINGS))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      Map<String, String> before = files.files();

      ApplyOutcome outcome = apply(site, planId, "sandbox", ApplyMode.DRY_RUN);

      // The requests the apply below sends before its
      // protection list.
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), outcome);
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
      assertEquals(before, files.files());

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              "PUT /v1/protections Bearer sandbox-key",
              "POST /v1/transactions Bearer sandbox-key"),
          sandbox.requests().subList(2, sandbox.requests().size()));
    }
  }

  @Test
  void aDryRunReadsTheCellsAnAdoptingPlanConfirmsAndStopsAfterThem() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      String adopting = plans.planAdoptingFloor();
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.on("GET /v1/info", info(1728000, SETTINGS));
      sandbox.on(
          "GET /v1/snapshot",
          answer(
              snapshotOf(
                  new Snapshot.Area(0, 0, 1, 1), List.of(layered(new ChunkPos(0, 0), STONE)))));

      Map<String, String> before = files.files();

      ApplyOutcome outcome = apply(site, adopting, "sandbox", ApplyMode.DRY_RUN);

      // Step 6 is before step 8. The plan writes one cell and confirms the other.
      assertEquals(new ApplyOutcome.Rehearsed(adopting, 1), outcome);
      assertEquals(
          List.of(
              "GET /v1/info Bearer sandbox-key",
              "GET /v1/registry Bearer sandbox-key",
              snapshotRoute(0, 0, 1, 1)),
          sandbox.requests());
      assertEquals(before, files.files());
    }
  }

  @Test
  void aDryRunGivesTheWarningsOfTheApplyAndChangesNoFile() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox
          .on(
              "GET /v1/info",
              info(1, new Info.Settings(4, "daily at 04:00", Map.of(), false, false, true)))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

      Map<String, String> before = files.files();

      var dryRun = applyWarned(site, planId, "sandbox", ApplyMode.DRY_RUN);

      assertEquals(List.of("AE6004 random_tick_speed", "AE6004 tile_drops"), warned(dryRun));
      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), dryRun.outcome());
      assertEquals(before, files.files());

      var applied = applyWarned(site, planId, "sandbox", ApplyMode.APPLY);

      assertEquals(warned(dryRun), warned(applied));
      assertInstanceOf(ApplyOutcome.Applied.class, applied.outcome());
    }
  }

  @Test
  void handsOverTheWarningsBeforeTheApplyGoesOnSoAFailureLaterCannotLoseThem() throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.servers(sandbox, true, live, false, plans.registry);
      live.on("GET /v1/info", info(1, SETTINGS));
      sandbox.on(
          "GET /v1/info",
          info(1, new Info.Settings(4, "daily at 04:00", Map.of(), true, false, true)));
      // The sandbox answers its info and then drops the connection of each registry request, which
      // the client would retry once if only the first were dropped.
      sandbox.observing(request -> {
        if (request.startsWith("GET /v1/registry")) {
          throw new IllegalStateException("drops the connection");
        }
      });
      var handed = new ArrayList<List<String>>();
      var requestsThen = new ArrayList<List<String>>();

      assertThrows(
          EngineIoException.class,
          () ->
              apply(
                  site,
                  planId,
                  "sandbox",
                  ApplyMode.DRY_RUN,
                  warnings -> {
                    handed.add(ApplyReplies.described(warnings));
                    requestsThen.add(sandbox.requests());
                  }));

      assertEquals(List.of(List.of("AE6004 random_tick_speed")), handed);
      // Only the info had been asked of the sandbox when they were handed over.
      assertEquals(List.of(List.of("GET /v1/info Bearer sandbox-key")), requestsThen);
    }
  }

  @Test
  void aLiveDryRunRunsTheGateAndSendsTheLiveServerOnlyItsInfoAndRegistryRequests()
      throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      servers.liveServers(sandbox, live);
      live.on("GET /v1/info", info(1728000, SETTINGS))
          .on("GET /v1/registry", answer(plans.registry))
          .on(
              "POST /v1/transactions",
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(1728001)));

      // No record refuses the dry run as it does the apply.
      assertEquals(
          List.of("AE6011 no_record"), refusal(apply(site, planId, "live", ApplyMode.DRY_RUN)));
      assertEquals(List.of(), live.requests());

      review.noted(planId, "an image");

      Map<String, String> before = files.files();

      ApplyOutcome outcome = apply(site, planId, "live", ApplyMode.DRY_RUN);

      assertEquals(new ApplyOutcome.Rehearsed(planId, 2), outcome);
      assertEquals(
          List.of("GET /v1/info Bearer live-key", "GET /v1/registry Bearer live-key"),
          live.requests());
      assertEquals(List.of(), sandbox.requests());
      assertEquals(before, files.files());
    }
  }
}
