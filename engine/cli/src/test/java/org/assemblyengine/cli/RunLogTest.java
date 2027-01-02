package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.InstantSource;
import java.util.Map;
import org.assemblyengine.logging.LogFolder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.event.Level;

/// Where the log file of `ae` goes, and how it is turned off.
class RunLogTest {
  private static final InstantSource CLOCK = InstantSource.fixed(Instant.EPOCH);

  @Test
  void theFileIsOnUnlessTheEnvironmentTurnsItOff() {
    var settings = RunLog.settings(Map.of(), CLOCK).orElseThrow();

    assertEquals(LogFolder.of("Assembly Engine").orElseThrow(), settings.folder());
    assertEquals("ae", settings.filePrefix());
    assertEquals(Level.INFO, settings.level());
    assertSame(CLOCK, settings.clock());
  }

  @ParameterizedTest
  @ValueSource(strings = {"off", "OFF"})
  void theEnvironmentTurnsTheFileOff(String value) {
    assertTrue(RunLog.settings(Map.of("AE_LOG", value), CLOCK).isEmpty());
  }

  @Test
  void aHomeFolderThatCannotBeAPathLeavesTheFileOut() {
    String home = System.getProperty("user.home");
    System.setProperty("user.home", "/home/a\0b");
    try {
      assertTrue(RunLog.settings(Map.of(), CLOCK).isEmpty());
    } finally {
      System.setProperty("user.home", home);
    }
  }

  @Test
  void theStatusOfTheWorkIsReturned() {
    assertEquals(4, RunLog.record(CLOCK, () -> 4));
  }
}
