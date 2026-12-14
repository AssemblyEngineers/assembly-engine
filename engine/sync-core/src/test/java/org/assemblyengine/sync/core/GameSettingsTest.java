package org.assemblyengine.sync.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.junit.jupiter.api.Test;

/// Pins that the settings a game reports keep the forceloaded chunks as they were given, in the
/// order the game gave the dimensions, whatever the game does with its own collections afterwards.
class GameSettingsTest {
  private static final ChunkPos ORIGIN = new ChunkPos(0, 0);
  private static final ChunkPos NEXT = new ChunkPos(1, 0);

  @Test
  void keepsTheDimensionsInTheOrderTheGameGaveThem() {
    var given = new LinkedHashMap<String, List<ChunkPos>>();
    given.put(FakeGame.NETHER, List.of(ORIGIN));
    given.put(FakeGame.OVERWORLD, List.of(NEXT));

    var settings = new GameSettings(3, true, given, true);

    assertEquals(
        List.of(FakeGame.NETHER, FakeGame.OVERWORLD), List.copyOf(settings.forceloaded().keySet()));
  }

  @Test
  void isNotChangedByTheGameChangingWhatItGave() {
    var chunks = new ArrayList<>(List.of(ORIGIN));
    var given = new LinkedHashMap<String, List<ChunkPos>>();
    given.put(FakeGame.OVERWORLD, chunks);
    var settings = new GameSettings(3, true, given, true);

    chunks.add(NEXT);
    given.clear();

    assertEquals(List.of(ORIGIN), settings.forceloaded().get(FakeGame.OVERWORLD));
  }

  @Test
  void refusesToHaveItsChunksChanged() {
    var settings = new GameSettings(3, true, new LinkedHashMap<>(), true);

    assertThrows(
        UnsupportedOperationException.class,
        () -> settings.forceloaded().put(FakeGame.OVERWORLD, List.of(ORIGIN)));
  }
}
