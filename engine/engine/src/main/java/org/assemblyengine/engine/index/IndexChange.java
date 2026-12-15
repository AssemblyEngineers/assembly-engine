package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.plan.core.PlanCell;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Cell;
import org.assemblyengine.sync.protocol.Position;

/// One change to the index, made in memory from what a reader accepted: the manifest it writes, and
/// the records of each chunk it changes. A change is the step that follows an apply or a rollback
/// and keeps the ownership index in step with the world: it is computed from the view the reader
/// accepted and written by [IndexFiles]. Merge, unmerge and acceptance of drift are the three ways
/// an index changes.
///
/// @param manifest the manifest the change writes, whose `receipt` is the receipt the change is for
/// @param chunks the records of each chunk file the change writes, by its path; a chunk left with
///   no record has an empty list, and its file is removed
public record IndexChange(IndexManifest manifest, SortedMap<String, List<IndexRecord>> chunks) {
  /// Copies the chunks into code point order of their paths.
  public IndexChange {
    var copy = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (var entry : chunks.entrySet()) {
      copy.put(entry.getKey(), List.copyOf(entry.getValue()));
    }

    chunks = Collections.unmodifiableSortedMap(copy);
  }

  /// The merge of a `done` apply receipt and its selected request into a view that holds the write
  /// and confirm chunks of that request and the receipt's `release_chunks`. Each live record of a
  /// cell the plan writes or adopts is retired with the receipt's number, and each such cell with
  /// an owner gains a live record of it, which every confirm cell has. Each live record that an
  /// element the plan releases holds is retired too, at any cell of the chunks, and a record whose
  /// owner stays keeps its share of the cell in a live record without the released co-owners.
  public static IndexChange merge(
      IndexView view, StoredReceipt applied, PlanReading.Request request) {
    long number = applied.number();
    IndexManifest before = view.manifest();
    OwnershipIds ids = allocateIds(before, request);
    var touched = touchedChunks(request);
    Set<Integer> released = view.elementIds(request.releases().names());
    if (!released.isEmpty() && applied.kind() instanceof StoredReceipt.Kind.Apply apply) {
      for (StoredReceipt.ConfirmChunk held : apply.releaseChunks()) {
        touch(touched, new Chunk(request.dimension(), held.cx(), held.cz()));
      }
    }

    var claims = new LinkedHashMap<Position, Integer>();
    request
        .cells()
        .claims()
        .forEach((at, name) ->
            claims.put(
                at,
                Objects.requireNonNull(ids.roles().get(name), "each claim's role has an id").id()));

    var merge = new OwnershipMerge(request.cells(), ids, claims, released, number);
    var changed = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    touched.forEach((path, chunk) -> {
      List<IndexRecord> held = view.records(chunk.chunk());
      inOrder(held, number);
      changed.put(path, merge.records(held, chunk.cells()));
    });

    return of(
        new IndexManifest(
            ids.elements(),
            ids.roles(),
            ids.nextElement(),
            ids.nextRole(),
            before.files(),
            applied.id()),
        changed);
  }

  /// The tables and next ids for the merged manifest, available before any record is retired.
  private record OwnershipIds(
      SortedMap<String, Integer> elements,
      SortedMap<String, IndexManifest.Role> roles,
      int nextElement,
      int nextRole) {}

  /// Reserve ids only for active owners and co-owners, in name order independently of write order.
  private static OwnershipIds allocateIds(IndexManifest before, PlanReading.Request request) {
    var elements = new TreeMap<>(before.elements());
    var roles = new TreeMap<>(before.roles());
    var newElements = new TreeSet<String>(CodePointOrder.INSTANCE);
    var newRoles = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (PlanCell.Owner owner : request.cells().owners().values()) {
      if (!elements.containsKey(owner.element())) {
        newElements.add(owner.element());
      }

      if (!roles.containsKey(owner.role().name())) {
        newRoles.add(owner.role().name());
      }
    }

    for (List<String> coOwners : request.cells().coOwners().values()) {
      for (String coOwner : coOwners) {
        if (!elements.containsKey(coOwner)) {
          newElements.add(coOwner);
        }
      }
    }

    if (!rolesAgree(before, request.declared())) {
      throw new EngineFault(
          "index-role-unchanged-since-apply-checked",
          "a role of " + request.planId() + " is held with another class or scoped flag");
    }

    long nextElement = before.nextElement();
    for (String name : newElements) {
      elements.put(name, counted(nextElement++));
    }

    long nextRole = before.nextRole();
    for (String name : newRoles) {
      PlanCell.Role declared =
          Objects.requireNonNull(
              request.declared().roles().get(name), "an owner's role is declared");
      roles.put(
          name,
          new IndexManifest.Role(declared.spatialClass(), counted(nextRole++), declared.scoped()));
    }

    return new OwnershipIds(elements, roles, counted(nextElement), counted(nextRole));
  }

  /// A chunk the merge visits, with precisely the cells it writes or adopts there. A release can
  /// add a chunk without adding any cells to replace.
  private record TouchedChunk(Chunk chunk, Set<Position> cells) {}

  /// Record only writes and adoptions as replacements. Release chunks join the merge separately.
  private static SortedMap<String, TouchedChunk> touchedChunks(PlanReading.Request request) {
    var touched = new TreeMap<String, TouchedChunk>(CodePointOrder.INSTANCE);
    touched(
        request.cells(), at -> touch(touched, Chunk.of(request.dimension(), at)).cells().add(at));
    return touched;
  }

  private static TouchedChunk touch(Map<String, TouchedChunk> touched, Chunk chunk) {
    return touched.computeIfAbsent(
        chunk.path(), _ -> new TouchedChunk(chunk, new LinkedHashSet<>()));
  }

  /// Whether an existing record survives, ends, or ends with a new record for its remaining share.
  private enum RecordChange {
    KEEP,
    RETIRE,
    RETIRE_AND_KEEP_SHARE
  }

  /// Ownership decisions for one receipt. Both replacement and release retire records at the same
  /// receipt number so unmerge can undo them together.
  private record OwnershipMerge(
      PlanReading.Cells cells,
      OwnershipIds ids,
      Map<Position, Integer> claims,
      Set<Integer> released,
      long number) {
    /// Keep historical records alongside new live records in the chunk's canonical file order.
    List<IndexRecord> records(List<IndexRecord> held, Set<Position> touched) {
      var records = new ArrayList<IndexRecord>(held.size() + touched.size());
      for (IndexRecord record : held) {
        RecordChange change = changeTo(record, touched);
        records.add(change == RecordChange.KEEP ? record : record.withUntil(number));
        if (change == RecordChange.RETIRE_AND_KEEP_SHARE) {
          var kept = new ArrayList<>(record.coOwners());
          kept.removeAll(released);
          records.add(
              IndexRecord.live(record.position(), record.role(), record.element(), number, kept));
        }
      }

      for (Position at : touched) {
        PlanCell.Owner owner = cells.owners().get(at);
        if (owner != null) {
          records.add(newOwner(at, owner));
        }
      }

      records.sort(IndexRecord.ORDER);
      return records;
    }

    /// Replacement takes precedence over retaining the remaining share of a released record.
    private RecordChange changeTo(IndexRecord record, Set<Position> touched) {
      if (!record.isLive()) {
        return RecordChange.KEEP;
      }
      Position at = record.position();
      Integer claim = claims.get(at);
      // A scoped claim replaces only its own role. A release can still affect any role.
      if (touched.contains(at) && (claim == null || claim == record.role())) {
        return RecordChange.RETIRE;
      }
      if (!record.heldBy(released)) {
        return RecordChange.KEEP;
      }
      return released.contains(record.element())
          ? RecordChange.RETIRE
          : RecordChange.RETIRE_AND_KEEP_SHARE;
    }

    /// Express co-ownership in ascending id order, independent of the plan's name order.
    private IndexRecord newOwner(Position at, PlanCell.Owner owner) {
      IndexManifest.Role role =
          Objects.requireNonNull(
              ids.roles().get(owner.role().name()), "each owner's role has an id");
      int element =
          Objects.requireNonNull(ids.elements().get(owner.element()), "each owner has an id");
      var coOwners = new ArrayList<Integer>();
      for (String coOwner : cells.coOwners().getOrDefault(at, List.of())) {
        coOwners.add(
            Objects.requireNonNull(ids.elements().get(coOwner), "each co-owner has an id"));
      }
      coOwners.sort(Comparator.naturalOrder());
      return IndexRecord.live(at, role.id(), element, number, coOwners);
    }
  }

  /// Whether every role the plan's manifest declares that the index holds has the class and the
  /// scoped flag the index holds for it.
  public static boolean rolesAgree(IndexManifest held, PlanReading.Declared declarations) {
    for (var declared : declarations.roles().entrySet()) {
      IndexManifest.Role role = held.roles().get(declared.getKey());
      if (role != null
          && !(role.spatialClass().equals(declared.getValue().spatialClass())
              && role.scoped() == declared.getValue().scoped())) {
        return false;
      }
    }
    return true;
  }

  /// Whether the index holds, at a write cell or a confirm cell of the plan, a live record that is
  /// foreign to the plan manifest's `elements` and `releases` together and that no scoped claim of
  /// the plan retains. The view holds the plan's chunks.
  public static boolean touchesForeign(IndexView view, PlanReading.Accepted plan) {
    var named = new LinkedHashSet<String>(plan.declared().elements());
    named.addAll(plan.releases().names());
    Set<Position> foreign = view.foreignCells(named, plan.cells().claims());
    if (foreign.isEmpty()) {
      return false;
    }

    for (List<Cell> unit : plan.cells().units()) {
      for (Cell cell : unit) {
        if (foreign.contains(cell.at())) {
          return true;
        }
      }
    }

    for (PlanReading.Confirm confirm : plan.cells().confirms()) {
      if (foreign.contains(confirm.at())) {
        return true;
      }
    }
    return false;
  }

  /// Whether the index holds a live record of an element the plan releases, as owner or co-owner,
  /// that the index gained after the point the plan released from: its `since` is greater than the
  /// plan's `released_through`. The view holds every chunk file of the plan's dimension.
  public static boolean releasedSince(IndexView view, PlanReading.Accepted plan) {
    Set<Integer> released = view.elementIds(plan.releases().names());
    if (released.isEmpty()) {
      return false;
    }
    return view.chunks().values().stream()
        .flatMap(List::stream)
        .anyMatch(record ->
            record.isLive()
                && record.heldBy(released)
                && record.since() > plan.releases().through());
  }

  /// Whether the index holds, at a write cell of the plan that is a scoped claim, a live record of
  /// a scoped role other than the claim's: a second active claim. The view holds the plan's chunks.
  public static boolean touchesClaimed(IndexView view, PlanReading.Accepted plan) {
    return !view.claimedCells(plan.cells().claims(), plan.releases().names()).isEmpty();
  }

  /// The plan's chunks, those of its write cells and of its confirm cells, in code point order of
  /// their paths.
  public static List<Chunk> chunks(PlanReading.Accepted plan) {
    return List.copyOf(chunks(plan.dimension(), plan.cells()).values());
  }

  /// Use path order so the receipt's release chunks can join the touched chunks in place.
  private static SortedMap<String, Chunk> chunks(String dimension, PlanReading.Cells cells) {
    var chunks = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    touched(
        cells,
        at -> {
          Chunk chunk = Chunk.of(dimension, at);
          chunks.putIfAbsent(chunk.path(), chunk);
        });
    return chunks;
  }

  /// The request's chunks and the receipt's `release_chunks`, in code point order of their paths:
  /// the chunks a merge of the receipt reads.
  public static List<Chunk> chunks(PlanReading.Request request, StoredReceipt applied) {
    var chunks = chunks(request.dimension(), request.cells());

    if (applied.kind() instanceof StoredReceipt.Kind.Apply apply) {
      for (StoredReceipt.ConfirmChunk held : apply.releaseChunks()) {
        var chunk = new Chunk(request.dimension(), held.cx(), held.cz());
        chunks.putIfAbsent(chunk.path(), chunk);
      }
    }
    return List.copyOf(chunks.values());
  }

  /// Passes each cell the plan writes or adopts to the action: its write cells in write order, then
  /// its confirm cells. A plan holds up to 2,000,000 cells, so they are not gathered into a list.
  private static void touched(PlanReading.Cells cells, Consumer<Position> action) {
    for (List<Cell> unit : cells.units()) {
      for (Cell cell : unit) {
        action.accept(cell.at());
      }
    }

    for (PlanReading.Confirm confirm : cells.confirms()) {
      action.accept(confirm.at());
    }
  }

  /// The unmerge of an apply receipt, by its rollback receipt, from a view that holds the chunks of
  /// the apply receipt's request. Each record the apply merged is removed and each it retired is
  /// live again; the tables and the counters are kept.
  public static IndexChange unmerge(
      IndexView view, StoredReceipt applied, StoredReceipt rollback, Collection<Chunk> chunks) {
    long number = applied.number();
    var changed = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (Chunk chunk : chunks) {
      List<IndexRecord> held = view.records(chunk);
      var changes = new LinkedHashSet<Position>();
      for (IndexRecord record : held) {
        if (record.since() == number || record.until() == number) {
          changes.add(record.position());
        }
      }

      for (IndexRecord record : held) {
        if (changes.contains(record.position())
            && (record.since() > number || record.until() > number)) {
          throw new EngineFault(
              "index-unmerges-with-nothing-later",
              chunk.path() + " holds a record of a receipt after " + applied.id());
        }
      }

      var records = new ArrayList<IndexRecord>(held.size());
      for (IndexRecord record : held) {
        if (record.since() != number) {
          records.add(record.until() == number ? record.withUntil(0) : record);
        }
      }
      changed.put(chunk.path(), records);
    }
    return of(view.manifest(), changed).withReceipt(rollback.id());
  }

  /// The acceptance of drift that retires the records given by the path of their chunk file, from a
  /// view that holds those chunk files. Each record is removed from its chunk file, a chunk file
  /// left with no record is removed with its member of `files`, and the tables, the counters and
  /// the manifest's `receipt` are kept.
  public static IndexChange accept(IndexView view, SortedMap<String, List<IndexRecord>> retired) {
    var changed = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (var entry : retired.entrySet()) {
      List<IndexRecord> held = view.chunks().get(entry.getKey());
      if (held == null || !held.containsAll(entry.getValue())) {
        throw new EngineFault(
            "index-accepts-records-it-holds",
            entry.getKey() + " does not hold each record the acceptance retires");
      }

      var records = new ArrayList<IndexRecord>(held);
      records.removeAll(entry.getValue());
      changed.put(entry.getKey(), records);
    }
    return of(view.manifest(), changed);
  }

  /// The change that writes the manifest, with its `files` brought up to date with the chunks, and
  /// the chunks: a merge, an unmerge and an acceptance are made this way, and so is an index a test
  /// starts from.
  public static IndexChange of(
      IndexManifest manifest, SortedMap<String, List<IndexRecord>> chunks) {
    var files = new TreeMap<>(manifest.files());
    chunks.forEach((path, records) -> {
      if (records.isEmpty()) {
        files.remove(path);
      } else {
        files.put(path, Fingerprint.of(ChunkFile.write(records)).text());
      }
    });

    return new IndexChange(manifest.with(files, manifest.receipt()), chunks);
  }

  private IndexChange withReceipt(String receipt) {
    return new IndexChange(manifest.with(manifest.files(), receipt), chunks);
  }

  /// A record of a receipt at or after the one merged means another apply merged first, which the
  /// apply's checks before its receipt rule out.
  private static void inOrder(List<IndexRecord> records, long number) {
    for (IndexRecord record : records) {
      if (record.since() >= number || record.until() >= number) {
        throw new EngineFault(
            "index-merges-in-receipt-order",
            "the index holds a record of receipt " + number + " or later");
      }
    }
  }

  /// An id or a counter that the manifest's schema allows.
  private static int counted(long value) {
    if (value > Integer.MAX_VALUE) {
      throw new EngineFault("index-ids-fit-the-counter", "the counter would pass 2147483647");
    }
    return (int) value;
  }
}
