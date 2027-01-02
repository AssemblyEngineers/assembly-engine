package org.assemblyengine.logging;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The log folder follows each system's custom and never depends on the folder a program starts in.
final class LogFolderTest {
  @TempDir Path home;

  @Test
  void followsTheCustomOfEachSystem() {
    assertEquals(
        Optional.of(home.resolve("Library/Logs/Assembly Engine")), folder("Mac OS X", Map.of()));
    assertEquals(
        Optional.of(home.resolve("AppData/Local/Assembly Engine/Logs")),
        folder("Windows 11", Map.of()));
    assertEquals(
        Optional.of(home.resolve(".local/state/assembly-engine/logs")), folder("Linux", Map.of()));
  }

  @Test
  void usesTheFoldersTheUserChose() {
    Path chosen = home.resolve("chosen");
    assertEquals(
        Optional.of(chosen.resolve("Assembly Engine/Logs")),
        folder("Windows 11", Map.of("LOCALAPPDATA", chosen.toString())));
    assertEquals(
        Optional.of(chosen.resolve("assembly-engine/logs")),
        folder("Linux", Map.of("XDG_STATE_HOME", chosen.toString())));
    assertEquals(
        Optional.of(home.resolve(".local/state/assembly-engine/logs")),
        folder("Linux", Map.of("XDG_STATE_HOME", "relative")));
  }

  @Test
  void hasNoFolderWithoutAHome() {
    for (String system : new String[] {"Mac OS X", "Windows 11", "Linux"}) {
      assertEquals(
          Optional.empty(), LogFolder.of("Assembly Engine", system, Path.of("?a"), Map.of()));
    }
  }

  @Test
  void passesOverAChosenFolderThatCannotBeAPath() {
    assertEquals(
        folder("Windows 11", Map.of()), folder("Windows 11", Map.of("LOCALAPPDATA", "/a\0b")));
    assertEquals(folder("Linux", Map.of()), folder("Linux", Map.of("XDG_STATE_HOME", "/a\0b")));
  }

  private Optional<Path> folder(String system, Map<String, String> env) {
    return LogFolder.of("Assembly Engine", system, home, env);
  }
}
