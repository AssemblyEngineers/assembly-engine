package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;

/// What a reader accepted of the index: the manifest, the acceptance files, and the records of the
/// chunk files it read, which are every chunk file for a whole read and those of a set of chunks
/// for a partial one. The records of each chunk file keep the invariants listed at [IndexReader].
///
/// @param exists whether the site has `index/manifest.json`; a site that never merged has none, and
///   its manifest is [IndexManifest#empty]
/// @param manifest the manifest
/// @param chunks the records of each chunk file read, by its path; a chunk of the set read that has
///   no file has no entry
/// @param acceptances every acceptance file, in order of its number, so the first is
///   `a-000000000001`
public record IndexView(
    boolean exists,
    IndexManifest manifest,
    SortedMap<String, List<IndexRecord>> chunks,
    List<IndexAcceptance> acceptances) {
  /// Copies the chunks into code point order of their paths, and the acceptances.
  public IndexView {
    var copy = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (var entry : chunks.entrySet()) {
      copy.put(entry.getKey(), List.copyOf(entry.getValue()));
    }
    chunks = Collections.unmodifiableSortedMap(copy);
    acceptances = List.copyOf(acceptances);
  }

  /// The records of a chunk, none when it has no file.
  public List<IndexRecord> records(Chunk chunk) {
    return chunks.getOrDefault(chunk.path(), List.of());
  }

  /// A whole read can serve a later dimension-scoped check without admitting unrelated owners.
  public IndexView in(String dimension) {
    var selected = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    chunks.forEach((path, records) -> {
      if (Chunk.parse(path).orElseThrow().dimension().equals(dimension))
        selected.put(path, records);
    });
    return new IndexView(exists, manifest, selected, acceptances);
  }

  /// Release coverage is measured against the owners present before the merge. A confirmation alone
  /// needs an eligible release if the apply sends no writes.
  public boolean matches(StoredReceipt.Kind.Apply apply, PlanReading.Request request) {
    var releases = request.releases();
    if (request.cells().units().isEmpty() && releases.names().isEmpty()) return false;
    return Set.copyOf(apply.releaseChunks()).equals(Set.copyOf(releaseChunks(releases)))
        && !IndexChange.releasedSince(this, releases)
        && !IndexChange.conflictsWithScopedWrites(this, request);
  }

  /// The chunks with live primary owners or co-owners the plan releases.
  public List<StoredReceipt.ConfirmChunk> releaseChunks(PlanReading.Releases releases) {
    return releasedChunks(releases.names()).stream()
        .map(chunk -> new StoredReceipt.ConfirmChunk(chunk.cx(), chunk.cz()))
        .toList();
  }

  /// The cells of the chunk files read that hold a live record foreign to the element names: one
  /// whose `element`, or one of whose co-owners, is the id of an element of the manifest whose name
  /// is not one of them.
  public Set<Position> foreignCells(Set<String> names) {
    return foreignCells(names, Map.of());
  }

  /// The same cells, leaving out live records a scoped write retains because it writes under
  /// another role.
  ///
  /// @param scopedWrites the role name of each incoming scoped write, by position
  public Set<Position> foreignCells(Set<String> names, Map<Position, String> scopedWrites) {
    var foreign = new TreeSet<Integer>();
    manifest
        .elements()
        .forEach((name, id) -> {
          if (!names.contains(name)) {
            foreign.add(id);
          }
        });
    if (foreign.isEmpty()) {
      return Set.of();
    }

    Map<Integer, String> roleNames = roleNames();
    var cells = new LinkedHashSet<Position>();

    for (List<IndexRecord> records : chunks.values()) {
      for (IndexRecord record : records) {
        String writeRole = scopedWrites.get(record.position());
        boolean retained = writeRole != null && !writeRole.equals(roleNames.get(record.role()));
        if (record.isLive()
            && !retained
            && (foreign.contains(record.element())
                || record.coOwners().stream().anyMatch(foreign::contains))) {
          cells.add(record.position());
        }
      }
    }
    return Collections.unmodifiableSet(cells);
  }

  /// The incoming scoped writes whose cell is occupied by another live scoped role. Every live
  /// record under a scoped role occupies the cell's single scoped slot, whether it came from a
  /// write or a confirmation. Releasing the primary owner frees the slot in the same merge.
  /// Releasing only a co-owner leaves the primary owner's share live.
  ///
  /// @param scopedWrites the role name of each incoming scoped write, by position
  /// @param releases the names of the elements the same merge releases
  public Set<Position> claimedCells(
      Map<Position, String> scopedWrites, Collection<String> releases) {
    if (scopedWrites.isEmpty()) {
      return Set.of();
    }

    Map<Integer, String> roleNames = roleNames();
    Set<Integer> scoped = scopedRoles();
    Set<Integer> released = elementIds(releases);
    var cells = new LinkedHashSet<Position>();

    for (List<IndexRecord> records : chunks.values()) {
      for (IndexRecord record : records) {
        String writeRole = scopedWrites.get(record.position());
        if (writeRole != null
            && record.isLive()
            && !released.contains(record.element())
            && scoped.contains(record.role())
            && !writeRole.equals(roleNames.get(record.role()))) {
          cells.add(record.position());
        }
      }
    }
    return Collections.unmodifiableSet(cells);
  }

  /// The ids of the members of the manifest's `elements` that the names give; a name the manifest
  /// does not hold gives none.
  public Set<Integer> elementIds(Collection<String> names) {
    var ids = new TreeSet<Integer>();
    for (String name : names) {
      Integer id = manifest.elements().get(name);
      if (id != null) {
        ids.add(id);
      }
    }
    return Collections.unmodifiableSet(ids);
  }

  /// The live records, in the chunk files read, of the cells given that one of the elements holds,
  /// as its `element` or as a co-owner.
  public List<IndexRecord> heldRecords(Collection<String> names, Set<Position> cells) {
    Set<Integer> ids = elementIds(names);
    var held = new ArrayList<IndexRecord>();
    for (List<IndexRecord> records : chunks.values()) {
      for (IndexRecord record : records) {
        if (record.isLive() && record.heldBy(ids) && cells.contains(record.position())) {
          held.add(record);
        }
      }
    }

    return Collections.unmodifiableList(held);
  }

  /// The chunks of the files read that hold a live record held by one of the released elements, as
  /// its `element` or as a co-owner: the chunks the receipt keeps as `release_chunks`, in ascending
  /// order of `cx` and then `cz`.
  ///
  /// @param releases the names of the released elements
  public List<Chunk> releasedChunks(Collection<String> releases) {
    Set<Integer> released = elementIds(releases);
    if (released.isEmpty()) {
      return List.of();
    }
    var found = new ArrayList<Chunk>();
    chunks.forEach((path, records) -> {
      if (records.stream().anyMatch(record -> record.isLive() && record.heldBy(released))) {
        Chunk.parse(path).ifPresent(found::add);
      }
    });

    found.sort(Comparator.comparingLong(Chunk::cx).thenComparingLong(Chunk::cz));
    return List.copyOf(found);
  }

  /// The ids of roles that admit running water, including declarations updated by a later merge.
  public Set<Integer> runningWaterRoles() {
    var ids = new TreeSet<Integer>();
    for (IndexManifest.Role role : manifest.roles().values()) {
      if (role.runningWater()) ids.add(role.id());
    }
    return Collections.unmodifiableSet(ids);
  }

  /// The ids of the roles of the manifest whose `scoped` is true.
  public Set<Integer> scopedRoles() {
    var scoped = new TreeSet<Integer>();
    manifest
        .roles()
        .forEach((name, role) -> {
          if (role.scoped()) {
            scoped.add(role.id());
          }
        });
    return Collections.unmodifiableSet(scoped);
  }

  /// The name of each role of the manifest, by its id.
  private Map<Integer, String> roleNames() {
    var names = new TreeMap<Integer, String>();
    manifest.roles().forEach((name, role) -> names.put(role.id(), name));
    return names;
  }

  /// Whether an acceptance file holds a record whose `since` is the receipt.
  public boolean accepted(String receiptId) {
    return acceptances.stream()
        .anyMatch(
            acceptance -> acceptance.records().stream().anyMatch(r -> r.since().equals(receiptId)));
  }

  /// The count of records of the chunk files read.
  public long recordCount() {
    return chunks.values().stream().mapToLong(List::size).sum();
  }
}
