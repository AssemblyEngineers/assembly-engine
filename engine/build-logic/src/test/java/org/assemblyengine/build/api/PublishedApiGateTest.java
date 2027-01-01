package org.assemblyengine.build.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Takes a published module through changes of its API and its version.
class PublishedApiGateTest {
  private static final String CHECK = ":offer:publishedApiCheck";
  private static final String RECORD = ":offer:recordPublishedApi";

  @TempDir Path temp;
  private NestedBuild build;
  private Path record;

  @BeforeEach
  void publishedModule() {
    build = new NestedBuild(temp);
    record = build.module("offer", "").resolve("published-api.txt");
    build.writeInEngine("module-table.txt", "offer:\n");
    build.writeInEngine(
        "offer/src/main/java/module-info.java",
        "/// A module.\nmodule org.assemblyengine.offer { exports org.assemblyengine.offer; }\n");
    version("1.9");
    api("");
  }

  @Test
  void aChangedApiNeedsANewVersion() throws IOException {
    assertSays(build.fails(CHECK), "offer has no record of its published API.");

    build.succeeds(RECORD);
    String published = Files.readString(record);
    assertTrue(published.startsWith("version 1.9\nmodule org.assemblyengine.offer: "), published);
    assertEquals(TaskOutcome.SUCCESS, build.succeeds(CHECK).task(CHECK).getOutcome());

    api("/// Opens it.\n  public void open() {}");
    BuildResult changed = build.fails(CHECK);
    assertSays(changed, "offer 1.9 is published, and its API is different now:");
    assertSays(changed, "  + org.assemblyengine.offer.Offer: public void open()");
    assertSays(changed, "Raise the version in offer/build.gradle.kts.");
    assertSays(build.fails(RECORD), "published-api.txt already records version 1.9.");
    assertEquals(published, Files.readString(record));

    version("1.10");
    build.succeeds(CHECK);
    build.succeeds(RECORD);
    assertTrue(Files.readString(record).startsWith("version 1.10\n"));

    api("");
    assertSays(build.fails(CHECK), "  - org.assemblyengine.offer.Offer: public void open()");

    version("1.9");
    assertSays(build.fails(CHECK), "offer has version 1.9, but 1.10 is published.");
  }

  @Test
  void theWholeCheckIncludesThisOne() {
    // The sample has no command line module, whose output one repository check needs.
    BuildResult planned =
        build.succeeds(":offer:check", "--dry-run", "--exclude-task", ":lspFixtures");
    assertSays(planned, CHECK + " SKIPPED");
  }

  @Test
  void onlyARecordedVersionIsPublished() {
    build.succeeds(RECORD);
    version("1.10");

    BuildResult refused = build.fails(":offer:publishOfferPublicationToRemoteRepository");
    assertSays(refused, "offer 1.10 is not recorded.");
    assertNull(refused.task(":offer:publishOfferPublicationToRemoteRepository"));

    BuildResult local = build.succeeds(":offer:publishOfferPublicationToLocalRepository");
    assertNull(local.task(":offer:recordedApiCheck"));
  }

  private void version(String version) {
    // Nothing answers at the remote address, so a publication that the check lets through fails.
    build.writeInEngine(
        "offer/build.gradle.kts",
        """
        plugins {
          id("assembly.java")
          `maven-publish`
        }
        version = "%s"
        publishing {
          publications { create<MavenPublication>("offer") { from(components["java"]) } }
          repositories {
            maven { name = "local"; url = uri("local") }
            maven { name = "remote"; url = uri("https://repository.invalid/") }
          }
        }
        """
            .formatted(version));
  }

  private void api(String member) {
    build.writeInEngine(
        "offer/src/main/java/org/assemblyengine/offer/Offer.java",
        """
        package org.assemblyengine.offer;

        /// What the module offers.
        public final class Offer {
          /// An offer.
          public Offer() {}

          %s
        }
        """
            .formatted(member));
  }

  private static void assertSays(BuildResult result, String text) {
    assertTrue(result.getOutput().contains(text), () -> "no \"" + text + "\" in the output");
  }
}
