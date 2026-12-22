package org.assemblyengine.engine.apply;

import static org.assemblyengine.engine.apply.ApplyProtections.published;
import static org.assemblyengine.engine.apply.ApplyReplies.PROTECTION_VERSION;
import static org.assemblyengine.engine.apply.ApplyReplies.id;
import static org.assemblyengine.engine.apply.ApplyReplies.state;
import static org.assemblyengine.engine.apply.ApplyRequests.apply;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.ApplyOutcome;
import org.assemblyengine.engine.command.RollbackOutcome;
import org.assemblyengine.sync.protocol.Progress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that a plan of an element inside a protection that allows it is applied and rolled back,
/// which it can be only because the server is not told of that protection.
class ApplyAllowedElementTest {
  // The box holds both cells of the floor.
  private static final String BORE =
      """
      protection bore {
        box = {
          min = [0, 0, 0]
          max = [1, 0, 0]
        }
        allows = [floor]
      }
      """;

  @TempDir Path site;

  @Test
  void anElementInsideAProtectionThatAllowsItIsAppliedAndRolledBack() throws IOException {
    var files = new ApplyFiles(site);
    var plans = new ApplyPlans(files);
    files.write("bore.ae", BORE);
    String planId = plans.plan("minecraft:stone");
    // Both cells are written, though both lie in the box.
    assertEquals(2, files.readPlan(planId).cells().units().size());

    try (var sandbox = new ScriptedMod();
        var live = new ScriptedMod()) {
      new ApplyServers(files)
          .agreeing(
              plans.registry,
              sandbox,
              live,
              state(planId + ":" + id(1), 2, 202, 2, new Progress.Done(2)),
              state(planId + ":" + id(2), 2, 202, 2, new Progress.Done(3)));

      assertInstanceOf(ApplyOutcome.Applied.class, apply(site, planId, "sandbox", ApplyMode.APPLY));
      assertInstanceOf(
          RollbackOutcome.RolledBack.class,
          new Rollbacker(site).rollBack(id(1), "servers.json", "sandbox"));

      assertEquals(2, sandbox.posted().size());
      for (byte[] body : sandbox.puts()) {
        assertEquals(published(PROTECTION_VERSION + 1), new String(body, StandardCharsets.UTF_8));
      }
    }
  }
}
