package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyReplies.SETTINGS;
import static org.assemblyengine.engine.apply.ApplyReplies.answer;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.info;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import org.assemblyengine.engine.apply.ScriptedMod.Reply;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.sync.protocol.Progress;
import org.assemblyengine.sync.protocol.Registry;

/// Server configuration files and the default registry answer for an apply test.
record ApplyServers(ApplyFiles files) {
  // Applies the plan to a sandbox that agrees with the live server on its settings and answers its
  // registry with the dump, and checks that a refusal sent no submission and wrote no receipt.
  ApplyOutcome applyAgainst(
      Registry registry, String planId, ScriptedMod sandbox, ScriptedMod live, Registry dump)
      throws IOException {
    agreeing(
        registry,
        sandbox,
        live,
        ApplyReplies.state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)));

    sandbox.on("GET /v1/registry", answer(dump));
    ApplyOutcome outcome = ApplyRequests.apply(files.site(), planId, "sandbox", ApplyMode.APPLY);

    if (outcome instanceof ApplyOutcome.Refused) {
      assertEquals(
          List.of("GET /v1/info Bearer sandbox-key", "GET /v1/registry Bearer sandbox-key"),
          sandbox.requests());
      assertEquals(List.of("GET /v1/info Bearer live-key"), live.requests());
      assertFalse(Files.exists(files.site().resolve("receipts")));
    }

    return outcome;
  }

  // Applies the plan to a sandbox that agrees with the live server and ends the transaction of the
  // receipt with this number done, having written each of the floor's two cells.
  ApplyOutcome applyDone(Registry registry, String planId, int number) throws IOException {
    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      agreeing(
          registry,
          sandbox,
          live,
          ApplyReplies.state(planId + ":" + id(number), 2, 202, 2, new Progress.Done(1728003)));

      return ApplyRequests.apply(files.site(), planId, "sandbox", ApplyMode.APPLY);
    }
  }

  // Scripts a live server and a sandbox that agree on their settings, the sandbox answering the
  // submission with the reply, or with each reply in turn when there are several.
  void agreeing(Registry registry, ScriptedMod sandbox, ScriptedMod live, Reply... submissions)
      throws IOException {
    servers(sandbox, true, live, false, registry);

    live.on("GET /v1/info", info(1, SETTINGS));
    sandbox.on("GET /v1/info", info(1, SETTINGS)).on("POST /v1/transactions", submissions);
  }

  void servers(
      ScriptedMod sandbox,
      boolean sandboxFlag,
      ScriptedMod live,
      boolean liveFlag,
      Registry registry)
      throws IOException {
    files.write(
        "servers.json",
        """
        {
          "live": {"key": "live-key", "port": %d, "sandbox": %b, "sites": ["{site}"]},
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": %b, "sites": ["{site}"]}
        }
        """
            .formatted(live.port(), liveFlag, sandbox.port(), sandboxFlag));

    sandbox.on("GET /v1/registry", answer(registry));
  }

  // A `servers.json` with a live server and a sandbox.
  void liveServers(ScriptedMod sandbox, ScriptedMod live) throws IOException {
    files.write(
        "servers.json",
        """
        {
          "live": {"key": "live-key", "port": %d, "sandbox": false, "sites": ["{site}"]},
          "sandbox": {"key": "sandbox-key", "port": %d, "sandbox": true, "sites": ["{site}"]}
        }
        """
            .formatted(live.port(), sandbox.port()));
  }
}
