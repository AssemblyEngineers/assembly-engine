package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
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

  /// The merge of a `done` apply receipt and the plan it applied, into a view that holds the plan's
  /// chunks, those of its write cells and of its confirm cells, and the receipt's `release_chunks`.
  /// Each live record of a cell the plan writes or adopts is retired with the receipt's number, and
  /// each such cell with an owner gains a live record of it, which every confirm cell has. Each
  /// live record that an element the plan releases holds is retired too, at any cell of the chunks,
  /// and a record whose owner stays keeps its share of the cell in a live record without the
  /// released co-owners.
  public static IndexChange merge(
      IndexView view, StoredReceipt applied, PlanReading.Accepted plan) {
    long number = applied.number();
    IndexManifest before = view.manifest();
    var elements = new TreeMap<>(before.elements());
    var roles = new TreeMap<>(before.roles());
    var newElements = new TreeSet<String>(CodePointOrder.INSTANCE);
    var newRoles = new TreeSet<String>(CodePointOrder.INSTANCE);

    for (PlanCell.Owner owner : plan.cells().owners().values()) {
      if (!elements.containsKey(owner.element())) {
        newElements.add(owner.element());
      }

      if (!roles.containsKey(owner.role().name())) {
        newRoles.add(owner.role().name());
      }
    }

    for (List<String> coOwners : plan.cells().coOwners().values()) {
      for (String coOwner : coOwners) {
        if (!elements.containsKey(coOwner)) {
          newElements.add(coOwner);
        }
      }
    }

    if (!rolesAgree(before, plan)) {
      throw new EngineFault(
          "index-role-unchanged-since-apply-checked",
          "a role of " + plan.planId() + " is held with another class or scoped flag");
    }

    long nextElement = before.nextElement();
    for (String name : newElements) {
      elements.put(name, counted(nextElement++));
    }

    long nextRole = before.nextRole();
    for (String name : newRoles) {
      PlanCell.Role declared =
          Objects.requireNonNull(plan.declared().roles().get(name), "an owner's role is declared");
      roles.put(
          name,
          new IndexManifest.Role(declared.spatialClass(), counted(nextRole++), declared.scoped()));
    }

    counted(nextElement);
    counted(nextRole);

    // The cells the plan writes or adopts in each chunk, so each chunk's records are passed over
    // once. The chunks that held the records of a release are passed over too, with no cell.
    var touched = new TreeMap<String, Set<Position>>(CodePointOrder.INSTANCE);
    var chunkOf = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    touched(
        plan,
        at -> {
          Chunk chunk = Chunk.of(plan.dimension(), at);
          chunkOf.putIfAbsent(chunk.path(), chunk);
          touched.computeIfAbsent(chunk.path(), _ -> new LinkedHashSet<>()).add(at);
        });

    Set<Integer> releasedIds = view.elementIds(plan.releases().names());
    if (!releasedIds.isEmpty() && applied.kind() instanceof StoredReceipt.Kind.Apply apply) {
      for (StoredReceipt.ConfirmChunk held : apply.releaseChunks()) {
        var chunk = new Chunk(plan.dimension(), held.cx(), held.cz());
        chunkOf.putIfAbsent(chunk.path(), chunk);
        touched.computeIfAbsent(chunk.path(), _ -> new LinkedHashSet<>());
      }
    }

    // A scoped claim replaces only the records of its own role.
    var claims = new LinkedHashMap<Position, Integer>();
    plan.claims()
        .forEach((at, name) ->
            claims.put(
                at, Objects.requireNonNull(roles.get(name), "each claim's role has an id").id()));

    var changed = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (var entry : touched.entrySet()) {
      List<IndexRecord> held =
          view.records(Objects.requireNonNull(chunkOf.get(entry.getKey()), "each touched chunk"));
      inOrder(held, number);

      var records = new ArrayList<IndexRecord>(held.size() + entry.getValue().size());
      for (IndexRecord record : held) {
        Integer claimed = claims.get(record.position());
        boolean replaced =
            record.isLive()
                && entry.getValue().contains(record.position())
                && (claimed == null || claimed == record.role());
        // A release retires the records its elements hold first; the owner that stays keeps its
        // share of the cell in a new record, unless the plan replaces the cell's records.
        boolean released = record.isLive() && record.heldBy(releasedIds);
        if (replaced || released) {
          records.add(record.withUntil(number));
        } else {
          records.add(record);
        }

        if (released && !replaced && !releasedIds.contains(record.element())) {
          var kept = new ArrayList<>(record.coOwners());
          kept.removeAll(releasedIds);
          records.add(
              IndexRecord.live(record.position(), record.role(), record.element(), number, kept));
        }
      }

      for (Position at : entry.getValue()) {
        PlanCell.Owner owner = plan.cells().owners().get(at);
        if (owner != null) {
          IndexManifest.Role role =
              Objects.requireNonNull(roles.get(owner.role().name()), "each owner's role has an id");
          Integer element =
              Objects.requireNonNull(elements.get(owner.element()), "each owner has an id");
          // A record's co-owners are ids in ascending order.
          var coOwners = new ArrayList<Integer>();
          for (String coOwner : plan.cells().coOwners().getOrDefault(at, List.of())) {
            coOwners.add(Objects.requireNonNull(elements.get(coOwner), "each co-owner has an id"));
          }
          coOwners.sort(Comparator.naturalOrder());
          records.add(IndexRecord.live(at, role.id(), element, number, coOwners));
        }
      }

      records.sort(IndexRecord.ORDER);
      changed.put(entry.getKey(), records);
    }

    var manifest =
        new IndexManifest(
            elements, roles, (int) nextElement, (int) nextRole, before.files(), applied.id());
    return of(manifest, changed);
  }

  /// Whether every role the plan's manifest declares that the index holds has the class and the
  /// scoped flag the index holds for it.
  public static boolean rolesAgree(IndexManifest held, PlanReading.Accepted plan) {
    for (var declared : plan.declared().roles().entrySet()) {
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
    Set<Position> foreign = view.foreignCells(named, plan.claims());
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
    return !view.claimedCells(plan.claims(), plan.releases().names()).isEmpty();
  }

  /// The plan's chunks, those of its write cells and of its confirm cells, in code point order of
  /// their paths.
  public static List<Chunk> chunks(PlanReading.Accepted plan) {
    var chunks = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    touched(
        plan,
        at -> {
          Chunk chunk = Chunk.of(plan.dimension(), at);
          chunks.putIfAbsent(chunk.path(), chunk);
        });
    return List.copyOf(chunks.values());
  }

  /// The plan's chunks and the receipt's `release_chunks`, in code point order of their paths: the
  /// chunks a merge of the receipt reads.
  public static List<Chunk> chunks(PlanReading.Accepted plan, StoredReceipt applied) {
    var chunks = new TreeMap<String, Chunk>(CodePointOrder.INSTANCE);
    chunks(plan).forEach(chunk -> chunks.put(chunk.path(), chunk));

    if (applied.kind() instanceof StoredReceipt.Kind.Apply apply) {
      for (StoredReceipt.ConfirmChunk held : apply.releaseChunks()) {
        var chunk = new Chunk(plan.dimension(), held.cx(), held.cz());
        chunks.putIfAbsent(chunk.path(), chunk);
      }
    }
    return List.copyOf(chunks.values());
  }

  /// Passes each cell the plan writes or adopts to the action: its write cells in write order, then
  /// its confirm cells. A plan holds up to 2,000,000 cells, so they are not gathered into a list.
  private static void touched(PlanReading.Accepted plan, Consumer<Position> action) {
    for (List<Cell> unit : plan.cells().units()) {
      for (Cell cell : unit) {
        action.accept(cell.at());
      }
    }

    for (PlanReading.Confirm confirm : plan.cells().confirms()) {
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
