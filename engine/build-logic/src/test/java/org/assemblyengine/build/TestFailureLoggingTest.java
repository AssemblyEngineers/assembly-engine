package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that test failures leave actionable diagnostics in the build console.
class TestFailureLoggingTest {
  @TempDir Path temp;

  @Test
  void reportsPrimaryCauseAndSuppressedFailure() {
    var build = new NestedBuild(temp);
    build.module("example", "");
    build.writeInEngine(
        "example/src/test/java/example/FailureTest.java",
        """
        package example;
        import org.junit.jupiter.api.Test;
        /// Produces a failure with shutdown diagnostics.
        class FailureTest {
          @Test void fails() {
            var cause = cause();
            var failure = new IllegalStateException("primary failure", cause);
            failure.addSuppressed(shutdown());
            throw failure;
          }
          private RuntimeException cause() {
            return new RuntimeException("nested cause");
          }
          private RuntimeException shutdown() {
            return new RuntimeException("shutdown failure");
          }
        }
        """);

    var result = build.fails(":example:test");
    assertEquals(TaskOutcome.FAILED, result.task(":example:test").getOutcome());
    String output = result.getOutput();
    assertTrue(output.contains("primary failure"), output);
    assertTrue(output.contains("FailureTest.fails(FailureTest.java:"), output);
    assertTrue(output.contains("nested cause"), output);
    assertTrue(output.contains("FailureTest.cause(FailureTest.java:"), output);
    assertTrue(output.contains("Suppressed: java.lang.RuntimeException: shutdown failure"), output);
    assertTrue(output.contains("FailureTest.shutdown(FailureTest.java:"), output);
  }
}
