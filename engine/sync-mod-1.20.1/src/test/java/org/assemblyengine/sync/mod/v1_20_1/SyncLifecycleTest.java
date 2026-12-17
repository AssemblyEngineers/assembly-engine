package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.assemblyengine.sync.core.SyncConfig;
import org.assemblyengine.sync.core.SyncServer;
import org.assemblyengine.sync.core.game.ItemDrops;
import org.assemblyengine.sync.protocol.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins that the mod refuses to start without a valid configuration: a missing file and a refused
/// one each stop the start with a message that says why, and never fall back to defaults. Also pins
/// that the game sees the writes of the restoration a start runs.
class SyncLifecycleTest {
  private static final String FILE = "assembly-sync.properties";

  @TempDir Path configDir;
  @TempDir Path worldDir;

  /// A server with one level, the overworld, whose world lives in the test's folder. The test makes
  /// it without a constructor, so the fields are set afterwards.
  static final class OneLevelServer extends DedicatedServer {
    ServerLevel level;
    Path root;

    OneLevelServer() {
      super(null, null, null, null, null, null, null, null);
    }

    @Override
    public ServerLevel getLevel(ResourceKey<Level> dimension) {
      return dimension.equals(Level.OVERWORLD) ? level : null;
    }

    @Override
    public Path getWorldPath(LevelResource resource) {
      return root;
    }
  }

  /// At startup, starting restores what a stop left unfinished, and the game keeps those writes
  /// from dropping items, so it has its hooks before the server starts. The test's start writes as
  /// a restoration does, with drops suppressed, through the hooks the mixins call, and only then
  /// starts the server.
  @Test
  void theGameHasItsHooksWhileTheServerStartsAndRestores() throws IOException {
    CellAccessTest.ReactingLevel level =
        CellAccessTest.doorAndTorchOnStone(SyncHooks::settingBlock, SyncHooks::keepsOut);
    OneLevelServer server = TicketsTest.allocate(OneLevelServer.class);
    server.level = level;
    server.root = worldDir;
    var game = new Game1201(server, "test", Map.of());
    var changing = new ArrayList<Position>();
    var config =
        new SyncConfig(
            "secret",
            0,
            "daily at 04:00",
            false,
            org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE);

    SyncServer sync =
        SyncLifecycle.start(
            game,
            () -> {
              game.writeCell(
                  "minecraft:overworld",
                  new Position(1, 5, 5),
                  CellAccessTest.content(CellAccessTest.AIR),
                  ItemDrops.SUPPRESS,
                  (at, held) -> changing.add(at));
              return SyncServer.start(game, config);
            });
    sync.close();

    assertEquals(List.of(), level.dropped);
    assertEquals(
        List.of(new Position(1, 6, 5), new Position(1, 7, 5), new Position(1, 5, 6)), changing);
  }

  @Test
  void aValidConfigurationIsRead() throws IOException {
    Files.writeString(configDir.resolve(FILE), "key=secret\nbackup_schedule=daily at 04:00\n");

    SyncConfig config = SyncLifecycle.readConfig(configDir);

    assertEquals(
        new SyncConfig(
            "secret",
            SyncConfig.DEFAULT_PORT,
            "daily at 04:00",
            false,
            org.assemblyengine.sync.protocol.ScratchBox.Absent.NONE),
        config);
  }

  @Test
  void aMissingFileStopsTheStartAndNamesTheFile() {
    var thrown =
        assertThrows(IllegalStateException.class, () -> SyncLifecycle.readConfig(configDir));

    assertTrue(
        thrown.getMessage().startsWith("Assembly sync refuses to start: "), thrown.getMessage());
    assertTrue(
        thrown.getMessage().contains(configDir.resolve(FILE).toString()), thrown.getMessage());
  }

  @Test
  void aRefusedConfigurationStopsTheStartWithTheReasonAndTheFile() throws IOException {
    Files.writeString(configDir.resolve(FILE), "key=secret\n");

    var thrown =
        assertThrows(IllegalStateException.class, () -> SyncLifecycle.readConfig(configDir));

    assertTrue(
        thrown.getMessage().startsWith("Assembly sync refuses to start: "), thrown.getMessage());
    assertTrue(thrown.getMessage().contains("backup_schedule"), thrown.getMessage());
    assertTrue(
        thrown.getMessage().contains(configDir.resolve(FILE).toString()), thrown.getMessage());
  }
}
