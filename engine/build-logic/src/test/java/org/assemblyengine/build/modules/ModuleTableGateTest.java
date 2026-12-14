package org.assemblyengine.build.modules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Builds modules that break the module table in each way it can be broken and checks that the
/// build names each break, while a clean module and a version module pass.
class ModuleTableGateTest {
  @TempDir Path temp;

  @Test
  void everyBreakOfTheTableIsReported() {
    var build = new NestedBuild(temp);
    build.publishEmptyLibrary("net.fabricmc", "fake-loader");
    moduleWithInfo(build, "clean", "");
    moduleWithInfo(build, "edge", "dependencies { implementation(project(\":clean\")) }");
    moduleWithInfo(
        build, "game", "dependencies { implementation(\"net.fabricmc:fake-loader:1.0\") }");

    moduleWithInfo(build, "requirer", "");
    build.writeInEngine(
        "requirer/src/main/java/module-info.java",
        "module org.assemblyengine.requirer { requires org.assemblyengine.clean; requires net.fabricmc.loader; }\n");
    build.module("noinfo", "");
    build.module("unlisted", "");
    build.writeInEngine(
        "unlisted/src/main/java/module-info.java", "module org.assemblyengine.unlisted {}\n");

    build.module(
        "version",
        "assembly { versionModule = true }\ndependencies { implementation(\"net.fabricmc:fake-loader:1.0\") }");
    build.writeInEngine(
        "module-table.txt", "clean:\nedge:\ngame:\nrequirer:\nnoinfo:\nversion:\nghost:\n");

    BuildResult result = build.fails("moduleTableCheck", "--continue");
    String output = result.getOutput();

    assertTrue(
        output.contains("edge:0: depends on clean, which the module table does not allow"), output);
    assertTrue(
        output.contains(
            "game:0: uses net.fabricmc:fake-loader, a game coordinate outside the version modules"),
        output);
    assertTrue(
        output.contains("requires org.assemblyengine.clean, which the module table does not allow"),
        output);
    assertTrue(
        output.contains("requires net.fabricmc.loader, a game module outside the version modules"),
        output);
    assertTrue(
        output.contains(
            "noinfo/module-info.java:0: every module except the version modules needs a module-info.java"),
        output);
    assertTrue(output.contains("unlisted:0: module is not listed in the module table"), output);
    assertTrue(
        output.contains("module-table.txt:0: ghost is listed but is not a project of the build"),
        output);

    assertEquals(TaskOutcome.SUCCESS, result.task(":clean:moduleTableCheck").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, result.task(":version:moduleTableCheck").getOutcome());
  }

  @Test
  void selfTestFixturesDoNotPermitOtherUnlistedEdges() {
    var build = new NestedBuild(temp);
    moduleWithInfo(build, "fixtures", "apply(plugin = \"java-test-fixtures\")");
    moduleWithInfo(build, "foreign", "");

    moduleWithInfo(
        build,
        "self",
        "apply(plugin = \"java-test-fixtures\")\ndependencies { testImplementation(project(\":self\")) }");
    moduleWithInfo(build, "consumer", "dependencies { testImplementation(project(\":foreign\")) }");
    moduleWithInfo(
        build,
        "fixtureEdge",
        "apply(plugin = \"java-test-fixtures\")\ndependencies { add(\"testFixturesImplementation\", project(\":foreign\")) }");
    moduleWithInfo(
        build,
        "fixtureCompileOnly",
        "apply(plugin = \"java-test-fixtures\")\ndependencies { add(\"testFixturesCompileOnly\", project(\":foreign\")) }");
    moduleWithInfo(
        build,
        "fixtureApi",
        "apply(plugin = \"java-test-fixtures\")\ndependencies { add(\"testFixturesApi\", project(\":foreign\")) }");
    moduleWithInfo(
        build,
        "fixtureSelf",
        "apply(plugin = \"java-test-fixtures\")\ndependencies { add(\"testFixturesImplementation\", project(\":fixtureSelf\")) }");
    moduleWithInfo(
        build,
        "fixtureReader",
        "dependencies { testImplementation(testFixtures(project(\":fixtures\"))) }");
    build.writeInEngine(
        "module-table.txt",
        "fixtures:\nforeign:\nself:\nconsumer:\nfixtureEdge:\nfixtureCompileOnly:\nfixtureApi:\nfixtureSelf:\nfixtureReader:\n");

    BuildResult result = build.fails("moduleTableCheck", "--continue");
    String output = result.getOutput();

    assertEquals(TaskOutcome.SUCCESS, result.task(":fixtures:moduleTableCheck").getOutcome());
    assertTrue(
        output.contains("self:0: test code depends on self, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "consumer:0: test code depends on foreign, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "fixtureEdge:0: test code depends on foreign, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "fixtureCompileOnly:0: test code depends on foreign, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "fixtureApi:0: test code depends on foreign, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "fixtureSelf:0: test code depends on fixtureSelf, which the module table does not allow"),
        output);
    assertTrue(
        output.contains(
            "fixtureReader:0: test code depends on fixtures, which the module table does not allow"),
        output);
  }

  @Test
  void aRunOnAnUnchangedTreeIsUpToDateAndAnEditToAnyInputRerunsIt() {
    var build = new NestedBuild(temp);
    build.publishEmptyLibrary("net.fabricmc", "fake-loader");
    moduleWithInfo(build, "clean", "");
    build.writeInEngine("module-table.txt", "clean:\n");

    BuildResult first = build.succeeds(":clean:moduleTableCheck", "moduleTableList");
    assertEquals(
        TaskOutcome.SUCCESS,
        first.task(":clean:moduleTableCheck").getOutcome(),
        "the module's first run");
    assertEquals(
        TaskOutcome.SUCCESS, first.task(":moduleTableList").getOutcome(), "the list's first run");

    BuildResult second = build.succeeds(":clean:moduleTableCheck", "moduleTableList");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        second.task(":clean:moduleTableCheck").getOutcome(),
        "the module with nothing changed");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        second.task(":moduleTableList").getOutcome(),
        "the list with nothing changed");

    // A broken gate must break again on the next run, not pass because nothing changed since.
    build.writeInEngine("module-table.txt", "clean:\nghost:\n");
    for (String run : List.of("the first run after the edit", "a run after the failure")) {
      assertEquals(
          TaskOutcome.FAILED,
          build.fails("moduleTableList").task(":moduleTableList").getOutcome(),
          run);
    }

    build.writeInEngine("module-table.txt", "clean:\n");
    // Either outcome is right: the gate passed on exactly these bytes before, so Gradle may skip
    // it.
    TaskOutcome restored = build.succeeds("moduleTableList").task(":moduleTableList").getOutcome();
    assertTrue(
        restored == TaskOutcome.SUCCESS || restored == TaskOutcome.UP_TO_DATE,
        "a run after the table was put back: " + restored);

    build.writeInEngine(
        "clean/src/main/java/module-info.java",
        "module org.assemblyengine.clean { requires net.fabricmc.loader; }\n");
    for (String run : List.of("the first run after the edit", "a run after the failure")) {
      assertEquals(
          TaskOutcome.FAILED,
          build.fails(":clean:moduleTableCheck").task(":clean:moduleTableCheck").getOutcome(),
          run);
    }
  }

  // Gradle keeps the history of the last run that passed, so a gate that failed on a tree equal to
  // that run's would be skipped on the next plain run. The failure here comes from a file no input
  // declares, and `--rerun` forces the run that sees it, so no changed input explains a rerun.
  @Test
  void aGateThatFailedOnAnUnchangedTreeIsNotSkippedOnTheNextRun() throws IOException {
    var build = new NestedBuild(temp);
    moduleWithInfo(
        build,
        "clean",
        """
        tasks.matching { it.name == "moduleTableCheck" }.configureEach {
          // The check's own action has run when this one does, as the stamp's action is the last.
          actions.add(actions.size - 1, Action<Task> { if (project.rootProject.file("stop").exists()) throw GradleException("stopped") })
        }
        """);
    build.writeInEngine("module-table.txt", "clean:\n");
    String task = ":clean:moduleTableCheck";

    assertEquals(
        TaskOutcome.SUCCESS, build.succeeds(task).task(task).getOutcome(), "the first run");
    assertEquals(
        TaskOutcome.UP_TO_DATE,
        build.succeeds(task).task(task).getOutcome(),
        "a run with nothing changed");

    build.writeInEngine("stop", "Fail the gate.\n");
    assertEquals(
        TaskOutcome.FAILED, build.fails(task, "--rerun").task(task).getOutcome(), "the forced run");
    assertEquals(
        TaskOutcome.FAILED,
        build.fails(task).task(task).getOutcome(),
        "the plain run after the failure");

    Files.delete(temp.resolve("engine/stop"));
    assertEquals(
        TaskOutcome.SUCCESS,
        build.succeeds(task).task(task).getOutcome(),
        "the run once nothing stops it");
  }

  private static void moduleWithInfo(NestedBuild build, String name, String script) {
    build.module(name, script);
    build.writeInEngine(
        "%s/src/main/java/module-info.java".formatted(name),
        "module org.assemblyengine.%s {}\n".formatted(name));
  }
}
