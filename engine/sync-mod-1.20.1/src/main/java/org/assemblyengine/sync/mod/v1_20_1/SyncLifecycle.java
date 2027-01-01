package org.assemblyengine.sync.mod.v1_20_1;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.server.MinecraftServer;
import org.assemblyengine.sync.core.SyncConfig;
import org.assemblyengine.sync.core.SyncServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// Starts the sync server once the dedicated server is up and stops it before the server stops.
///
/// The mod refuses to start without a valid configuration: the configuration is read when the mod
/// is initialized, before the world loads, and again when the server starts, so a file edited in
/// between cannot start a server that was never checked.
final class SyncLifecycle {
  /// The id the mod declares in `fabric.mod.json`.
  static final String MOD_ID = "assembly_sync";

  private static final String CONFIG_FILE = "assembly-sync.properties";
  private static final String REFUSES = "Assembly sync refuses to start: ";
  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final AtomicReference<Runnable> STOP = new AtomicReference<>(() -> {});

  private SyncLifecycle() {}

  /// Reads the configuration from the game's config directory, failing when the file is missing or
  /// declares too little.
  static SyncConfig readConfig() {
    return readConfig(FabricLoader.getInstance().getConfigDir());
  }

  /// Reads the configuration from a directory, failing when the file is missing or declares too
  /// little.
  static SyncConfig readConfig(Path configDir) {
    Path file = configDir.resolve(CONFIG_FILE);
    if (!Files.isRegularFile(file)) {
      throw new IllegalStateException(
          REFUSES
              + "there is no configuration file at "
              + file
              + ". It must declare `key` and `backup_schedule`.");
    }

    SyncConfig.Result result;
    try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
      result = SyncConfig.read(reader);
    } catch (IOException e) {
      throw new UncheckedIOException("could not read " + file, e);
    }

    if (result instanceof SyncConfig.Loaded loaded) {
      return loaded.config();
    }
    throw new IllegalStateException(
        REFUSES + ((SyncConfig.Refused) result).reason() + " File: " + file);
  }

  /// Starts answering on the loopback address once the server has loaded its world.
  static void start(MinecraftServer server) {
    SyncConfig config = readConfig();
    var game = new Game1201(server, modVersion(), loadedMods());

    try {
      SyncServer sync = start(game, () -> SyncServer.start(game, config));
      STOP.set(sync::close);
      LOG.info("Assembly sync listens on {}", sync.address());
    } catch (IOException e) {
      throw new UncheckedIOException(REFUSES + "it could not listen on port " + config.port(), e);
    }
  }

  /// Starts the sync server of a game with the game's hooks in place. Starting restores every
  /// transaction a stop left unfinished before it opens the port, and the game must see those
  /// writes too: it keeps them from dropping items. So the game takes its hooks before the server
  /// starts, and the fence, which the server makes, after.
  static SyncServer start(Game1201 game, Starting starting) throws IOException {
    SyncHooks.attach(game);

    SyncServer sync = starting.start();
    SyncHooks.fence(sync.fence());
    return sync;
  }

  /// Starts a sync server, restoring what a stop left unfinished first.
  interface Starting {
    /// Starts the server.
    ///
    /// @throws IOException when the journal cannot be read or the port cannot be bound
    SyncServer start() throws IOException;
  }

  /// Stops answering, if the server was started.
  static void stop() {
    STOP.getAndSet(() -> {}).run();
  }

  /// The version the loader reports for this mod.
  private static String modVersion() {
    ModContainer mod =
        FabricLoader.getInstance()
            .getModContainer(MOD_ID)
            .orElseThrow(
                () -> new IllegalStateException("the loader does not know the mod " + MOD_ID));
    return mod.getMetadata().getVersion().getFriendlyString();
  }

  /// Every loaded mod by id with its version. A library a mod carries inside its jar is not a mod
  /// of the server, and `java` is the runtime, not a mod.
  private static Map<String, String> loadedMods() {
    var mods = new LinkedHashMap<String, String>();
    for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
      String id = mod.getMetadata().getId();
      if (mod.getContainingMod().isEmpty() && !id.equals("java")) {
        mods.put(id, mod.getMetadata().getVersion().getFriendlyString());
      }
    }
    return mods;
  }
}
