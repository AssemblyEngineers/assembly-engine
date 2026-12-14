package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that a report runs both test suites and includes their distinct execution data.
class CoverageReportTest {
  @TempDir Path temp;

  @Test
  void reportIncludesBothSuites() throws Exception {
    var build = new NestedBuild(temp);
    build.module("covered", "");
    build.writeInEngine(
        "covered/src/main/java/org/assemblyengine/covered/Subject.java",
        """
        package org.assemblyengine.covered;
        /// Two independent paths for the test suites.
        public class Subject {
          /// The unit path.
          public static int unit() { return 1; }
          /// The conformance path.
          public static int contract() { return 2; }
        }
        """);
    for (String suite : new String[] {"test", "conformance"}) {
      String method = suite.equals("test") ? "unit" : "contract";
      build.writeInEngine(
          "covered/src/" + suite + "/java/org/assemblyengine/covered/SubjectTest.java",
          """
          package org.assemblyengine.covered;
          import static org.junit.jupiter.api.Assertions.assertTrue;
          import org.junit.jupiter.api.Test;
          /// Exercises one path.
          class SubjectTest {
            @Test void exercisesPath() { assertTrue(Subject.%s() > 0); }
          }
          """
              .formatted(method));
    }

    var result = build.succeeds(":covered:jacocoTestReport");
    assertEquals(TaskOutcome.SUCCESS, result.task(":covered:test").getOutcome());
    assertEquals(TaskOutcome.SUCCESS, result.task(":covered:conformance").getOutcome());

    String xml =
        Files.readString(
            temp.resolve("engine/covered/build/reports/jacoco/test/jacocoTestReport.xml"));
    assertTrue(
        xml.contains(
            "name=\"unit\" desc=\"()I\" line=\"5\"><counter type=\"INSTRUCTION\" missed=\"0\""),
        xml);
    assertTrue(
        xml.contains(
            "name=\"contract\" desc=\"()I\" line=\"7\"><counter type=\"INSTRUCTION\" missed=\"0\""),
        xml);
    assertTrue(
        Files.exists(temp.resolve("engine/covered/build/reports/jacoco/test/html/index.html")));
  }
}
