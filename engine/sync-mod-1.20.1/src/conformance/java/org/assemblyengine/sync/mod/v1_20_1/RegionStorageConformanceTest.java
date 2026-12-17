package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.util.thread.StrictQueue;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.storage.ChunkStorage;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.storage.LevelResource;
import org.assemblyengine.sync.core.SyncConfig;
import org.assemblyengine.sync.core.SyncServer;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.ScratchBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Exercises queued records through game storage and the production snapshot route.
class RegionStorageConformanceTest {
  @TempDir Path folder;

  @BeforeAll
  static void bootstrapTheGame() {
    SharedConstants.tryDetectVersion();
    Bootstrap.bootStrap();
  }

  @Test
  void everyRegionStorageScenarioExercisesTheSnapshotRoute() throws Exception {
    Path fixtures =
        Path.of("..", "conformance", "fixtures", "sync-protocol", "region-storage.json");
    var scenarios =
        JsonParser.parseString(Files.readString(fixtures))
            .getAsJsonObject()
            .getAsJsonArray("scenarios");

    assertFalse(scenarios.isEmpty());

    for (var value : scenarios) {
      var scenario = value.getAsJsonObject();
      String name = scenario.get("case").getAsString();
      Path root = folder.resolve(name);
      Path file = root.resolve("region").resolve("r.0.0.mca");
      Files.createDirectories(file.getParent());
      Files.write(file, new byte[scenario.get("region_bytes").getAsInt()]);
      writeEntry(file, 0, scenario.get("table_entry").getAsString());

      if (scenario.has("neighbor_table_entry")) {
        writeEntry(file, 1, scenario.get("neighbor_table_entry").getAsString());
      }

      byte[] before = Files.readAllBytes(file);

      try (var storage = new ChunkStorage(file.getParent(), null, false)) {
        Object worker = field(ChunkStorage.class, "worker").get(storage);
        var originalMailbox = (ProcessorMailbox<?>) field(IOWorker.class, "mailbox").get(worker);
        originalMailbox.close();
        field(IOWorker.class, "mailbox").set(worker, new ReadMailbox());
        queue(worker, 0, scenario.get("storage_record").getAsString());
        if (scenario.has("neighbor_storage_record")) {
          queue(worker, 1, scenario.get("neighbor_storage_record").getAsString());
        }

        CountingMap map = allocate(CountingMap.class);
        map.storage = storage;
        map.reads = new AtomicInteger();
        GameAccess game = game(root, scenario, map);

        String status = snapshotStatus(game);

        assertEquals(scenario.get("expected_status").getAsString(), status, name);
        assertEquals(scenario.get("storage_reads").getAsInt(), map.reads.get(), name);
        assertArrayEquals(before, Files.readAllBytes(file), name);
      }
    }
  }

  private static void writeEntry(Path file, int x, String value) throws IOException {
    try (var out = new RandomAccessFile(file.toFile(), "rw")) {
      out.seek(x * (long) Integer.BYTES);
      out.writeInt((int) Long.parseLong(value, 16));
    }
  }

  /// Seeds the game's pending-save table without scheduling a save to the fixture's file.
  private static void queue(Object worker, int x, String status) throws Exception {
    var tag = new CompoundTag();
    tag.putString("Status", status.equals("full") ? "minecraft:full" : "minecraft:features");
    tag.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());

    Class<?> pending = Class.forName(IOWorker.class.getName() + "$PendingStore");
    var constructor = pending.getDeclaredConstructor(CompoundTag.class);
    constructor.setAccessible(true);
    Object record = constructor.newInstance(status.equals("absent") ? null : tag);

    // Map.put is invoked reflectively because the game's pending-record type is private.
    Object writes = field(IOWorker.class, "pendingWrites").get(worker);
    Map.class
        .getMethod("put", Object.class, Object.class)
        .invoke(writes, new ChunkPos(x, 0), record);
  }

  /// Binds record reads to the real store; cell contents and thread scheduling are fixture inputs.
  private static GameAccess game(Path root, JsonObject scenario, CountingMap map) throws Exception {
    Source source = allocate(Source.class);
    source.loaded = allocate(LevelChunk.class);
    source.scenario = scenario;
    field(ServerChunkCache.class, "chunkMap").set(source, map);

    World level = allocate(World.class);
    level.source = source;

    Server server = allocate(Server.class);
    server.root = root;
    server.level = level;
    var store = new ChunkStore(server, (world, x, z) -> Optional.empty());
    var binding = new Game1201(server, "fixture", Map.of());
    field(Game1201.class, "chunks").set(binding, store);

    return (GameAccess)
        Proxy.newProxyInstance(
            GameAccess.class.getClassLoader(),
            new Class<?>[] {GameAccess.class},
            (proxy, method, arguments) ->
                switch (method.getName()) {
                  case "onServerThread" -> ((Supplier<?>) arguments[0]).get();
                  case "gameTime" -> 0L;
                  case "journalDirectory" -> root.resolve("journal");
                  case "dimensions" -> List.of(new Info.Dimension("minecraft:overworld", 0, 16));
                  case "recordOf" -> method.invoke(binding, arguments);
                  case "readChunk" -> {
                    var air = new Content.Plain("minecraft:air", Map.of());
                    var accept = Consumer.class.getMethod("accept", Object.class);

                    for (int cell = 0; cell < 16 * 16 * 16; cell++) {
                      accept.invoke(arguments[2], air);
                    }
                    // A dimension 16 layers tall holds 64 biome cells.
                    for (int cell = 0; cell < 4 * 16; cell++) {
                      accept.invoke(arguments[3], "minecraft:plains");
                    }

                    yield true;
                  }
                  default -> throw new AssertionError("Unexpected game call: " + method.getName());
                });
  }

  private static String snapshotStatus(GameAccess game) throws Exception {
    var config = new SyncConfig("fixture-key", 0, "fixture", false, ScratchBox.Absent.NONE);
    try (SyncServer server = SyncServer.start(game, config)) {
      var target =
          URI.create(
              "http://127.0.0.1:"
                  + server.address().getPort()
                  + "/v1/snapshot?dimension=minecraft%3Aoverworld&cx=0&cz=0&count_x=1&count_z=1");
      var request =
          HttpRequest.newBuilder(target).header("Authorization", "Bearer fixture-key").build();
      var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

      assertEquals(200, response.statusCode(), response.body());

      return JsonParser.parseString(response.body())
          .getAsJsonObject()
          .getAsJsonArray("chunks")
          .get(0)
          .getAsJsonObject()
          .get("status")
          .getAsString();
    }
  }

  private static Field field(Class<?> owner, String name) throws NoSuchFieldException {
    Field field = owner.getDeclaredField(name);
    field.setAccessible(true);

    return field;
  }

  private static <T> T allocate(Class<T> type) {
    try {
      Field field = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
      field.setAccessible(true);
      Object unsafe = field.get(null);

      return type.cast(
          unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, type));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  /// A chunk source that holds the fixture's ready chunks without loading or generating terrain.
  static final class Source extends ServerChunkCache {
    LevelChunk loaded;
    JsonObject scenario;

    Source() {
      super(null, null, null, null, null, null, 0, 0, false, null, null, null);
    }

    @Override
    public LevelChunk getChunkNow(int x, int z) {
      if (x == 0 && z == 0) {
        return scenario.get("held").getAsBoolean() ? loaded : null;
      }

      boolean queuedNeighbor = scenario.has("neighbor_table_entry");
      boolean unavailable = queuedNeighbor ? x == 1 && z == 0 : x == -1 && z == -1;
      if (unavailable && !scenario.get("neighbors_full").getAsBoolean()) {
        return null;
      }

      return loaded;
    }
  }

  /// Counts storage reads while leaving the game's queued-record lookup unchanged.
  static final class CountingMap extends ChunkMap {
    ChunkStorage storage;
    AtomicInteger reads;

    CountingMap() {
      super(null, null, null, null, null, null, null, null, null, null, null, 0, false);
    }

    @Override
    public CompletableFuture<Optional<CompoundTag>> read(ChunkPos at) {
      reads.incrementAndGet();
      return storage.read(at);
    }
  }

  /// Runs storage reads immediately and holds background saves so queued data cannot race to disk.
  static final class ReadMailbox extends ProcessorMailbox<StrictQueue.IntRunnable> {
    ReadMailbox() {
      super(new StrictQueue.FixedPriorityQueue(3), Runnable::run, "fixture-storage");
    }

    @Override
    public void tell(StrictQueue.IntRunnable task) {
      int background = 1;
      if (task.getPriority() != background) {
        task.run();
      }
    }
  }

  /// A level supplying the held chunk source.
  static final class World extends ServerLevel {
    ServerChunkCache source;

    World() {
      super(null, null, null, null, null, null, null, false, 0L, List.of(), false, null);
    }

    @Override
    public ServerChunkCache getChunkSource() {
      return source;
    }

    @Override
    public ResourceKey<Level> dimension() {
      return Level.OVERWORLD;
    }
  }

  /// A server rooted at a scenario's region file.
  static final class Server extends DedicatedServer {
    Path root;
    ServerLevel level;

    Server() {
      super(null, null, null, null, null, null, null, null);
    }

    @Override
    public Path getWorldPath(LevelResource resource) {
      return root;
    }

    @Override
    public ServerLevel getLevel(ResourceKey<Level> dimension) {
      return level;
    }
  }
}
