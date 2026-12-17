package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.thread.ProcessorMailbox;
import net.minecraft.util.thread.StrictQueue;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.IOWorker;
import org.assemblyengine.sync.core.game.ChunkRecord;

/// Pins queued full and null records against both zero and corrupt nonzero complete entries.
final class StorageOrderingChecks {
  private StorageOrderingChecks() {}

  /// Runs actual store and load tasks in priority order before their background flush can run.
  static void run(Path root) throws Exception {
    for (int entry : List.of(0, 513, -1)) {
      for (String status : List.of("minecraft:full", "minecraft:features", "null")) {
        Path folder = root.resolve(entry + "-" + status.replace(':', '_'));
        Files.createDirectories(folder);
        Path region = folder.resolve("r.0.0.mca");
        StorageProvenanceChecks.writeRecord(region, 3, new byte[] {0});
        try (FileChannel file = FileChannel.open(region, StandardOpenOption.WRITE)) {
          file.write(ByteBuffer.allocate(4).putInt(entry).flip(), 0);
        }

        checkQueuedRecord(folder, region, entry, status);
      }
    }
  }

  /// Replaces only the mailbox's executor, leaving the game's foreground and background code
  /// intact.
  private static void checkQueuedRecord(Path folder, Path region, int entry, String status)
      throws Exception {
    try (IOWorker worker = StorageProvenanceChecks.worker(folder)) {
      Field mailboxField = StorageProvenanceChecks.field(IOWorker.class, "mailbox");
      var original = (ProcessorMailbox<?>) mailboxField.get(worker);
      var tasks = new ArrayDeque<Runnable>();
      var mailbox =
          new ProcessorMailbox<>(
              new StrictQueue.FixedPriorityQueue(3), tasks::addLast, "ordered-snapshot-test");
      mailboxField.set(worker, mailbox);

      try {
        var position = new ChunkPos(0, 0);
        var tag = new CompoundTag();
        tag.putString("Status", status);

        CompletableFuture<Void> stored = worker.store(position, status.equals("null") ? null : tag);
        var read = worker.loadAsync(position);

        while (!read.isDone()) {
          tasks.removeFirst().run();
        }

        assertFalse(stored.isDone(), "the queued record was flushed before the read");

        ChunkRecord expected =
            status.equals("null")
                ? (entry == 0 ? ChunkRecord.ABSENT : ChunkRecord.UNREADABLE)
                : (status.equals("minecraft:full") ? ChunkRecord.FULL : ChunkRecord.BELOW_FULL);

        assertEquals(
            expected, ChunkStore.recordOf(region, 0, 0, () -> ChunkStore.savedRecord(read)));
      } finally {
        mailbox.close();
        mailboxField.set(worker, original);
      }
    }
  }
}
