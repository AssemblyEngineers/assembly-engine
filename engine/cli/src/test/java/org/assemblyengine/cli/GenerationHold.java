package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/// Pauses the component callback at the boundary shared by the tool and solver fixtures.
final class GenerationHold implements AutoCloseable {
  private static final String PROPERTY = "assembly.generationHold";
  private final Path hold;
  private final String prior;

  GenerationHold(Path root) throws IOException {
    hold = Files.writeString(root.resolve("generation-hold"), "hold");
    prior = System.setProperty(PROPERTY, hold.toString());
  }

  void awaitCallback() throws IOException, InterruptedException {
    Path marker = hold.resolveSibling("generation-waiting");
    assertTrue(
        CallbackMarker.await(marker, () -> false), () -> "Callback did not create " + marker);
  }

  void release() throws IOException {
    Files.deleteIfExists(hold);
  }

  @Override
  public void close() throws IOException {
    try {
      release();
    } finally {
      if (prior == null) System.clearProperty(PROPERTY);
      else System.setProperty(PROPERTY, prior);
    }
  }
}
