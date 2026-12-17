package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import org.assemblyengine.sync.core.SyncConfig;
import org.assemblyengine.sync.core.SyncServer;
import org.assemblyengine.sync.core.game.GameAccess;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Refusal;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.assemblyengine.sync.protocol.ScratchBox;

/// Sends an actual storage failure through the snapshot HTTP boundary without a world or server.
final class StorageRouteChecks {
  private StorageRouteChecks() {}

  /// The adapter supplies only metadata and delegates the record read to transformed storage.
  static void run(
      Path journal, Supplier<Optional<CompoundTag>> read, Class<? extends Throwable> causeType)
      throws Exception {
    var retained = new AtomicReference<IllegalStateException>();
    GameAccess game =
        (GameAccess)
            Proxy.newProxyInstance(
                GameAccess.class.getClassLoader(),
                new Class<?>[] {GameAccess.class},
                (proxy, method, arguments) ->
                    switch (method.getName()) {
                      case "journalDirectory" -> journal;
                      case "onServerThread" -> {
                        try {
                          yield ((Supplier<?>) arguments[0]).get();
                        } catch (IllegalStateException failure) {
                          retained.set(failure);
                          throw failure;
                        }
                      }
                      case "dimensions" ->
                          List.of(new Info.Dimension("minecraft:overworld", 0, 16));
                      case "gameTime" -> 1L;
                      case "recordOf" -> ChunkStore.classify(read, 513);
                      default ->
                          throw new AssertionError(
                              "Unexpected game operation: " + method.getName());
                    });

    var config = new SyncConfig("snapshot-key", 0, "daily", false, ScratchBox.Absent.NONE);
    try (SyncServer server = SyncServer.start(game, config)) {
      URI uri =
          URI.create(
              "http://127.0.0.1:"
                  + server.address().getPort()
                  + "/v1/snapshot?dimension=minecraft:overworld&cx=0&cz=0&count_x=1&count_z=1");
      var request =
          HttpRequest.newBuilder(uri).header("Authorization", "Bearer snapshot-key").GET().build();
      var response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());

      assertEquals(500, response.statusCode());

      var expected =
          new Refusal(
              RefusalCode.FAULT,
              "An invariant of the mod broke: A saved chunk could not be read",
              List.of(),
              0);

      assertEquals(new String(expected.toBytes(), StandardCharsets.UTF_8), response.body());
      assertTrue(response.body().contains("\"code\":\"fault\""), response.body());
      assertFalse(response.body().contains(journal.getParent().toString()), response.body());
      assertFalse(response.body().contains("r.0.0.mca"), response.body());
      assertInstanceOf(causeType, retained.get().getCause().getCause());
    }
  }
}
