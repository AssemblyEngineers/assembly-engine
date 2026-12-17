package org.assemblyengine.sync.core.game;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Info;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.sync.protocol.Registry;

/// The one interface through which the version-free core sees a game: each game version module
/// implements it. It covers reading and writing cells, chunk tickets, ticks and saves.
///
/// Every method except [#onServerThread], [#afterTick], [#journalDirectory], [#shutDown],
/// [#gameVersion] and [#modVersion] MUST be called from inside a task given to [#onServerThread] or
/// [#afterTick], because a game's world is only safe to read on its server thread. The core puts
/// the reads of one chunk into one task, so a large answer never holds the server thread for longer
/// than one chunk takes.
///
/// Nothing here can generate terrain or forceload a chunk: a chunk is only inspected as it is
/// stored, read in place when the game already holds it, or loaded by [#retain] when its saved
/// record is known to decode.
public interface GameAccess {
  /// Returns the game version this implementation is built against, such as `1.20.1`.
  String gameVersion();

  /// Returns the version of the sync mod as the platform reports it.
  String modVersion();

  /// Runs a task on the game's server thread, waits for it and returns its result.
  ///
  /// A task that fails with an unchecked exception makes this method fail with an
  /// [IllegalStateException] that names the failure, so that the routes answer it as a fault.
  <T> T onServerThread(Supplier<T> task);

  /// Returns the game time in ticks: the count of ticks the world has run.
  long gameTime();

  /// Returns every dimension of the server, in any order.
  List<Info.Dimension> dimensions();

  /// Returns the settings the game owns.
  GameSettings settings();

  /// Returns the block registry: every block the game registers and every loaded mod.
  Registry registry();

  /// Returns what a chunk's saved record is, without loading the chunk or generating anything. A
  /// chunk the game already holds counts as [ChunkRecord#FULL].
  ChunkRecord recordOf(String dimension, ChunkPos chunk);

  /// Gives every cell of a chunk to the first consumer and then the biome of every biome cell to
  /// the second, and returns true. The cells go from the dimension's lowest layer up and, in each
  /// layer, z and then x ascending. A biome cell is a block of 4 by 4 by 4 cells: its lowest corner
  /// has a chunk-local x and z of 0, 4, 8 or 12 and a y of the dimension's lowest layer plus a
  /// multiple of 4; the biome cells go from the lowest layer up and, in each layer, z and then x
  /// ascending, and each is given as the biome's resource location. Both come from one copy of the
  /// chunk: the game's own when it holds the chunk, and its saved record otherwise.
  ///
  /// Returns false, giving nothing, when the chunk's saved record does not decode. A block the game
  /// does not know does not decode: its cell is unknown, never air. Nor does a biome it does not
  /// know.
  ///
  /// Only called for a chunk whose [#recordOf] is [ChunkRecord#FULL].
  boolean readChunk(
      String dimension, ChunkPos chunk, Consumer<Content> cells, Consumer<String> biomes);

  /// Runs a task on the server thread in the first tick after the one in progress, without waiting
  /// for it. The core uses it to spend a transaction's work one tick at a time, and to hand a flush
  /// that finished on another thread back to the server thread. May be called from any thread.
  ///
  /// A task that fails with an unchecked exception is logged by the game and does not stop the
  /// server.
  void afterTick(Runnable task);

  /// Returns a reading of a monotonic clock in nanoseconds. It only measures how long work has
  /// taken, so that a transaction yields to the next tick once 20 ms are spent; it is never written
  /// to a journal or an answer.
  long monotonicNanos();

  /// Returns the directory that holds the journal and the record of every transaction. It lies
  /// inside the world, so that a copy of the world carries its journal.
  Path journalDirectory();

  /// Returns the content of a cell as the game holds it now, with the block entity's data as the
  /// payload when the block has one.
  ///
  /// The cell's chunk MUST be retained, so the core never reads a cell of a chunk the game does not
  /// hold.
  Content readCell(String dimension, Position at);

  /// Writes a cell: the block state, then the block entity's data when the content has a payload.
  /// Neighbors get their shape updates, so a write never suppresses them.
  ///
  /// Gives `changing` every other cell the game is about to change in the same call, such as a
  /// neighbor a shape update removes and the cells that removal changes in turn: each once, before
  /// the game first changes it, in that order, with what it holds then. A cell the game goes on to
  /// change back is among them, and so is a cell outside the reach of the unit being written; the
  /// core leaves both out of the batch's collateral cells. Each is given before it changes, so a
  /// cell the game changed before it threw from inside the write has been given too, and the core
  /// fences and restores it as it does after a write that returns. The written cell is given too,
  /// once, when the game is about to set it again after the write set it, as it turns lava written
  /// beside water to obsidian, so the core settles what the batch wrote there. With
  /// [ItemDrops#SUPPRESS], the game adds no item entity while the write runs. With
  /// [ItemDrops#HOLD], it adds none either, and each it would have added is held.
  ///
  /// The cell's chunk MUST be retained.
  void writeCell(
      String dimension,
      Position at,
      Content content,
      ItemDrops drops,
      BiConsumer<Position, Content> changing);

  /// Returns the chunk of each item entity held by writes with [ItemDrops#HOLD] in a dimension, one
  /// entry per item, in the order the game would have added them.
  List<ChunkPos> heldDropChunks(String dimension);

  /// Adds the first `count` of the item entities held in a dimension, in the order the game would
  /// have added them, and goes on holding the rest. Every chunk of the first `count` entries of
  /// [#heldDropChunks] MUST be retained, with its entities loaded.
  ///
  /// A normal return confirms the entire group was added. When the game refuses an entity, the
  /// adapter throws [HeldDropRefused] at once, counting the entities of the group the game added
  /// before it. Any other throw confirms nothing: some entities may already have been handed off
  /// and may still appear in [#heldDropChunks]. The core never calls this again after a throw, so
  /// no entity is added twice.
  void releaseHeldDrops(String dimension, int count);

  /// Forgets the item entities held in a dimension, so none of them is ever added.
  void discardHeldDrops(String dimension);

  /// Whether the block state in `dependent` has `support` as its support by the family's
  /// `traits.support` and the game would remove it were `support` to hold `content`, every other
  /// cell holding what it holds now, whether `dependent` lies beside, above or below `support`. The
  /// game's own rule decides, so no extension code runs. Nothing is written: the game is asked
  /// about a world in which only `support` differs.
  ///
  /// The chunks of both cells MUST be retained.
  boolean losesSupport(String dimension, Position dependent, Position support, Content content);

  /// Keeps a chunk loaded until [#release], loading it first when the game does not hold it. The
  /// core calls it only for a chunk whose saved record decodes and whose eight neighbors are
  /// already at full status, so loading never generates terrain.
  void retain(String dimension, ChunkPos chunk);

  /// Lets a chunk that [#retain] kept go. A chunk retained twice is released twice.
  void release(String dimension, ChunkPos chunk);

  /// Whether the entities of a retained chunk are loaded, which a game does over the ticks after a
  /// chunk is retained, so that [#relocateEntities] sees every entity in it. Until it is true the
  /// core writes nothing in the chunk and tries again in a later tick.
  boolean entitiesLoaded(String dimension, ChunkPos chunk);

  /// Moves every entity out of the cells among the given ones that are solid now, and returns the
  /// first cell, in the order given, with an entity in it that has no safe position to move to.
  /// Entities it already moved stay moved.
  Optional<Position> relocateEntities(String dimension, List<Position> cells);

  /// Requests a controlled server stop that saves the world. May return before the server has
  /// stopped and may be called from any thread.
  void shutDown();
}
