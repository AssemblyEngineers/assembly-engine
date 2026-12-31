package org.assemblyengine.engine.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.assemblyengine.engine.core.EngineIoException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Rollback must remove its own files even when a concurrent writer has replaced another.
class WorldCreationTest {
  @Test
  void preservesAReplacementDuringFailedCreation(@TempDir Path root) throws IOException {
    Path store = Files.createDirectory(root.resolve(".ae-world"));
    Path format = Files.writeString(store.resolve("format.json"), "partial");
    Path assembly = Files.createDirectory(root.resolve("bay"));
    var created =
        List.of(
            WorldCreation.Created.claim(store),
            WorldCreation.Created.claim(assembly),
            WorldCreation.Created.claim(format));
    Path replacement = Files.writeString(root.resolve("new"), "other writer");
    Files.move(replacement, format, StandardCopyOption.REPLACE_EXISTING);

    var failure =
        assertThrows(EngineIoException.class, () -> WorldCreation.removeCreated(root, created));
    assertEquals(".ae-world/format.json", failure.path());
    assertEquals("other writer", Files.readString(format));
    assertFalse(Files.exists(assembly));
  }
}
