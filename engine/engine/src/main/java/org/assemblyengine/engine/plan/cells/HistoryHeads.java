package org.assemblyengine.engine.plan.cells;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.index.Chunk;
import org.assemblyengine.engine.index.IndexAcceptance;
import org.assemblyengine.engine.index.IndexManifest;
import org.assemblyengine.engine.language.OpenedWorld;
import org.assemblyengine.engine.plan.cells.ClaimDesign.Refusal;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.HistoryRow;
import org.assemblyengine.engine.plan.cells.ClaimEvidence.State;
import org.assemblyengine.engine.plan.compose.PlanCell.Role;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.receipt.ReceiptMetadata;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.sync.protocol.Position;
import org.assemblyengine.world.Coordinates;
import org.jspecify.annotations.Nullable;

/// Derive one head at a time under the world lock from the checked receipt sequence, role table and
/// numerical transitions. A final index alone cannot show spans erased by later changes.
final class HistoryHeads {
  private final OpenedWorld world;
  private final ReceiptStore store;
  private final Map<String, Role> roles;

  HistoryHeads(OpenedWorld world, Map<String, Role> roles) {
    this.world = world;
    this.store = new ReceiptStore(world);
    this.roles = Map.copyOf(roles);
  }

  /// A checked selection can be empty. Absence means the earlier inverse's affected spans are
  /// unknown. Request cells, confirmations and releases already cover an ordinary apply.
  record Transition(Optional<StoredReceipt> target, Optional<Set<Chunk>> spans) {
    static final Transition APPLY = new Transition(Optional.empty(), Optional.empty());
  }

  /// A sent request's dimension and unit members still need the selected body. Check every
  /// independently available declaration, including the paths named directly by the receipt.
  void check(HistoryHead head, ReceiptMetadata receipt, Map<String, HistoryHead> earlier)
      throws IOException {
    var dimension = head.dimension();
    var claims =
        receipt.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint).map(Fingerprint::new);
    if (!head.claims().equals(claims)
        || !head.request().equals(receipt.request())
        || !head.body().equals(receipt.body())
        || !dimension.equals(receipt.offlineDimension().orElse(dimension))
        || (claims.isPresent() && !head.complete()))
      throw ClaimHistory.refusal(head.path(), "history head differs from receipt declarations");
    var paths = new Paths();
    store.supports(receipt, at -> paths.dependency(Chunk.of(dimension, at)));
    switch (receipt.kind()) {
      case StoredReceipt.Kind.Apply apply -> {
        if (!head.complete()) throw ClaimHistory.refusal(head.path(), "incomplete apply");
        paths.apply(dimension, apply);
        if (claims.isEmpty()
            && receipt.request().isEmpty()
            && (!head.chunks().equals(List.copyOf(paths.chunks)) || !head.dependencies().isEmpty()))
          throw ClaimHistory.refusal(head.path(), "unexpected paths in offline apply");
      }
      case StoredReceipt.Kind.Rollback inverse -> {
        paths.left(dimension, inverse);
        checkTarget(head, earlier.get(inverse.rollsBack()));
      }
    }
    if (!paths.chunks.stream().allMatch(head::hasChunk)
        || !paths.dependencies.stream().allMatch(head::hasDependency))
      throw ClaimHistory.refusal(head.path(), "missing declared history paths");
    checkKeys(head, receipt, earlier);
  }

  private static void checkTarget(HistoryHead head, @Nullable HistoryHead target) throws Refusal {
    if (target == null
        || !target.dimension().equals(head.dimension())
        || (head.claims().isEmpty()
            && head.complete()
            && !target.chunks().stream().allMatch(head::hasChunk)))
      throw ClaimHistory.refusal(head.path(), "inconsistent inverse head");
  }

  /// An incomplete inverse has already established the identity of its target above.
  private static void checkKeys(
      HistoryHead head, ReceiptMetadata receipt, Map<String, HistoryHead> earlier) throws Refusal {
    var keys = new LinkedHashSet<>(head.chunks());
    keys.addAll(head.dependencies());
    if (!head.complete() && receipt.kind() instanceof StoredReceipt.Kind.Rollback inverse)
      keys.addAll(earlier.get(inverse.rollsBack()).chunks());
    if (!keys.equals(head.previous().keySet()))
      throw ClaimHistory.refusal(head.path(), "wrong history link paths");
  }

  /// Only indexed changes have heads, including an apply later marked rolled back.
  Optional<HistoryHead> receipt(StoredReceipt receipt, Transition transition) throws IOException {
    if (receipt.indexAfter().isEmpty()
        || !(receipt.status() instanceof StoredReceipt.Status.Done
            || receipt.status() instanceof StoredReceipt.Status.RolledBack)) {
      return Optional.empty();
    }
    return Optional.of(proposed(receipt, transition));
  }

  /// Refuse damaged evidence at the request path before walking the checked receipt. The locked
  /// readers share the original bytes, and the walk still validates the complete request.
  HistoryHead selected(StoredReceipt receipt, Transition transition) throws IOException {
    if (!receipt.indexOnly()) {
      var path = store.directory() + "/" + receipt.id() + "/request.json";
      ClaimHistory.checked(world, path, receipt.requestFingerprint(), ClaimHistory.Use.HEAD);
    }
    return proposed(receipt, transition);
  }

  /// A proposal is projected before its manifest exists. The checked physical receipt supplies the
  /// result, while an offline decision commits the prepared body with state done.
  HistoryHead proposed(StoredReceipt receipt, Transition transition) throws IOException {
    String path = store.directory() + "/" + receipt.id();
    var paths = new Paths();
    var request = store.walk(receipt, cell -> paths.request(cell.at()));
    String dimension = request.dimension();
    paths.requestPaths(dimension);
    store.supports(receipt, at -> paths.dependency(Chunk.of(dimension, at)));
    var claims = receipt.claimEntry().flatMap(StoredReceipt.ClaimEntry::fingerprint);
    if (claims.isPresent()) {
      paths.rows(dimension, rows(receipt, dimension, path, claims.orElseThrow()));
    }
    var possible = new LinkedHashSet<String>();
    boolean complete =
        switch (receipt.kind()) {
          case StoredReceipt.Kind.Apply apply -> {
            paths.apply(dimension, apply);
            yield true;
          }
          case StoredReceipt.Kind.Rollback inverse -> {
            paths.left(dimension, inverse);
            possible.addAll(targetChunks(path, receipt, inverse, transition, dimension));
            yield claims.isPresent()
                || transition.spans().isPresent()
                || paths.chunks.containsAll(possible);
          }
        };
    for (var chunk : transition.spans().orElseGet(Set::of)) {
      if (!chunk.dimension().equals(dimension))
        throw ClaimHistory.refusal(path, "wrong span dimension");
      paths.chunks.add(chunk.path());
    }
    var projection = new LinkedHashMap<>(store.prefixReceipt(receipt).members());
    projection.remove("index");
    // An offline decision can commit while the physical receipt still says prepared.
    projection.put("state", RecipeJson.string("done"));
    var kind =
        receipt.kind() instanceof StoredReceipt.Kind.Apply
            ? HistoryHead.Kind.APPLY
            : HistoryHead.Kind.ROLLBACK;
    return new HistoryHead(
        world.world(),
        receipt.id(),
        kind,
        dimension,
        complete,
        List.copyOf(paths.chunks),
        List.copyOf(paths.dependencies),
        paths.previous(complete ? Set.of() : possible),
        Fingerprint.of(new JsonObject(projection)),
        claims.map(Fingerprint::new),
        receipt.indexOnly()
            ? Optional.empty()
            : Optional.of(new Fingerprint(receipt.requestFingerprint())));
  }

  /// Ordinary unmerge visits only the target's request, confirmation and release chunks. If the
  /// inverse already names them all, an unknown span selection cannot add any paths. Otherwise the
  /// target gives only an upper bound, not evidence of changes in the uncovered chunks.
  private Set<String> targetChunks(
      String path,
      StoredReceipt receipt,
      StoredReceipt.Kind.Rollback inverse,
      Transition transition,
      String dimension)
      throws IOException {
    var applied =
        transition.target().orElseThrow(() -> ClaimHistory.refusal(path, "missing inverse target"));
    if (!applied.id().equals(inverse.rollsBack())
        || !(applied.kind() instanceof StoredReceipt.Kind.Apply apply)
        || applied.indexAfter().isEmpty()
        || applied.number() >= receipt.number()) {
      throw ClaimHistory.refusal(path, "wrong inverse target");
    }
    var possible = new Paths();
    if (!store.walk(applied, cell -> possible.request(cell.at())).dimension().equals(dimension))
      throw ClaimHistory.refusal(path, "wrong inverse target");
    possible.requestPaths(dimension);
    possible.apply(dimension, apply);
    return possible.chunks;
  }

  /// Resolve packed unit references and role declarations only after checking the file digest.
  private List<HistoryRow> rows(
      StoredReceipt receipt, String dimension, String path, String expected) throws Refusal {
    String file = path + "/claims.json";
    byte[] bytes = ClaimHistory.checked(world, file, expected, ClaimHistory.Use.HEAD);
    var identity = new ClaimFiles.Identity(world.world(), dimension, world.features());
    try {
      // A failed proposal has no head and may declare a role that never reached the index.
      // Its paths still constrain the history needed to check its before states.
      if (receipt.status() instanceof StoredReceipt.Status.Failed
          || receipt.status() instanceof StoredReceipt.Status.FailedUnanswered) {
        return ClaimFiles.readForRecovery(
                identity, receipt.claimEntry().orElseThrow().assembly(), roles, bytes)
            .rows();
      }
      return ClaimFiles.readReceipt(
          identity, receipt.claimEntry().orElseThrow().assembly(), roles, bytes);
    } catch (Abort | IllegalArgumentException e) {
      throw ClaimHistory.refusal(file, String.valueOf(e.getMessage()));
    }
  }

  /// Imported acceptances retain local element spellings in their historical projection.
  HistoryHead acceptance(long number, IndexAcceptance acceptance) throws Refusal {
    String path = IndexAcceptance.path(number);
    String dimension = acceptance.dimension();
    var paths = new Paths();
    for (var record : acceptance.records()) {
      paths.chunks.add(Chunk.of(dimension, record.at()).path());
    }
    try {
      if (acceptance.claims().isPresent()) {
        paths.rows(
            dimension, ClaimFiles.readAcceptance(roles, acceptance.claims().orElseThrow(), path));
      }
    } catch (Abort | IllegalArgumentException e) {
      throw ClaimHistory.refusal(path, String.valueOf(e.getMessage()));
    }
    if (!(CanonicalJson.read(acceptance.prefixBytes(world, number))
        instanceof ReadResult.Accepted(JsonObject object))) {
      throw ClaimHistory.refusal(path, "invalid acceptance projection");
    }
    var projection = new LinkedHashMap<>(object.members());
    projection.remove("after");
    return new HistoryHead(
        world.world(),
        IndexAcceptance.id(number),
        HistoryHead.Kind.ACCEPTANCE,
        dimension,
        true,
        List.copyOf(paths.chunks),
        List.copyOf(paths.dependencies),
        paths.previous(Set.of()),
        Fingerprint.of(new JsonObject(projection)),
        Optional.empty(),
        Optional.empty());
  }

  /// Collect each distinct chunk once per list, even for many cells of one request unit.
  private static final class Paths {
    private final Set<StoredReceipt.ConfirmChunk> request = new LinkedHashSet<>();
    private final Set<String> chunks = new TreeSet<>(CodePointOrder.INSTANCE);
    private final Set<String> dependencies = new TreeSet<>(CodePointOrder.INSTANCE);

    /// An incomplete inverse must also link every chunk the target could have changed.
    Map<String, Optional<IndexManifest.Head>> previous(Set<String> possible) {
      var links = new LinkedHashMap<String, Optional<IndexManifest.Head>>();
      for (var path : chunks) links.put(path, Optional.empty());
      for (var path : dependencies) links.put(path, Optional.empty());
      for (var path : possible) links.put(path, Optional.empty());
      return links;
    }

    /// The request outline supplies the dimension after the streaming walk.
    void request(Position at) {
      request.add(
          new StoredReceipt.ConfirmChunk(
              Math.floorDiv(at.x(), Coordinates.CHUNK_SIZE),
              Math.floorDiv(at.z(), Coordinates.CHUNK_SIZE)));
    }

    /// Every request cell is both a changed position and a unit member.
    void requestPaths(String dimension) {
      for (var chunk : request) {
        var path = new Chunk(dimension, chunk.cx(), chunk.cz()).path();
        chunks.add(path);
        dependencies.add(path);
      }
    }

    void dependency(Chunk chunk) {
      dependencies.add(chunk.path());
    }

    /// An index-only apply can change ownership without writing any cells.
    void apply(String dimension, StoredReceipt.Kind.Apply apply) {
      for (var chunk : apply.confirmChunks())
        chunks.add(new Chunk(dimension, chunk.cx(), chunk.cz()).path());
      for (var chunk : apply.releaseChunks())
        chunks.add(new Chunk(dimension, chunk.cx(), chunk.cz()).path());
    }

    /// A skipped unit remains a dependency even if its inverse writes nothing.
    void left(String dimension, StoredReceipt.Kind.Rollback inverse) {
      for (var cell : inverse.left()) {
        var chunk = Chunk.of(dimension, new Position(cell.x(), cell.y(), cell.z()));
        chunks.add(chunk.path());
        dependency(chunk);
      }
    }

    /// Hidden-only changes can leave no numerical span.
    void rows(String dimension, List<HistoryRow> rows) {
      for (var row : rows) {
        chunks.add(Chunk.of(dimension, Coordinates.toSync(row.at())).path());
        row.before().ifPresent(state -> contributions(dimension, state));
        row.after().ifPresent(state -> contributions(dimension, state));
      }
    }

    /// Include the entire group and its supports, even for a hidden contribution.
    void contributions(String dimension, State state) {
      for (var claim : state.claims()) {
        for (var at : claim.unit()) dependency(Chunk.of(dimension, Coordinates.toSync(at)));
        for (var at : claim.supports()) dependency(Chunk.of(dimension, Coordinates.toSync(at)));
      }
    }
  }
}
