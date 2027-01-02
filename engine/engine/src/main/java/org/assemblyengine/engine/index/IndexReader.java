package org.assemblyengine.engine.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.conversion.evidence.ArchiveEntry;
import org.assemblyengine.engine.conversion.evidence.ConversionInventory;
import org.assemblyengine.engine.conversion.evidence.HistoryReads;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.receipt.ReceiptIdentity;
import org.assemblyengine.engine.receipt.ReceiptMetadata;
import org.assemblyengine.engine.receipt.ReceiptStore;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Position;
import org.jspecify.annotations.Nullable;

/// Reads the ownership index of a site, the whole of it or the part that a set of chunks is in, and
/// refuses it exactly when it breaks a requirement of the reader. It reads no plan and loads no
/// extension.
///
/// The checks run in this order, and the first broken requirement is the one reported: a pending
/// change, the paths of the files, the numbering of the acceptance files and then each of them in
/// order of its number, the manifest's presence, form, schema, tables and receipt, then each chunk
/// file in code point order of its path, and last a member of `files` with no file.
///
/// What an accepted reading guarantees of the records it holds, for every chunk file it read:
///
/// - The records are in strictly ascending [IndexRecord#ORDER] (`y`, `z`, `x`, role, `since`), and
///   every record's cell is inside the chunk.
/// - Every role and element a record names is in the manifest, and its co-owners ascend and do not
///   include the element.
/// - A record's `since` and `until` are receipt numbers in order, or `until` is 0 while it is live.
///   Two records of one cell and role do not overlap: the earlier one is retired before the later
///   one begins.
/// - Every `since`, and every `until` of a retired record, is the number of an apply receipt that
///   finished with an index, and no two live records of scoped roles share a cell.
///
/// Chunk coverage differs by entry. [#whole] reads every chunk file, so every member of the
/// manifest's `files` has a file and every chunk file is listed. [#part(Path, List, Collection)]
/// reads the chunks asked for; [#partWithDimension] adds every listed chunk of a dimension.
/// [#forPlan] adds the plan dimension only when the captured table names an absent element. A chunk
/// with no file has no records, but a requested chunk whose listed file is missing is refused.
///
/// A broken requirement is thrown as [Abort] from wherever it is found and caught once, in the
/// public entry that is reading.
public final class IndexReader {
  /// The index's directory in the site.
  public static final String INDEX = "index";

  /// The commit point of a change, relative to the site. The file exists only while a change to the
  /// index is half made.
  public static final String PENDING = ".ae/index/pending.json";

  /// The world index, relative to the world root.
  public static String directory(WorldView layout) {
    return layout.store().getFileName() + "/ownership";
  }

  /// The journal of a world index change.
  public static String pending(WorldView layout) {
    return directory(layout) + "/pending.json";
  }

  private final Path site;
  private final @Nullable WorldView layout;
  private final String indexPath;
  private final String manifestPath;
  private final String pendingPath;
  private final Heads headsMode;

  /// Readers without full replay must refuse a manifest carrying heads.
  private enum Heads {
    ABSENT,
    REQUIRED
  }

  // The highest receipt number, of `r-999999999999`.
  private static final long LAST_RECEIPT = 999_999_999_999L;

  /// Choose a namespace once and keep it for all evidence inspected in this read.
  private IndexReader(Path site, @Nullable WorldView layout) {
    this(site, layout, Heads.ABSENT);
  }

  /// Select the evidence expected for the whole read before inspecting any paths.
  private IndexReader(Path site, @Nullable WorldView layout, Heads headsMode) {
    this.site = site;
    this.layout = layout;
    this.headsMode = headsMode;
    indexPath = layout == null ? INDEX : directory(layout);
    manifestPath = indexPath + "/" + IndexManifest.NAME;
    pendingPath = layout == null ? PENDING : pending(layout);
  }

  /// A rule the index breaks, thrown inside the reader and returned as a refusal placed at the
  /// path.
  private static Abort breaks(Cause cause, String path, String reason) {
    return new Abort(new Refusal(cause, reason, Optional.of(path)));
  }

  /// A file under `index/`, told by its path alone.
  private sealed interface Member {
    /// `manifest.json`.
    record Manifest() implements Member {}

    /// An acceptance file, by its path relative to `index/`.
    record Acceptance(String path) implements Member {}

    /// A chunk file, by the chunk its path names.
    record Chunked(Chunk chunk) implements Member {}
  }

  /// The files of `index/` sorted by what they are, each in code point order of its path.
  ///
  /// @param hasManifest whether `manifest.json` is there
  /// @param acceptancePaths the acceptance files' paths relative to `index/`
  /// @param chunks the chunks that the chunk files are of
  /// @param claims the paths of all shared claim companions
  /// @param heads the history head paths in file order
  private record Listing(
      boolean hasManifest,
      List<String> acceptancePaths,
      List<Chunk> chunks,
      List<String> claims,
      List<String> heads) {}

  /// What the records of a chunk file are held against: the ids the manifest gives, and the numbers
  /// of the receipts that merged into the index.
  ///
  /// @param elements the id of every element in the manifest
  /// @param roles the id of every role in the manifest
  /// @param scopedRoles the id of every scoped role in the manifest
  /// @param merged the number of every apply receipt that finished with an index
  private record Known(
      Set<Integer> elements, Set<Integer> roles, Set<Integer> scopedRoles, Set<Long> merged) {

    /// What the manifest and the receipts of the store make known.
    static Known of(IndexManifest manifest, List<? extends ReceiptIdentity> receipts) {
      Set<Integer> elements = new TreeSet<>(manifest.elements().values());
      Set<Integer> roles = ids(manifest.roles().values().stream());
      Set<Integer> scopedRoles =
          ids(manifest.roles().values().stream().filter(IndexManifest.Role::scoped));
      Set<Long> merged =
          receipts.stream()
              .filter(Known::mergedApply)
              .map(ReceiptIdentity::number)
              .collect(Collectors.toCollection(TreeSet::new));

      return new Known(elements, roles, scopedRoles, merged);
    }

    /// The ids of the roles, ascending.
    private static Set<Integer> ids(Stream<IndexManifest.Role> roles) {
      return roles.map(IndexManifest.Role::id).collect(Collectors.toCollection(TreeSet::new));
    }

    /// Whether a record may name the receipt: an apply that is `done` or `rolled_back`, with
    /// `index`.
    private static boolean mergedApply(ReceiptIdentity receipt) {
      boolean ended =
          receipt.status() instanceof StoredReceipt.Status.Done
              || receipt.status() instanceof StoredReceipt.Status.RolledBack;

      return receipt.kind() instanceof StoredReceipt.Kind.Apply
          && ended
          && receipt.indexAfter().isPresent();
    }
  }

  /// Reads the whole index, with the receipts of the store that the receipt reader accepted.
  public static Reading<IndexView> whole(Path site, List<StoredReceipt> receipts)
      throws EngineIoException {
    return new IndexReader(site, null).whole(receipts);
  }

  /// Reads the whole world's ownership history under the declared identity.
  public static Reading<IndexView> whole(WorldView layout, List<StoredReceipt> receipts)
      throws EngineIoException {
    return new IndexReader(layout.root(), layout).whole(receipts);
  }

  /// Use the caller's checked receipt sequence, including any temporary failure during settlement.
  /// The caller must replay the bodies and compare their projections under the same lock.
  public static Reading<IndexView> shared(WorldView layout, List<StoredReceipt> receipts)
      throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS))
      throw new IllegalArgumentException("Expected shared_claims.");
    return new IndexReader(layout.root(), layout, Heads.REQUIRED).whole(receipts);
  }

  /// The checked inputs to a shared history replay, before comparison with the head projections.
  public record Inventory(List<StoredReceipt> receipts, IndexView index) {}

  /// Planning checks the complete index against declarations before selecting receipt bodies.
  public record PlanningInventory(List<ReceiptMetadata> receipts, IndexView index) {}

  /// Require both trees and the complete index before planning can choose any request bodies.
  public static Reading<PlanningInventory> planningInventory(WorldView layout)
      throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS))
      throw new IllegalArgumentException("Expected shared_claims.");
    var reader = new IndexReader(layout.root(), layout, Heads.REQUIRED);
    var store = new ReceiptStore(layout);
    try {
      reader.pending();
      reader.checkTree(reader.indexPath);
      reader.checkTree(store.directory());
      var receipts = store.planningMetadata();
      return reader.whole(receipts).map(index -> new PlanningInventory(receipts, index));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Check both file trees before reading any receipt, acceptance or manifest bytes. The caller
  /// must still replay the checked bodies and compare the resulting heads under the world lock.
  public static Reading<Inventory> inventory(WorldView layout) throws EngineIoException {
    if (!layout.features().contains(WorldFormat.SHARED_CLAIMS))
      throw new IllegalArgumentException("Expected shared_claims.");
    var reader = new IndexReader(layout.root(), layout, Heads.REQUIRED);
    var store = new ReceiptStore(layout);
    try {
      reader.checkTree(reader.indexPath);
      reader.checkTree(store.directory());
      return switch (store.read()) {
        case Reading.Refused<List<StoredReceipt>>(var reason) -> new Reading.Refused<>(reason);
        case Reading.Accepted<List<StoredReceipt>>(var receipts) ->
            reader.whole(receipts).map(index -> new Inventory(receipts, index));
      };
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The activation decision's checked replacement and its installed prefix.
  public record Activation(
      Optional<byte[]> replacement,
      Optional<Fingerprint> previous,
      Set<String> installed,
      Optional<Fingerprint> removedScope) {}

  /// Replay the earlier index through the same readers after any prefix of activation. The caller
  /// has checked the exact installed destinations and remaining sources.
  public static Reading<Inventory> activation(WorldView earlier, Activation activation)
      throws EngineIoException {
    if (earlier.features().contains(WorldFormat.SHARED_CLAIMS))
      throw new IllegalArgumentException("Expected the earlier declaration.");
    var reader = new IndexReader(earlier.root(), earlier);
    var store = new ReceiptStore(earlier);
    try {
      reader.checkTree(reader.indexPath);
      reader.checkTree(store.directory());
      if (earlier.origin().isPresent() && ConversionInventory.read(earlier).isEmpty())
        throw breaks(Cause.INCONSISTENT, reader.indexPath, "missing checked conversion inventory");
      return switch (store.read()) {
        case Reading.Refused<List<StoredReceipt>>(var reason) -> new Reading.Refused<>(reason);
        case Reading.Accepted<List<StoredReceipt>>(var receipts) -> {
          if (activation.previous().isEmpty())
            yield reader.whole(receipts).map(index -> new Inventory(receipts, index));
          yield new Reading.Accepted<>(
              new Inventory(receipts, reader.earlierIndex(earlier, receipts, activation)));
        }
      };
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Only the established prefix may shadow earlier paths. Every numerical chunk and acceptance
  /// still comes from disk, even after the old manifest has been replaced.
  private IndexView earlierIndex(
      WorldView earlier, List<StoredReceipt> receipts, Activation activation)
      throws EngineIoException {
    var previous = activation.previous().orElseThrow();
    var listing = listing(null, activation.installed());
    var acceptances = acceptances(receipts, listing.acceptancePaths());
    var bytes = earlierBytes(earlier, activation.replacement().orElseThrow(), previous);
    if (!Fingerprint.of(bytes).equals(previous))
      throw breaks(Cause.INCONSISTENT, manifestPath, "changed earlier manifest");
    var manifest = manifest(receipts, acceptances, bytes, activation.removedScope().orElse(null));
    var known = Known.of(manifest, receipts);
    var chunks = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (var chunk : listing.chunks()) {
      chunks.put(chunk.path(), chunk(manifest, known, chunk, null));
    }
    everyListedFileRead(manifest, chunks);
    return new IndexView(true, manifest, chunks, acceptances);
  }

  /// A still-imported manifest used local names and no world identity.
  private byte[] earlierBytes(WorldView earlier, byte[] replacement, Fingerprint previous) {
    var value = canonical(replacement, manifestPath, "the manifest is not canonical JSON");
    if (!(value instanceof JsonObject object))
      throw breaks(Cause.INVALID_MEMBERS, manifestPath, "expected an object");
    var fields = new TreeMap<>(object.members());
    fields.keySet().removeAll(List.of("features", "claims", "heads", "last"));
    if (earlier
        .historyPrefix()
        .flatMap(WorldView.LegacyHistory::manifest)
        .equals(Optional.of(previous.text()))) {
      fields.remove("format");
      fields.remove("world");
      if (!(fields.get("elements") instanceof JsonObject elements))
        throw breaks(Cause.INVALID_MEMBERS, manifestPath, "expected an element table");
      var local = new TreeMap<String, JsonValue>();
      elements.members().forEach((name, id) -> local.put(earlier.scope().local(name), id));
      fields.put("elements", new JsonObject(local));
    }
    return CanonicalJson.write(new JsonObject(fields));
  }

  /// The walk never follows a directory link. Check the ancestors first because even a no-follow
  /// walk would otherwise traverse a link above its starting directory.
  private void checkTree(String directory) throws EngineIoException {
    var tree = site.resolve(directory);
    try {
      WorldView.checkManagedParent(site, tree);
      if (Files.notExists(tree, LinkOption.NOFOLLOW_LINKS)) return;
      for (var file : DirectoryTree.paths(tree)) {
        var info = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!info.isDirectory() && !ArchiveEntry.singleFile(file, info))
          throw breaks(
              Cause.WRONG_FILES,
              SiteDirectory.relative(site, file),
              "linked or irregular history file");
      }
    } catch (WorldView.Invalid invalid) {
      throw breaks(Cause.WRONG_FILES, invalid.path(), "linked history directory");
    } catch (IOException failure) {
      throw new EngineIoException(directory, "checking history paths", failure);
    }
  }

  /// A full read checks every file named by the manifest, including retired records.
  private Reading<IndexView> whole(List<? extends ReceiptIdentity> receipts)
      throws EngineIoException {
    return whole(receipts, null);
  }

  /// Only the locked journal can supply the proposed files in place of the installed bytes.
  private record Proposed(Map<String, byte[]> files, Set<String> removed, Optional<byte[]> before) {
    Optional<String> head() {
      return files.keySet().stream().filter(IndexReader::isHead).findFirst();
    }

    Optional<String> acceptance() {
      return files.keySet().stream()
          .filter(path -> IndexAcceptance.number(path).isPresent())
          .findFirst();
    }

    byte[] manifest() {
      return java.util.Objects.requireNonNull(files.get(IndexManifest.NAME));
    }
  }

  /// Use the exact checked journal bytes for the proposed manifest and chunk files.
  static Reading<IndexView> proposed(
      WorldView layout,
      List<StoredReceipt> receipts,
      byte[] manifest,
      Map<String, byte[]> files,
      Set<String> removed,
      byte @Nullable [] before)
      throws EngineIoException {
    var entries = new TreeMap<>(files);
    entries.put(IndexManifest.NAME, manifest);
    var change = new Proposed(entries, removed, Optional.ofNullable(before));
    return new IndexReader(layout.root(), layout, Heads.REQUIRED).whole(receipts, change);
  }

  /// Recovery uses the same ownership checks with the journal's proposed files in view.
  private Reading<IndexView> whole(
      List<? extends ReceiptIdentity> receipts, @Nullable Proposed proposed)
      throws EngineIoException {
    try {
      if (proposed == null) pending();
      checkSettlementPaths();

      Listing listing = listing(proposed);
      List<IndexAcceptance> acceptances =
          proposed == null
              ? acceptances(receipts, listing.acceptancePaths())
              : proposedAcceptances(receipts, listing.acceptancePaths(), proposed);
      IndexManifest manifest =
          proposed != null
              ? manifest(receipts, acceptances, proposed.manifest())
              : listing.hasManifest() ? manifest(receipts, acceptances) : emptyManifest(receipts);

      if (proposed != null) checkPrevious(receipts, acceptances, manifest, proposed);
      checkHeads(manifest, listing.heads(), proposed);
      Known known = Known.of(manifest, receipts);
      SortedMap<String, List<IndexRecord>> read = new TreeMap<>(CodePointOrder.INSTANCE);
      var numerical = new TreeSet<String>(CodePointOrder.INSTANCE);
      listing.chunks().forEach(chunk -> numerical.add(chunk.path()));
      var present = new TreeSet<>(listing.claims());
      if (proposed != null) {
        numerical.removeAll(proposed.removed());
        present.removeAll(proposed.removed());
        for (var path : proposed.files().keySet()) {
          if (!isChunk(path)) continue;
          if (Chunk.parseClaims(path).isPresent()) present.add(path);
          else numerical.add(path);
        }
      }
      for (var path : numerical) {
        var chunk = Chunk.parse(path).orElseThrow();
        var bytes = proposed == null ? null : proposed.files().get(path);
        read.put(path, chunk(manifest, known, chunk, bytes));
      }
      everyListedFileRead(manifest, read);
      checkCompanions(manifest, present);

      return new Reading.Accepted<>(
          new IndexView(
              proposed != null || listing.hasManifest(),
              manifest,
              new TreeMap<>(read),
              acceptances));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// A shared read must check both trees even when the caller already checked the receipts.
  private void checkSettlementPaths() throws EngineIoException {
    if (headsMode == Heads.REQUIRED) {
      checkTree(indexPath);
      checkTree(new ReceiptStore(java.util.Objects.requireNonNull(layout)).directory());
    }
  }

  /// The pending acceptance can already be installed. Exclude it from the prior sequence and
  /// require its exact bytes at the next number, whether staged or installed.
  private List<IndexAcceptance> proposedAcceptances(
      List<? extends ReceiptIdentity> receipts, List<String> paths, Proposed proposed)
      throws EngineIoException {
    if (proposed.acceptance().isEmpty()) return acceptances(receipts, paths);
    var path = proposed.acceptance().orElseThrow();
    var previous = paths.stream().filter(name -> !name.equals(path)).toList();
    var all = new ArrayList<>(acceptances(receipts, previous));
    if (!path.equals(IndexAcceptance.path(all.size() + 1L)))
      throw breaks(Cause.INCONSISTENT, path, "unexpected acceptance number");
    var shown = indexPath + "/" + path;
    var bytes = java.util.Objects.requireNonNull(proposed.files().get(path));
    if (paths.contains(path) && !java.util.Arrays.equals(bytes, read(site.resolve(shown), shown)))
      throw breaks(Cause.INCONSISTENT, shown, "installed acceptance differs from the journal");
    var value = canonical(bytes, shown, "the acceptance file is not canonical JSON");
    var next =
        IndexAcceptance.parse(
            Tree.of(value, Cause.INVALID_MEMBERS, shown, shown), new IndexScope(layout, false));
    if (next.claims().isEmpty())
      throw breaks(Cause.INCONSISTENT, shown, "missing shared acceptance evidence");
    all.add(next);
    return all;
  }

  /// The installed manifest is either the exact proposed one or the previous checked manifest.
  private void checkPrevious(
      List<? extends ReceiptIdentity> receipts,
      List<IndexAcceptance> acceptances,
      IndexManifest proposed,
      Proposed change)
      throws EngineIoException {
    boolean accepting = change.acceptance().isPresent();
    var prior = accepting ? receipts : receipts.subList(0, receipts.size() - 1);
    var earlier = accepting ? acceptances.subList(0, acceptances.size() - 1) : acceptances;
    var previous = previousManifest(prior, earlier, change);
    checkAppend(previous, proposed, change);
    if ((accepting || receipts.getLast().kind() instanceof StoredReceipt.Kind.Rollback)
        && (!proposed.elements().equals(previous.elements())
            || !proposed.roles().equals(previous.roles()))) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "inverse changed the numerical tables");
    }
    if (!proposed.elements().entrySet().containsAll(previous.elements().entrySet())
        || proposed.nextElement() - previous.nextElement()
            != proposed.elements().size() - previous.elements().size()
        || !proposed.roles().entrySet().containsAll(previous.roles().entrySet())
        || proposed.nextRole() - previous.nextRole()
            != proposed.roles().size() - previous.roles().size()) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "shared change altered existing ids");
    }
    var expected = new TreeMap<>(previous.files());
    expected.putAll(previous.claims().orElseGet(TreeMap::new));
    for (var removed : change.removed()) {
      if (expected.remove(removed) == null)
        throw breaks(Cause.INCONSISTENT, removed, "missing earlier chunk");
    }
    change.files().forEach((name, bytes) -> expected.put(name, Fingerprint.of(bytes).text()));
    expected.remove(IndexManifest.NAME);
    change.acceptance().ifPresent(expected::remove);
    change.head().ifPresent(expected::remove);
    var actual = new TreeMap<>(proposed.files());
    actual.putAll(proposed.claims().orElseThrow());
    if (!expected.equals(actual)) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "shared change differs from the journal");
    }
  }

  /// Even after installation the retained bytes must match the preceding history. An installed
  /// proposal also proves that every named destination has reached its final state.
  private IndexManifest previousManifest(
      List<? extends ReceiptIdentity> prior, List<IndexAcceptance> acceptances, Proposed change)
      throws EngineIoException {
    var path = site.resolve(manifestPath);
    var before = change.before().orElse(null);
    var previous = before == null ? emptyManifest(prior) : manifest(prior, acceptances, before);
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
      if (before != null)
        throw breaks(Cause.INCONSISTENT, manifestPath, "missing preceding manifest");
      return previous;
    }
    var installed = read(path, manifestPath);
    if (java.util.Arrays.equals(installed, before)) return previous;
    if (!java.util.Arrays.equals(installed, change.manifest()))
      throw breaks(Cause.INCONSISTENT, manifestPath, "unexpected installed manifest");
    for (var entry : change.files().entrySet()) {
      var shown = indexPath + "/" + entry.getKey();
      if (!java.util.Arrays.equals(read(site.resolve(shown), shown), entry.getValue()))
        throw breaks(Cause.INCONSISTENT, shown, "installed bytes differ from the journal");
    }
    for (var removed : change.removed()) {
      if (!Files.notExists(site.resolve(indexPath).resolve(removed), LinkOption.NOFOLLOW_LINKS))
        throw breaks(Cause.INCONSISTENT, removed, "removed chunk is still present");
    }
    return previous;
  }

  /// Only the proposed record can extend the ordered history. An already installed head must have
  /// the decision's exact bytes even if the manifest rename has yet to happen.
  private void checkAppend(IndexManifest previous, IndexManifest proposed, Proposed change)
      throws EngineIoException {
    var prefix = previous.heads().orElseGet(List::of);
    var history = proposed.heads().orElseThrow();
    if (history.size() != prefix.size() + 1 || !history.subList(0, prefix.size()).equals(prefix))
      throw breaks(Cause.INCONSISTENT, manifestPath, "expected one appended history head");
    var last = history.getLast();
    var path = "heads/" + last.id() + ".json";
    var bytes = change.files().get(path);
    if (bytes == null
        || !Fingerprint.of(bytes).equals(last.fingerprint())
        || change.files().keySet().stream().filter(IndexReader::isHead).count() != 1)
      throw breaks(Cause.INCONSISTENT, path, "expected one matching head put");
    var shown = indexPath + "/" + path;
    checkLinks(previous, proposed, last, shown, bytes);
    var target = site.resolve(shown);
    if (!Files.notExists(target, LinkOption.NOFOLLOW_LINKS)
        && !java.util.Arrays.equals(bytes, read(target, shown)))
      throw breaks(Cause.INCONSISTENT, shown, "installed head differs from the journal");
  }

  /// The retained manifest must be exactly the predecessor of the proposed map. Full replay
  /// independently checks the head's paths and links against the complete receipt sequence.
  private void checkLinks(
      IndexManifest previous,
      IndexManifest proposed,
      IndexManifest.Head pair,
      String path,
      byte[] bytes) {
    var value = canonical(bytes, path, "the history head is not canonical JSON");
    var root = Tree.of(value, Cause.INVALID_MEMBERS, path, path);
    var links = IndexManifest.Head.previous(root.member("previous"));
    var expected = new TreeMap<String, IndexManifest.Head>();
    previous.last().ifPresent(expected::putAll);
    for (var link : links.entrySet()) {
      if (!link.getValue().head().equals(Optional.ofNullable(expected.put(link.getKey(), pair))))
        throw breaks(Cause.INCONSISTENT, path, "wrong preceding history link");
    }
    if (!expected.equals(proposed.last().orElseThrow()))
      throw breaks(Cause.INCONSISTENT, manifestPath, "wrong last history links");
  }

  /// Reads the manifest, every acceptance file and the chunk files of the chunks given, with the
  /// receipts of the store that the receipt reader accepted.
  public static Reading<IndexView> part(
      Path site, List<StoredReceipt> receipts, Collection<Chunk> chunks) throws EngineIoException {
    return new IndexReader(site, null).part(receipts, chunks, _ -> Set.of());
  }

  /// Reads selected world chunks with the complete owner table and acceptance sequence.
  public static Reading<IndexView> part(
      WorldView layout, List<StoredReceipt> receipts, Collection<Chunk> chunks)
      throws EngineIoException {
    return new IndexReader(layout.root(), layout).part(receipts, chunks, _ -> Set.of());
  }

  /// Reads the part of the index as [#part(Path, List, Collection)] does, with every chunk file of
  /// `dimension` that the manifest lists as well: the part of the index that the records of a
  /// release are found in.
  public static Reading<IndexView> partWithDimension(
      Path site, List<StoredReceipt> receipts, Collection<Chunk> chunks, String dimension)
      throws EngineIoException {
    return new IndexReader(site, null).part(receipts, chunks, _ -> Set.of(dimension));
  }

  /// Includes all records of the dimension in a world read for a release.
  public static Reading<IndexView> partWithDimension(
      WorldView layout, List<StoredReceipt> receipts, Collection<Chunk> chunks, String dimension)
      throws EngineIoException {
    return new IndexReader(layout.root(), layout).part(receipts, chunks, _ -> Set.of(dimension));
  }

  /// Adds to a part already read the chunk files of `chunks` that it lacks, against the manifest
  /// that the part accepted, so that a caller reads the manifest and each chunk file once.
  public static Reading<IndexView> extend(
      Path site, List<StoredReceipt> receipts, IndexView read, Collection<Chunk> chunks)
      throws EngineIoException {
    return new IndexReader(site, null).extend(receipts, read, chunks);
  }

  /// Extends an accepted world view using its exact owner table.
  public static Reading<IndexView> extend(
      WorldView layout, List<StoredReceipt> receipts, IndexView read, Collection<Chunk> chunks)
      throws EngineIoException {
    return new IndexReader(layout.root(), layout).extend(receipts, read, chunks);
  }

  /// Read only the chunks the caller has yet to inspect.
  private Reading<IndexView> extend(
      List<StoredReceipt> receipts, IndexView read, Collection<Chunk> chunks)
      throws EngineIoException {
    try {
      pending();
      List<Chunk> lacking =
          asked(read.manifest(), chunks, Set.of()).stream()
              .filter(chunk -> !read.chunks().containsKey(chunk.path()))
              .toList();
      var all = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
      all.putAll(read.chunks());
      all.putAll(chunksAsked(read.manifest(), Known.of(read.manifest(), receipts), lacking));

      return new Reading.Accepted<>(
          new IndexView(read.exists(), read.manifest(), all, read.acceptances()));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// The planned chunks and the site's dimension and element names, used to find absent names
  /// without taking a second snapshot of the manifest.
  public record PlanScope(Collection<Chunk> chunks, String dimension, Set<String> elements) {
    /// The dimension needs a full read only when an indexed name is absent from the site.
    private Set<String> wholeDimensions(IndexManifest manifest) {
      if (Chunk.directories(dimension)) {
        for (String name : manifest.elements().keySet()) {
          if (!elements.contains(name)) {
            return Set.of(dimension);
          }
        }
      }
      return Set.of();
    }
  }

  /// Reads the planned chunks and, when an indexed element is absent from the site, every
  /// manifest-listed chunk of the plan's dimension, all against the same accepted manifest.
  public static Reading<IndexView> forPlan(Path site, List<StoredReceipt> receipts, PlanScope scope)
      throws EngineIoException {
    return new IndexReader(site, null).part(receipts, scope.chunks(), scope::wholeDimensions);
  }

  /// The plan's supplied names and the owner table both use full element identities.
  public static Reading<IndexView> forPlan(
      WorldView layout, List<StoredReceipt> receipts, PlanScope scope) throws EngineIoException {
    return new IndexReader(layout.root(), layout)
        .part(receipts, scope.chunks(), scope::wholeDimensions);
  }

  /// Reads the manifest once, then selects the dimension-wide coverage from that same manifest.
  private Reading<IndexView> part(
      List<StoredReceipt> receipts,
      Collection<Chunk> chunks,
      Function<IndexManifest, Set<String>> wholeDimensions)
      throws EngineIoException {
    try {
      pending();

      List<IndexAcceptance> acceptances = acceptances(receipts, partAcceptancePaths());
      boolean exists = Files.isRegularFile(site.resolve(manifestPath), LinkOption.NOFOLLOW_LINKS);
      IndexManifest manifest = exists ? manifest(receipts, acceptances) : emptyManifest(receipts);

      List<Chunk> asked = asked(manifest, chunks, wholeDimensions.apply(manifest));
      Known known = Known.of(manifest, receipts);
      SortedMap<String, List<IndexRecord>> read = chunksAsked(manifest, known, asked);

      return new Reading.Accepted<>(
          new IndexView(exists, manifest, new TreeMap<>(read), acceptances));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Refuses an index with a change half made, whose commit point is still there.
  private void pending() {
    if (Files.isSymbolicLink(site.resolve(indexPath))) {
      throw breaks(Cause.WRONG_FILES, indexPath, "linked index directory");
    }
    if (!Files.notExists(site.resolve(pendingPath), LinkOption.NOFOLLOW_LINKS)) {
      throw breaks(Cause.PENDING, pendingPath, "a change to the index is pending");
    }
  }

  /// The paths of every file under `index/` that is not a directory, relative to it, in code point
  /// order.
  private List<String> walk(Path index) throws EngineIoException {
    try {
      return DirectoryTree.paths(index).stream()
          .filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
          .map(path -> SiteDirectory.relative(index, path))
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(indexPath, "listing the index", e);
    }
  }

  /// Sorts every file under `index/` by what it is, refusing the first whose path is none of the
  /// index's files.
  private Listing listing(@Nullable Proposed proposed) throws EngineIoException {
    return listing(proposed, Set.of());
  }

  /// An activation prefix can include companions and heads absent from the earlier index.
  private Listing listing(@Nullable Proposed proposed, Set<String> installed)
      throws EngineIoException {
    Path index = site.resolve(indexPath);
    List<String> files =
        Files.isDirectory(index)
            ? walk(index).stream().filter(path -> !installed.contains(path)).toList()
            : List.of();
    boolean hasManifest = false;
    var acceptancePaths = new ArrayList<String>();
    var chunks = new ArrayList<Chunk>();
    var claims = new ArrayList<String>();
    var heads = new ArrayList<String>();

    for (String file : files) {
      if (proposed != null && file.equals("pending.json")) continue;
      if (headsMode != Heads.ABSENT && isHead(file)) {
        heads.add(file);
        continue;
      }
      if (layout != null
          && (file.equals("lock")
              || file.equals("scope.json")
              || file.matches("staged/[0-9a-f]{64}"))) continue;
      if (layout != null
          && layout.features().contains(WorldFormat.SHARED_CLAIMS)
          && Chunk.parseClaims(file).isPresent()) {
        claims.add(file);
        continue;
      }
      switch (member(file)) {
        case Member.Manifest _ -> hasManifest = true;
        case Member.Acceptance(String path) -> acceptancePaths.add(path);
        case Member.Chunked(Chunk chunk) -> chunks.add(chunk);
      }
    }
    return new Listing(hasManifest, acceptancePaths, chunks, claims, heads);
  }

  /// Both file kinds use the same numerical chunk coordinates.
  private static boolean isChunk(String path) {
    return Chunk.parse(path).isPresent() || Chunk.parseClaims(path).isPresent();
  }

  /// A head must name a receipt or acceptance in the dedicated directory.
  static boolean isHead(String path) {
    return path.matches("heads/[ra]-[0-9]{12}\\.json");
  }

  /// Head paths share a namespace with dimension directories. Only exact head filenames can satisfy
  /// the inventory.
  private void checkHeads(IndexManifest manifest, List<String> files, @Nullable Proposed proposed) {
    var remaining = new TreeSet<>(files);
    if (proposed != null) proposed.head().ifPresent(remaining::add);
    for (var head : manifest.heads().orElseGet(List::of)) {
      String path = "heads/" + head.id() + ".json";
      String shown = indexPath + "/" + path;
      if (!remaining.remove(path)) throw breaks(Cause.WRONG_FILES, shown, "missing history head");
    }
    if (!remaining.isEmpty())
      throw breaks(Cause.WRONG_FILES, indexPath + "/" + remaining.first(), "unlisted history head");
  }

  /// A missing or extra companion changes what the reader could infer about hidden owners.
  private void checkCompanions(IndexManifest manifest, Set<String> files) {
    var listed = manifest.claims().map(Map::keySet).orElseGet(Set::of);
    for (String file : files) {
      if (!listed.contains(file))
        throw breaks(Cause.WRONG_FILES, indexPath + "/" + file, "unlisted claim companion");
    }
    for (String file : listed) {
      if (!files.contains(file))
        throw breaks(Cause.WRONG_FILES, indexPath + "/" + file, "missing claim companion");
    }
  }

  /// What the file at a path under `index/` is.
  private Member member(String file) {
    if (file.equals(IndexManifest.NAME)) {
      return new Member.Manifest();
    }

    if (IndexAcceptance.number(file).isPresent()) {
      return new Member.Acceptance(file);
    }

    if (!file.endsWith(Chunk.ENDING)) {
      throw breaks(
          Cause.WRONG_FILES, indexPath, indexPath + "/" + file + " is not a file of the index");
    }

    Chunk chunk =
        Chunk.parse(file)
            .orElseThrow(() ->
                breaks(
                    Cause.WRONG_FILES,
                    indexPath + "/" + file,
                    "the path is not a chunk file's path"));
    return new Member.Chunked(chunk);
  }

  /// The paths of the acceptance files under `index/accepted/`, relative to `index/`, in code point
  /// order. Nothing else may be there.
  private List<String> partAcceptancePaths() throws EngineIoException {
    Path accepted = site.resolve(indexPath).resolve(IndexAcceptance.DIRECTORY);
    if (!Files.isDirectory(accepted, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }

    var paths = new ArrayList<String>();
    for (String file : walk(accepted)) {
      String path = IndexAcceptance.DIRECTORY + "/" + file;
      if (IndexAcceptance.number(path).isEmpty()) {
        throw breaks(
            Cause.WRONG_FILES, indexPath, indexPath + "/" + path + " is not a file of the index");
      }
      paths.add(path);
    }
    return paths;
  }

  /// The acceptance files at the paths, in code point order, which is the order of their numbers.
  /// They are numbered 1 to their count with no gap, and each is canonical JSON that keeps its
  /// schema and names a receipt that has an index.
  private List<IndexAcceptance> acceptances(
      List<? extends ReceiptIdentity> receipts, List<String> paths) throws EngineIoException {
    long imported =
        layout == null
            ? 0
            : layout.historyPrefix().map(WorldView.LegacyHistory::acceptances).orElse(0L);
    if (paths.size() < imported) {
      throw breaks(Cause.WRONG_FILES, indexPath, "missing imported acceptance");
    }
    for (int i = 0; i < paths.size(); i++) {
      if (IndexAcceptance.number(paths.get(i)).orElseThrow() != i + 1) {
        throw breaks(
            Cause.WRONG_FILES,
            indexPath,
            "the acceptance files are not numbered from 1 with no gap");
      }
    }

    var acceptances = new ArrayList<IndexAcceptance>(paths.size());
    var inventory =
        imported == 0 || layout == null
            ? Optional.<ConversionInventory>empty()
            : ConversionInventory.read(layout);
    if (imported > 0 && inventory.isEmpty()) {
      throw breaks(Cause.INCONSISTENT, indexPath, "missing checked conversion inventory");
    }
    for (String path : paths) {
      acceptances.add(
          acceptance(
              receipts,
              path,
              new IndexScope(layout, IndexAcceptance.number(path).orElseThrow() <= imported),
              inventory.map(ConversionInventory::files).orElseGet(Map::of)));
    }
    return List.copyOf(acceptances);
  }

  /// The acceptance file at the path, whose `receipt` names a receipt that has an index.
  private IndexAcceptance acceptance(
      List<? extends ReceiptIdentity> receipts,
      String path,
      IndexScope scope,
      Map<String, String> inventory)
      throws EngineIoException {
    String shown = indexPath + "/" + path;
    byte[] bytes = read(site.resolve(shown), shown);
    if (scope.imported() && !Fingerprint.of(bytes).text().equals(inventory.get(shown))) {
      throw breaks(
          Cause.INCONSISTENT, shown, "the acceptance differs from the conversion inventory");
    }
    JsonValue value = canonical(bytes, shown, "the acceptance file is not canonical JSON");
    IndexAcceptance acceptance =
        IndexAcceptance.parse(Tree.of(value, Cause.INVALID_MEMBERS, shown, shown), scope);

    boolean indexed =
        receipts.stream()
            .anyMatch(receipt ->
                receipt.id().equals(acceptance.receipt()) && receipt.indexAfter().isPresent());
    if (!indexed) {
      throw breaks(Cause.INCONSISTENT, shown, "the receipt the acceptance file names has no index");
    }
    return acceptance;
  }

  /// The manifest, checked to be canonical JSON that keeps its schema, whose tables give no two
  /// members one id and whose ids are all below their counters, and whose `receipt` names a receipt
  /// whose index fingerprint is this manifest's, or whose last acceptance file wrote this manifest.
  /// An index with no manifest is the empty one, whose `files` lists nothing, so a chunk file
  /// without a manifest is a chunk file `files` does not list; and a receipt that has an index with
  /// no manifest is refused.
  private IndexManifest manifest(
      List<? extends ReceiptIdentity> receipts, List<IndexAcceptance> acceptances)
      throws EngineIoException {
    return manifest(receipts, acceptances, read(site.resolve(manifestPath), manifestPath));
  }

  /// A proposed manifest must pass the same checks as an installed one.
  private IndexManifest manifest(
      List<? extends ReceiptIdentity> receipts, List<IndexAcceptance> acceptances, byte[] bytes)
      throws EngineIoException {
    return manifest(receipts, acceptances, bytes, null);
  }

  /// During activation the original scope may already have been removed.
  private IndexManifest manifest(
      List<? extends ReceiptIdentity> receipts,
      List<IndexAcceptance> acceptances,
      byte[] bytes,
      @Nullable Fingerprint removedScope)
      throws EngineIoException {
    JsonValue value = canonical(bytes, manifestPath, "the manifest is not canonical JSON");
    String print = Fingerprint.of(bytes).text();
    boolean imported =
        layout != null
            && layout
                .historyPrefix()
                .flatMap(WorldView.LegacyHistory::manifest)
                .equals(Optional.of(print));
    var tree = Tree.of(value, Cause.INVALID_MEMBERS, manifestPath, manifestPath);
    var scope = new IndexScope(layout, imported);
    IndexManifest manifest = IndexManifest.parse(tree, scope);
    if ((headsMode == Heads.REQUIRED) != manifest.heads().isPresent())
      throw breaks(
          Cause.INVALID_MEMBERS,
          manifestPath,
          headsMode == Heads.REQUIRED
              ? "missing history heads"
              : "history heads require full replay");
    if (layout != null) checkScope(manifest, scope, print, removedScope);

    tablesKeepTheirIds(manifest);

    vouchedFor(
        manifest,
        previousFingerprint(manifest, print, receipts, acceptances),
        receipts,
        acceptances);
    return manifest;
  }

  /// Activation adds the feature table and companions without rewriting the earlier receipt.
  /// Rebuild its exact manifest, including the original local names for a converted prefix.
  private String previousFingerprint(
      IndexManifest manifest,
      String print,
      List<? extends ReceiptIdentity> receipts,
      List<IndexAcceptance> acceptances) {
    var world = layout;
    if (world == null || manifest.claims().isEmpty()) return print;
    var latest = receipts.stream().filter(r -> r.id().equals(manifest.receipt())).findFirst();
    if (latest.isEmpty()
        || (!acceptances.isEmpty() && acceptances.getLast().claims().isPresent())
        || latest
            .orElseThrow()
            .claimEntry()
            .flatMap(StoredReceipt.ClaimEntry::fingerprint)
            .isPresent()) {
      return print;
    }
    long imported = world.historyPrefix().map(WorldView.LegacyHistory::receipts).orElse(0L);
    // An ordinary acceptance can replace the converted manifest while keeping its receipt pointer.
    long accepted = world.historyPrefix().map(WorldView.LegacyHistory::acceptances).orElse(0L);
    if (latest.orElseThrow().number() > imported || acceptances.size() > accepted)
      return Fingerprint.of(manifest.earlierBytes(world)).text();
    var scope = world.origin().orElseThrow().scope();
    var local = new TreeMap<String, Integer>();
    for (var entry : manifest.elements().entrySet()) {
      if (!entry.getKey().startsWith(scope.assembly() + ".")) {
        throw breaks(Cause.INCONSISTENT, manifestPath, "foreign name in converted ownership");
      }
      local.put(scope.local(entry.getKey()), entry.getValue());
    }
    var original =
        new IndexManifest(
            local,
            manifest.roles(),
            manifest.nextElement(),
            manifest.nextRole(),
            manifest.files(),
            manifest.receipt());
    String previous = Fingerprint.of(original.bytes()).text();
    if (!world.historyPrefix().orElseThrow().manifest().equals(Optional.of(previous))) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "seed differs from converted manifest");
    }
    return previous;
  }

  /// The manifest of an index that has none, which no receipt may have left an index at.
  private IndexManifest emptyManifest(List<? extends ReceiptIdentity> receipts) {
    if (layout != null
        && (layout.historyPrefix().flatMap(WorldView.LegacyHistory::manifest).isPresent()
            || !Files.notExists(
                site.resolve(indexPath + "/scope.json"), LinkOption.NOFOLLOW_LINKS))) {
      throw breaks(Cause.INCONSISTENT, indexPath, "a declared index manifest is missing");
    }
    boolean anyIndex = receipts.stream().anyMatch(receipt -> receipt.indexAfter().isPresent());
    if (anyIndex) {
      throw breaks(
          Cause.INCONSISTENT, indexPath, "a receipt has an index but there is no manifest");
    }
    return IndexManifest.empty();
  }

  /// The sidecar must be exactly the one-to-one projection of the old table, including removed
  /// owners.
  private void checkScope(
      IndexManifest manifest, IndexScope scope, String print, @Nullable Fingerprint removedScope)
      throws EngineIoException {
    String path = indexPath + "/scope.json";
    Path file = site.resolve(path);
    if (!scope.imported()) {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) {
        throw breaks(Cause.INCONSISTENT, path, "unexpected legacy scope");
      }
      return;
    }
    var elements = new TreeMap<String, JsonValue>(CodePointOrder.INSTANCE);
    manifest.elements().forEach((name, id) -> elements.put(name, new JsonInteger(id)));
    var expected =
        new JsonObject(
            Map.of("manifest", new JsonString(print), "elements", new JsonObject(elements)));
    if (removedScope != null) {
      if (!Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
          || !Fingerprint.of(expected).equals(removedScope))
        throw breaks(Cause.INCONSISTENT, path, "changed removed owner scope");
      return;
    }
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      throw breaks(Cause.WRONG_FILES, path, "missing imported owner scope");
    }
    if (!expected.equals(canonical(read(file, path), path, "scope is not canonical JSON"))) {
      throw breaks(Cause.INCONSISTENT, path, "scope differs from the imported owner table");
    }
  }

  /// No two members of a table have one id, and every id is below its counter.
  private void tablesKeepTheirIds(IndexManifest manifest) {
    Collection<Integer> elementIds = manifest.elements().values();
    List<Integer> roleIds = manifest.roles().values().stream().map(IndexManifest.Role::id).toList();
    if (new TreeSet<>(elementIds).size() != elementIds.size()
        || new TreeSet<>(roleIds).size() != roleIds.size()) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "two members of a table have one id");
    }

    if (elementIds.stream().anyMatch(id -> id >= manifest.nextElement())
        || roleIds.stream().anyMatch(id -> id >= manifest.nextRole())) {
      throw breaks(Cause.INCONSISTENT, manifestPath, "an id is not less than its counter");
    }
  }

  /// The manifest's `receipt` is vouched for by the last acceptance file of that receipt, which
  /// wrote a manifest with the fingerprint `print`, or else by a receipt whose index is that
  /// fingerprint.
  private void vouchedFor(
      IndexManifest manifest,
      String print,
      List<? extends ReceiptIdentity> receipts,
      List<IndexAcceptance> acceptances) {
    if (layout != null) {
      var latest =
          receipts.reversed().stream()
              .filter(receipt -> receipt.indexAfter().isPresent())
              .findFirst();
      if (latest.isEmpty() || !latest.orElseThrow().id().equals(manifest.receipt())) {
        throw breaks(
            Cause.INCONSISTENT,
            manifestPath,
            "the manifest does not name the latest indexed receipt");
      }
      String previous = "";
      for (var acceptance : acceptances) {
        if (CodePointOrder.INSTANCE.compare(acceptance.receipt(), previous) < 0) {
          throw breaks(
              Cause.INCONSISTENT,
              manifestPath,
              "acceptances go backwards through indexed receipts");
        }
        previous = acceptance.receipt();
      }
    }
    Optional<IndexAcceptance> last =
        acceptances.reversed().stream()
            .filter(acceptance -> acceptance.receipt().equals(manifest.receipt()))
            .findFirst();
    if (last.isPresent()) {
      if (!last.get().after().equals(print)) {
        throw breaks(
            Cause.INCONSISTENT,
            manifestPath,
            "the last acceptance file of the manifest's receipt wrote another manifest");
      }
      return;
    }

    boolean named =
        receipts.stream()
            .anyMatch(receipt ->
                receipt.id().equals(manifest.receipt())
                    && receipt.indexAfter().filter(print::equals).isPresent());
    if (!named) {
      throw breaks(
          Cause.INCONSISTENT,
          manifestPath,
          "the manifest's receipt does not have this manifest as its index.after");
    }
  }

  /// The chunks to read for a part of the index, in code point order of their paths: those asked
  /// for and every chunk file of the dimensions in `wholeDimensions` the manifest lists.
  private static List<Chunk> asked(
      IndexManifest manifest, Collection<Chunk> chunks, Set<String> wholeDimensions) {
    Stream<Chunk> ofDimension =
        wholeDimensions.stream()
            .flatMap(dimension ->
                manifest.files().keySet().stream()
                    .flatMap(path -> Chunk.parse(path).stream())
                    .filter(chunk -> chunk.dimension().equals(dimension)));
    SortedMap<String, Chunk> byPath =
        Stream.concat(chunks.stream(), ofDimension)
            .collect(
                Collectors.toMap(
                    Chunk::path,
                    Function.identity(),
                    (_, later) -> later,
                    () -> new TreeMap<>(CodePointOrder.INSTANCE)));
    return List.copyOf(byPath.values());
  }

  /// The records of the chunk files that exist, among the chunks asked for. A chunk with no file
  /// has no records, unless the manifest lists its file.
  private SortedMap<String, List<IndexRecord>> chunksAsked(
      IndexManifest manifest, Known known, List<Chunk> asked) throws EngineIoException {
    var read = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (Chunk chunk : asked) {
      Path file = site.resolve(indexPath).resolve(chunk.path());
      if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        read.put(chunk.path(), chunk(manifest, known, chunk));
      } else if (manifest.files().containsKey(chunk.path())) {
        throw breaks(
            Cause.FINGERPRINT_MISMATCH,
            manifestPath,
            "the manifest's files lists " + chunk.path() + ", which is absent");
      }
    }
    return read;
  }

  /// Every file the manifest lists has been read, so a listed file that is not there is refused.
  private void everyListedFileRead(
      IndexManifest manifest, SortedMap<String, List<IndexRecord>> read) {
    for (String listed : manifest.files().keySet()) {
      if (!read.containsKey(listed)) {
        throw breaks(
            Cause.FINGERPRINT_MISMATCH,
            manifestPath,
            "the manifest's files lists " + listed + ", which is absent");
      }
    }
  }

  /// The records of one chunk file: the manifest lists it, its bytes have the fingerprint the
  /// manifest gives and are the layout of a chunk file, and its records keep the invariants in the
  /// type comment.
  private List<IndexRecord> chunk(IndexManifest manifest, Known known, Chunk chunk)
      throws EngineIoException {
    return chunk(manifest, known, chunk, null);
  }

  /// Validate journal bytes by the same rules as bytes already installed.
  private List<IndexRecord> chunk(
      IndexManifest manifest, Known known, Chunk chunk, byte @Nullable [] staged)
      throws EngineIoException {
    String path = chunk.path();
    String shown = indexPath + "/" + path;
    String listed = manifest.files().get(path);
    if (listed == null) {
      throw breaks(
          Cause.FINGERPRINT_MISMATCH, shown, "the manifest's files does not list the chunk file");
    }

    byte[] bytes = staged == null ? read(site.resolve(shown), shown) : staged;

    var digest =
        staged == null
            ? HistoryReads.fingerprintAndRelease(site.resolve(shown), bytes)
            : Fingerprint.of(bytes);
    if (!digest.text().equals(listed)) {
      throw breaks(
          Cause.FINGERPRINT_MISMATCH,
          shown,
          "the manifest's files gives the chunk file another fingerprint");
    }

    List<IndexRecord> records =
        ChunkFile.read(bytes)
            .orElseThrow(() ->
                breaks(Cause.NOT_CANONICAL, shown, "the chunk file is not a list of records"));
    records(shown, chunk, known, records);
    return records;
  }

  /// The records against the invariants in the type comment, each check over every record before
  /// the next, so the first check that fails is the one reported.
  private static void records(String shown, Chunk chunk, Known known, List<IndexRecord> records) {
    if (records.isEmpty()) {
      throw recordBreaks(shown, "the chunk file holds no record");
    }

    inTheChunkInOrder(shown, chunk, records);
    namingKnownIds(shown, known, records);
    spansInOrderWithoutOverlap(shown, records);
    receiptsMerged(shown, known, records);
    atMostOneScopedClaim(shown, known, records);
  }

  /// Every cell is in the chunk, and the records ascend strictly.
  private static void inTheChunkInOrder(String shown, Chunk chunk, List<IndexRecord> records) {
    if (!records.stream().allMatch(r -> chunk.holds(r.position()))) {
      throw recordBreaks(shown, "a record's cell is not in the chunk");
    }

    for (int i = 1; i < records.size(); i++) {
      if (IndexRecord.ORDER.compare(records.get(i - 1), records.get(i)) >= 0) {
        throw recordBreaks(shown, "the records are not in strictly ascending order");
      }
    }
  }

  /// Every role and element the records name is in the manifest, and the co-owners ascend.
  private static void namingKnownIds(String shown, Known known, List<IndexRecord> records) {
    if (!records.stream().allMatch(r -> known.roles().contains(r.role()))) {
      throw recordBreaks(shown, "a record names a role the manifest does not give");
    }

    if (!records.stream()
        .allMatch(r ->
            known.elements().contains(r.element()) && known.elements().containsAll(r.coOwners()))) {
      throw recordBreaks(shown, "a record names an element the manifest does not give");
    }

    if (!records.stream().allMatch(IndexReader::coOwnersOrdered)) {
      throw recordBreaks(shown, "a record's co-owners are not ascending or include its element");
    }
  }

  /// Each span is in order, and the spans of one cell and role do not overlap.
  private static void spansInOrderWithoutOverlap(String shown, List<IndexRecord> records) {
    if (!records.stream().allMatch(IndexReader::spanValid)) {
      throw recordBreaks(shown, "a record's since and until are not receipt numbers in order");
    }

    for (int i = 1; i < records.size(); i++) {
      IndexRecord earlier = records.get(i - 1);
      IndexRecord later = records.get(i);
      boolean sameCell =
          earlier.position().equals(later.position()) && earlier.role() == later.role();
      if (sameCell && !(earlier.until() != 0 && earlier.until() <= later.since())) {
        throw recordBreaks(shown, "two records of one cell and role overlap");
      }
    }
  }

  /// Every receipt a record names is one that merged into the index.
  private static void receiptsMerged(String shown, Known known, List<IndexRecord> records) {
    if (!records.stream().allMatch(r -> known.merged().contains(r.since()))) {
      throw breaks(
          Cause.INCONSISTENT, shown, "a record's since is not an apply receipt with an index");
    }

    if (!records.stream().allMatch(r -> r.isLive() || known.merged().contains(r.until()))) {
      throw breaks(
          Cause.INCONSISTENT, shown, "a record's until is not an apply receipt with an index");
    }
  }

  /// A cell holds at most one live record of a scoped role, including records from confirmations.
  private static void atMostOneScopedClaim(String shown, Known known, List<IndexRecord> records) {
    var claimed = new LinkedHashSet<Position>();
    for (IndexRecord record : records) {
      boolean claims = record.isLive() && known.scopedRoles().contains(record.role());
      if (claims && !claimed.add(record.position())) {
        throw recordBreaks(shown, "a cell holds two live records of scoped roles");
      }
    }
  }

  /// The refusal of a chunk file whose records break a rule of records.
  private static Abort recordBreaks(String shown, String reason) {
    return breaks(Cause.INVALID_RECORDS, shown, reason);
  }

  /// Whether the co-owners are in strictly ascending order and none is the element.
  private static boolean coOwnersOrdered(IndexRecord record) {
    int previous = Integer.MIN_VALUE;
    boolean first = true;

    for (int coOwner : record.coOwners()) {
      if (coOwner == record.element() || (!first && coOwner <= previous)) {
        return false;
      }
      previous = coOwner;
      first = false;
    }
    return true;
  }

  /// Whether `since` and `until` are receipt numbers in order, or `until` is 0.
  private static boolean spanValid(IndexRecord record) {
    boolean since = record.since() >= 1 && record.since() <= LAST_RECEIPT;
    boolean until =
        record.until() == 0 || (record.until() > record.since() && record.until() <= LAST_RECEIPT);
    return since && until;
  }

  /// The value of the canonical JSON in the bytes, or a refusal with the reason when they are not
  /// canonical JSON.
  private static JsonValue canonical(byte[] bytes, String shown, String reason) {
    return switch (CanonicalJson.read(bytes)) {
      case ReadResult.Refused _ -> throw breaks(Cause.NOT_CANONICAL, shown, reason);
      case ReadResult.Accepted accepted -> accepted.value();
    };
  }

  /// The bytes of a file of the index, with its path in the site for a failure.
  private static byte[] read(Path file, String shown) throws EngineIoException {
    try {
      return HistoryReads.read(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the index", e);
    }
  }
}
