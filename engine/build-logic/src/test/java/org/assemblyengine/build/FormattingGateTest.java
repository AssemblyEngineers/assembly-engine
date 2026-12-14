package org.assemblyengine.build;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks that unformatted code fails `spotlessCheck` and that `spotlessApply` repairs it.
class FormattingGateTest {
  @TempDir Path temp;

  @Test
  void unformattedCodeFailsTheCheckAndTheApplyTaskRepairsIt() throws IOException {
    var build = new NestedBuild(temp);
    build.module("types", "");
    String file = "types/src/main/java/org/assemblyengine/types/Messy.java";
    build.writeInEngine(
        file,
        "package org.assemblyengine.types;\n\n/// Messy.\npublic final class Messy {\n      private Messy()   {}\n}\n");

    var failure = build.fails(":types:spotlessCheck");
    assertTrue(failure.getOutput().contains("spotlessJavaCheck"), failure.getOutput());
    assertTrue(failure.getOutput().contains("Messy.java"), failure.getOutput());

    build.succeeds(":types:spotlessApply");
    String formatted =
        Files.readString(temp.resolve("engine").resolve(file), StandardCharsets.UTF_8);
    assertTrue(formatted.contains("  private Messy() {}"), formatted);
    build.succeeds(":types:spotlessCheck");
  }
}
