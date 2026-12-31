package org.assemblyengine.cli;

import static org.assemblyengine.cli.PendingSolveSession.JSON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.node.ObjectNode;

/// Exercises protections from a solve-needed binding through the packaged serve protocol.
class SettingsProtectionsConformanceTest {
  private static final String SETTINGS = "ae/workspace/settings";
  @TempDir Path temporary;

  @Test
  void aProtectionEditThatMakesASolveStaleStillPublishesTheNewBox() throws Exception {
    var route =
        new PendingSolveSite.Route("route", "mode = 0 x = 12", PendingSolveSite.Solved.CURRENT);
    var site = PendingSolveSite.install(temporary.resolve("site"), List.of(route));
    var optIn = JSON.createObjectNode().put("protections", true);
    try (var session = PendingSolveSession.start(site, temporary.resolve("stderr"))) {
      session.published();
      var before = session.request(SETTINGS, optIn);
      assertTrue(before.path("stale").isBoolean() && !before.path("stale").asBoolean());
      assertEquals(JSON.createArrayNode(), before.path("protections"));

      Files.writeString(
          site.root().resolve("bay/protection.ae"),
          "protection reserve { box = { min = [0, 65, 0] max = [1, 66, 1] } }\n");
      session.changed(site, "bay/protection.ae");
      var after = session.request(SETTINGS, optIn);
      var published = session.published();

      assertEquals(1, published.status().path("counts").path("pendingSolves").asInt());
      assertEquals("AE3005", published.diagnostics().path(0).path("code").asString());
      assertEquals(
          "pending", published.diagnostics().path(0).path("data").path("standing").asString());
      assertEquals(published.status().path("compile"), after.path("compile"));
      assertEquals(before.path("compile").asInt() + 1, after.path("compile").asInt());
      assertNotEquals(before.path("snapshot"), after.path("snapshot"));
      assertTrue(after.path("stale").asBoolean());
      assertEquals(
          JSON.readTree("[{\"min\":[0,65,0],\"max\":[1,66,1]}]"), after.path("protections"));
      var defaultResult = ((ObjectNode) after).deepCopy();
      defaultResult.remove("protections");
      assertEquals(defaultResult, session.request(SETTINGS));
      session.shutdown();
    }
  }

  @Test
  void aProtectionThatAllowsAnElementIsListedByItsBoxAloneAndLeavesItsSolveCurrent()
      throws Exception {
    var route =
        new PendingSolveSite.Route("route", "mode = 0 x = 12", PendingSolveSite.Solved.CURRENT);
    var site = PendingSolveSite.install(temporary.resolve("site"), List.of(route));
    var optIn = JSON.createObjectNode().put("protections", true);
    try (var session = PendingSolveSession.start(site, temporary.resolve("stderr"))) {
      session.published();

      Files.writeString(
          site.root().resolve("bay/protection.ae"),
          "protection reserve { box = { min = [0, 65, 0] max = [1, 66, 1] } allows = [route] }\n");
      session.changed(site, "bay/protection.ae");
      var after = session.request(SETTINGS, optIn);
      var published = session.published();

      assertEquals(0, published.status().path("counts").path("pendingSolves").asInt());
      assertEquals(
          JSON.readTree("[{\"min\":[0,65,0],\"max\":[1,66,1]}]"), after.path("protections"));
      session.shutdown();
    }
  }
}
