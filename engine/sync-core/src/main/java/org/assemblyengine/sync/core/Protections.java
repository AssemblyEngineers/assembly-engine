package org.assemblyengine.sync.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.sync.protocol.Box;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Place;
import org.assemblyengine.sync.protocol.ProtectionList;
import org.assemblyengine.sync.protocol.ProtectionLists;
import org.assemblyengine.sync.protocol.RefusalCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/// The protection lists the server holds, one for each site that published one, and the version of
/// each, kept in the file [#FILE] of the journal directory so that a restart holds them.
///
/// A list replaces its site's old one by a scratch file that holds every site's list, is flushed,
/// is moved over the old file and is made durable by flushing the directory, so a crash leaves the
/// old lists or the new ones and never part of either. A replacement holds this object's lock from
/// its checks to its answer, and an acceptance holds it while it checks a request's cells
/// ([#holding]): a transaction is accepted under exactly one set of lists, and no list replaces
/// another while a transaction becomes active. The server thread, which an acceptance runs on, only
/// tries the lock and never waits for it, so a replacement that waits for the disk cannot stall a
/// tick; nothing under the lock waits for the server thread either.
final class Protections {
  /// The file of the journal directory that holds the lists, as [ProtectionLists] writes them.
  static final String FILE = "protections.json";

  private static final Logger LOG = LoggerFactory.getLogger("assembly-sync");
  private static final String SCRATCH = "protections.json.new";

  /// The lists the server holds, by the site that published each.
  ///
  /// @param lists the lists in ascending order of their sites' code points, none of them with an
  ///   inverted box
  record Held(Map<String, ProtectionList> lists) {
    /// What a server holds before any site published: no list.
    static final Held NONE = new Held(Map.of());

    /// Takes a copy of the lists in the order of their sites.
    Held {
      var sorted = new TreeMap<String, ProtectionList>(CodePointOrder.INSTANCE);
      sorted.putAll(lists);
      lists = Collections.unmodifiableMap(sorted);
    }

    /// The lists a server holds for the sites that own them.
    static Held of(List<ProtectionList> lists) {
      var bySite = new LinkedHashMap<String, ProtectionList>();
      for (ProtectionList list : lists) {
        bySite.put(list.site(), list);
      }
      return new Held(bySite);
    }

    /// Every box of every list, the lists in ascending order of their sites: a cell is protected
    /// when it lies in any of them.
    List<Box> boxes() {
      return lists.values().stream().flatMap(list -> list.protections().stream()).toList();
    }

    /// The greatest version of any list, 0 before any site published.
    long version() {
      return lists.values().stream().mapToLong(ProtectionList::version).max().orElse(0);
    }

    /// The version of a site's list, 0 before the site published.
    long versionOf(String site) {
      ProtectionList list = lists.get(site);
      return list == null ? 0 : list.version();
    }

    /// These lists with the list in place of the one its site held.
    Held with(ProtectionList list) {
      var next = new LinkedHashMap<>(lists);
      next.put(list.site(), list);
      return new Held(next);
    }

    /// The bytes of the file that holds these lists.
    byte[] toBytes() {
      return new ProtectionLists(List.copyOf(lists.values())).toBytes();
    }
  }

  private final Path directory;
  private final Journal.Flush flush;
  private final ReentrantLock replacing = new ReentrantLock();
  // Set under the lock; read without it by info and by validation before acceptance.
  private volatile Held held;

  private Protections(Path directory, Journal.Flush flush, Held held) {
    this.directory = directory;
    this.flush = flush;
    this.held = held;
  }

  /// Reads the lists a directory holds, or [Held#NONE] when it holds none.
  ///
  /// @param flush how a replacement makes its file durable, the journal's own
  /// @throws IOException when the file cannot be read or is not one the mod wrote, so the mod does
  ///   not start with protections it cannot trust
  static Protections open(Path directory, Journal.Flush flush) throws IOException {
    Path file = directory.resolve(FILE);
    if (!Files.exists(file)) {
      return new Protections(directory, flush, Held.NONE);
    }
    Parsed<ProtectionLists> parsed = ProtectionLists.read(Files.readAllBytes(file));
    if (parsed instanceof Parsed.Invalid<ProtectionLists> invalid) {
      throw new IOException(
          "the protection lists " + file + " are not ones the mod wrote: " + invalid.refusal());
    }

    ProtectionLists lists = ((Parsed.Accepted<ProtectionLists>) parsed).value();
    for (ProtectionList list : lists.lists()) {
      if (!list.inverted().isEmpty()) {
        throw new IOException("the protection lists " + file + " hold an inverted box");
      }
    }
    return new Protections(directory, flush, Held.of(lists.lists()));
  }

  /// The lists held now, which a replacement may change at once. A check that must hold until a
  /// transaction is active uses [#holding].
  Held held() {
    return held;
  }

  /// What a piece of work makes of the lists, with no replacement before it ends, or empty when a
  /// replacement is under way. It never waits for one, so it may run on the server thread.
  <T> Optional<T> holding(Function<Held, T> work) {
    if (!replacing.tryLock()) {
      return Optional.empty();
    }
    try {
      return Optional.of(work.apply(held));
    } finally {
      replacing.unlock();
    }
  }

  /// Replaces the list of a list's site with one whose boxes are upright and in dimensions the
  /// server has, and answers with the list; or refuses it with 409 `transaction_active` while a
  /// transaction is active, then 409 `stale_version` when its version is not newer than the site's
  /// own. A list that could not be made durable is answered 500 `fault`.
  ///
  /// @param active whether a transaction is `queued`, `running` or `restoring`
  Reply replace(ProtectionList list, BooleanSupplier active) {
    replacing.lock();
    try {
      return replaceHeld(list, active);
    } finally {
      replacing.unlock();
    }
  }

  /// The replacement of [#replace], which holds the lock.
  private Reply replaceHeld(ProtectionList list, BooleanSupplier active) {
    if (active.getAsBoolean()) {
      return Refusals.of(RefusalCode.TRANSACTION_ACTIVE, "A transaction has not ended.");
    }
    if (list.version() <= held.versionOf(list.site())) {
      return Refusals.of(
          RefusalCode.STALE_VERSION,
          "The version is not greater than the version the server holds for the site.",
          List.of(new Place.Member("/version")));
    }

    Held next = held.with(list);
    try {
      write(next.toBytes(), next);
    } catch (IOException e) {
      LOG.error("A protection list could not be written", e);
      return Refusals.fault("the protection list could not be written");
    }
    return Reply.ok(list.toBytes());
  }

  /// Writes the bytes to the scratch file, flushes it, moves it over the lists' file and flushes
  /// the directory. From the move on the file holds the new lists, so the server holds them too,
  /// even when the directory's flush then fails and the answer is a fault.
  private void write(byte[] bytes, Held next) throws IOException {
    Path scratch = directory.resolve(SCRATCH);
    try (FileChannel channel =
        FileChannel.open(
            scratch,
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE)) {
      flush.write(channel, ByteBuffer.wrap(bytes));
      flush.flush(channel);
    }
    Files.move(
        scratch,
        directory.resolve(FILE),
        StandardCopyOption.ATOMIC_MOVE,
        StandardCopyOption.REPLACE_EXISTING);
    held = next;
    // Survey only: Windows refuses to open a directory as a channel.
    if (java.io.File.separatorChar == '\\') return;
    try (FileChannel entries = FileChannel.open(directory, StandardOpenOption.READ)) {
      flush.flush(entries);
    }
  }
}
