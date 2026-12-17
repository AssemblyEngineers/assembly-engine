package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.store.SnapshotStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Checks the stored inputs that planning reads before compiling.
class StoredInputsTest {
  @TempDir Path site;

  @Test
  void registryIoFaultSurfacesAfterSnapshotRefusal() throws IOException {
    Files.createDirectories(site.resolve(".ae/registry/bbbb.json"));

    EngineIoException fault =
        assertThrows(
            EngineIoException.class,
            () ->
                StoredInputs.load(
                    new SnapshotStore(site), new DigestPrefix("aaaa"), new DigestPrefix("bbbb")));

    assertEquals(".ae/registry/bbbb.json", fault.path());
  }

  @Test
  void snapshotIoFaultSurfacesBeforeRegistryIoFault() throws IOException {
    // A snapshot selector names only a file named by a whole digest.
    String snapshot = ".ae/snapshots/" + "a".repeat(64) + ".json";
    Files.createDirectories(site.resolve(snapshot));
    Files.createDirectories(site.resolve(".ae/registry/bbbb.json"));

    EngineIoException fault =
        assertThrows(
            EngineIoException.class,
            () ->
                StoredInputs.load(
                    new SnapshotStore(site), new DigestPrefix("aaaa"), new DigestPrefix("bbbb")));

    assertEquals(snapshot, fault.path());
  }
}
