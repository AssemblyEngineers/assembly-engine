package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.FileChannel;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.zip.GZIPOutputStream;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.assemblyengine.sync.core.game.ChunkRecord;

/// Exercises storage after Fabric has applied the mod's actual mixin configuration.
final class StorageProvenanceChecks {
  private StorageProvenanceChecks() {}

  /// Checks damaged NBT through the worker future rather than a replacement decode helper.
  static void run(String directory) throws Exception {
    SharedConstants.tryDetectVersion();
    Path root = Path.of(directory);

    malformedAndOperationalReads(root.resolve("records"));
    recordEncodings(root.resolve("encodings"));
    parserRejections(root.resolve("parser"));
    StorageOrderingChecks.run(root.resolve("queued"));
    externalRecords(root.resolve("external"));
    rawExternalFailures(root.resolve("raw"));
    headerInspection(root.resolve("headers"));

    System.out.println("Storage provenance checks passed");
  }

  /// Contrasts damaged NBT with a real closed storage channel and its HTTP fault.
  private static void malformedAndOperationalReads(Path folder) throws Exception {
    Files.createDirectories(folder);
    Path region = folder.resolve("r.0.0.mca");
    writeRecord(region, 3, new byte[] {0});

    try (IOWorker worker = worker(folder)) {
      var position = new ChunkPos(0, 0);
      CompletionException failure =
          assertThrows(CompletionException.class, () -> worker.loadAsync(position).join());
      assertInstanceOf(SavedRecordDecoding.MalformedRecord.class, failure.getCause());
      assertEquals(0, ChunkStore.savedRecord(worker.loadAsync(position)).orElseThrow().size());

      Field cache = field(RegionFileStorage.class, "regionCache");
      Object storage = field(IOWorker.class, "storage").get(worker);
      var regions = (Long2ObjectLinkedOpenHashMap<?>) cache.get(storage);
      RegionFile cached = (RegionFile) regions.get(0L);
      Field channelField = field(RegionFile.class, "file");
      ((FileChannel) channelField.get(cached)).close();

      try {
        IllegalStateException fault =
            assertThrows(
                IllegalStateException.class,
                () -> ChunkStore.savedRecord(worker.loadAsync(position)));
        assertInstanceOf(ClosedChannelException.class, fault.getCause().getCause());

        StorageRouteChecks.run(
            folder.resolve("journal"),
            () -> ChunkStore.savedRecord(worker.loadAsync(position)),
            ClosedChannelException.class);
      } finally {
        channelField.set(
            cached, FileChannel.open(region, StandardOpenOption.READ, StandardOpenOption.WRITE));
      }
    }
  }

  static IOWorker worker(Path folder) throws ReflectiveOperationException {
    var constructor =
        IOWorker.class.getDeclaredConstructor(Path.class, boolean.class, String.class);
    constructor.setAccessible(true);

    return constructor.newInstance(folder, false, "snapshot-provenance");
  }

  static Field field(Class<?> owner, String name) throws NoSuchFieldException {
    Field field = owner.getDeclaredField(name);
    field.setAccessible(true);

    return field;
  }

  /// Gzip, deflate and uncompressed records keep both healthy and damaged content semantics.
  private static void recordEncodings(Path root) throws Exception {
    for (int version : List.of(1, 2, 3)) {
      Path folder = root.resolve(Integer.toString(version));
      Files.createDirectories(folder);
      Path region = folder.resolve("r.0.0.mca");
      var encoded = new ByteArrayOutputStream();
      var tag = new CompoundTag();
      tag.putString("Status", "minecraft:full");
      tag.putIntArray("ints", new int[] {-1, Integer.MIN_VALUE, 0});
      tag.putLongArray("longs", new long[] {-1, Long.MIN_VALUE, 0});
      tag.putByteArray("bytes", new byte[] {-1, Byte.MIN_VALUE, 0});

      try (var output = new DataOutputStream(RegionFileVersion.fromId(version).wrap(encoded))) {
        NbtIo.write(tag, output);
      }

      writeRecord(region, version, encoded.toByteArray());
      try (IOWorker worker = worker(folder)) {
        var position = new ChunkPos(0, 0);
        assertEquals(
            ChunkRecord.FULL,
            ChunkStore.recordOf(
                region, 0, 0, () -> ChunkStore.savedRecord(worker.loadAsync(position))));

        byte[] damaged = version == 3 ? new byte[] {10, 0, 0, 1} : new byte[] {0};
        writeRecord(region, version, damaged);
        assertEquals(
            ChunkRecord.UNREADABLE,
            ChunkStore.recordOf(
                region, 0, 0, () -> ChunkStore.savedRecord(worker.loadAsync(position))));
      }
    }
  }

  /// Content checks which the game raises as unchecked exceptions still mean damaged NBT.
  private static void parserRejections(Path root) throws Exception {
    List<byte[]> cases =
        List.of(
            negativeArray(7),
            negativeArray(11),
            negativeArray(12),
            new byte[] {10, 0, 0, 9, 0, 0, 1, -1, -1, -1, -1},
            new byte[] {10, 0, 0, 9, 0, 0, 0, 0, 0, 0, 1},
            excessiveNesting(10),
            excessiveNesting(9));

    for (int index = 0; index < cases.size(); index++) {
      Path folder = root.resolve(Integer.toString(index));
      Files.createDirectories(folder);
      Path region = folder.resolve("r.0.0.mca");
      writeRecord(region, 3, cases.get(index));
      try (IOWorker worker = worker(folder)) {
        var position = new ChunkPos(0, 0);
        CompletionException rejected =
            assertThrows(CompletionException.class, () -> worker.loadAsync(position).join());
        assertInstanceOf(SavedRecordDecoding.MalformedRecord.class, rejected.getCause());
        assertEquals(
            ChunkRecord.UNREADABLE,
            ChunkStore.recordOf(
                region, 0, 0, () -> ChunkStore.savedRecord(worker.loadAsync(position))));
      }
    }
  }

  private static byte[] negativeArray(int type) {
    return new byte[] {10, 0, 0, (byte) type, 0, 0, -1, -1, -1, -1};
  }

  /// Encodes just enough nested content to hit the game's explicit depth rejection.
  private static byte[] excessiveNesting(int type) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var output = new DataOutputStream(bytes)) {
      output.writeByte(10);
      output.writeUTF("");

      if (type == 9) {
        output.writeByte(9);
        output.writeUTF("");
      }

      for (int depth = 0; depth < 514; depth++) {
        output.writeByte(type);
        if (type == 10) {
          output.writeUTF("");
        } else {
          output.writeInt(1);
        }
      }
    }

    return bytes.toByteArray();
  }

  /// Writes a complete offset table and a deliberately chosen encoded record as a file fixture.
  static void writeRecord(Path region, int version, byte[] data) throws IOException {
    var bytes = ByteBuffer.allocate(12288);
    bytes.putInt(0, 513);
    bytes.putInt(8192, data.length + 1);
    bytes.put(8196, (byte) version);
    bytes.position(8197);
    bytes.put(data);

    Files.write(region, bytes.array());
  }

  /// Exercises compression setup, missing external data and a real attribute lookup failure.
  private static void externalRecords(Path folder) throws Exception {
    Files.createDirectories(folder);
    Path region = folder.resolve("r.0.0.mca");
    Path external = folder.resolve("c.0.0.mcc");
    writeRecord(region, 129, new byte[0]);
    Files.write(external, new byte[] {0});
    try (IOWorker worker = worker(folder)) {
      var position = new ChunkPos(0, 0);
      CompletionException malformed =
          assertThrows(CompletionException.class, () -> worker.loadAsync(position).join());
      assertInstanceOf(SavedRecordDecoding.MalformedRecord.class, malformed.getCause());

      Files.delete(external);
      assertEquals(Optional.empty(), worker.loadAsync(position).join());

      Files.createSymbolicLink(external, external.getFileName());
      assertThrows(
          IllegalStateException.class, () -> ChunkStore.savedRecord(worker.loadAsync(position)));
      StorageRouteChecks.run(
          folder.resolve("journal"),
          () -> ChunkStore.savedRecord(worker.loadAsync(position)),
          FileSystemException.class);

      Files.delete(external);
    }
  }

  /// Raw read errors and operational close errors must survive a damaged-record classification.
  private static void rawExternalFailures(Path folder) throws Exception {
    Files.createDirectories(folder);
    Path raw = folder.resolve("record");
    Files.write(raw, new byte[] {10, 0, 0, 1});

    InputStream input = SavedRecordDecoding.openExternal(raw, new StandardOpenOption[0]);
    input.close();

    IOException failure =
        assertThrows(
            IOException.class,
            () -> SavedRecordDecoding.decompress(RegionFileVersion.VERSION_GZIP, input));
    assertFalse(failure instanceof SavedRecordDecoding.MalformedRecord);

    var read = CompletableFuture.<Optional<CompoundTag>>failedFuture(failure);
    IllegalStateException fault =
        assertThrows(IllegalStateException.class, () -> ChunkStore.savedRecord(read));
    assertSame(failure, fault.getCause().getCause());

    var encoded = new ByteArrayOutputStream();
    try (var gzip = new GZIPOutputStream(encoded)) {
      gzip.write(new byte[] {10, 0, 0, 0});
    }

    Files.write(raw, encoded.toByteArray());
    InputStream rawInput = SavedRecordDecoding.openExternal(raw, new StandardOpenOption[0]);
    try (InputStream decoded =
        SavedRecordDecoding.decompress(RegionFileVersion.VERSION_GZIP, rawInput)) {
      rawInput.close();
      IOException refillFailure =
          assertThrows(
              IOException.class, () -> SavedRecordDecoding.read(new DataInputStream(decoded)));
      assertFalse(refillFailure instanceof SavedRecordDecoding.MalformedRecord);
    }

    var malformed = new SavedRecordDecoding.MalformedRecord(new IOException("bad data"));
    malformed.addSuppressed(new IOException("private storage path: c.0.0.mcc"));

    var failedClose = CompletableFuture.<Optional<CompoundTag>>failedFuture(malformed);
    assertThrows(IllegalStateException.class, () -> ChunkStore.savedRecord(failedClose));

    var unknown = new IllegalArgumentException("private coordinates: 0,0");
    var failedUnknown = CompletableFuture.<Optional<CompoundTag>>failedFuture(unknown);

    IllegalStateException unexpected =
        assertThrows(IllegalStateException.class, () -> ChunkStore.savedRecord(failedUnknown));
    assertSame(unknown, unexpected.getCause().getCause());
  }

  /// Only a measured short header avoids storage, and failed inspection never means absence.
  private static void headerInspection(Path folder) throws Exception {
    Files.createDirectories(folder);
    Path shortFile = folder.resolve("short.mca");
    Files.write(shortFile, new byte[4095]);

    assertEquals(
        ChunkRecord.UNREADABLE,
        ChunkStore.recordOf(
            shortFile,
            0,
            0,
            () -> {
              throw new AssertionError("storage read for a short header");
            }));
    assertEquals(0, ChunkStore.headerEntry(folder.resolve("missing.mca"), 0, 0).orElseThrow());

    Path loop = folder.resolve("loop.mca");
    Files.createSymbolicLink(loop, loop.getFileName());

    assertThrows(UncheckedIOException.class, () -> ChunkStore.headerEntry(loop, 0, 0));
    assertThrows(UncheckedIOException.class, () -> ChunkStore.headerEntry(folder, 0, 0));
  }
}
