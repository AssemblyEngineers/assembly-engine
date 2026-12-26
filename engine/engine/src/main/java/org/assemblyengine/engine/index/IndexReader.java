package org.assemblyengine.engine.index;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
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
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.plan.directory.DirectoryTree;
import org.assemblyengine.engine.reader.Abort;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.reader.Refusal;
import org.assemblyengine.engine.receipt.StoredReceipt;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.sync.protocol.Position;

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

  private static final String MANIFEST = INDEX + "/" + IndexManifest.NAME;
  // The highest receipt number, of `r-999999999999`.
  private static final long LAST_RECEIPT = 999_999_999_999L;

  private IndexReader() {}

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
  private record Listing(boolean hasManifest, List<String> acceptancePaths, List<Chunk> chunks) {}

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
    static Known of(IndexManifest manifest, List<StoredReceipt> receipts) {
      Set<Integer> elements = new TreeSet<>(manifest.elements().values());
      Set<Integer> roles = ids(manifest.roles().values().stream());
      Set<Integer> scopedRoles =
          ids(manifest.roles().values().stream().filter(IndexManifest.Role::scoped));
      Set<Long> merged =
          receipts.stream()
              .filter(Known::mergedApply)
              .map(StoredReceipt::number)
              .collect(Collectors.toCollection(TreeSet::new));

      return new Known(elements, roles, scopedRoles, merged);
    }

    /// The ids of the roles, ascending.
    private static Set<Integer> ids(Stream<IndexManifest.Role> roles) {
      return roles.map(IndexManifest.Role::id).collect(Collectors.toCollection(TreeSet::new));
    }

    /// Whether a record may name the receipt: an apply that is `done` or `rolled_back`, with
    /// `index`.
    private static boolean mergedApply(StoredReceipt receipt) {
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
    try {
      pending(site);

      Listing listing = listing(site);
      List<IndexAcceptance> acceptances = acceptances(site, receipts, listing.acceptancePaths());
      IndexManifest manifest =
          listing.hasManifest() ? manifest(site, receipts, acceptances) : emptyManifest(receipts);

      Known known = Known.of(manifest, receipts);
      SortedMap<String, List<IndexRecord>> read = chunks(site, manifest, known, listing.chunks());
      everyListedFileRead(manifest, read);

      return new Reading.Accepted<>(
          new IndexView(listing.hasManifest(), manifest, new TreeMap<>(read), acceptances));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Reads the manifest, every acceptance file and the chunk files of the chunks given, with the
  /// receipts of the store that the receipt reader accepted.
  public static Reading<IndexView> part(
      Path site, List<StoredReceipt> receipts, Collection<Chunk> chunks) throws EngineIoException {
    return part(site, receipts, chunks, _ -> Set.of());
  }

  /// Reads the part of the index as [#part(Path, List, Collection)] does, with every chunk file of
  /// `dimension` that the manifest lists as well: the part of the index that the records of a
  /// release are found in.
  public static Reading<IndexView> partWithDimension(
      Path site, List<StoredReceipt> receipts, Collection<Chunk> chunks, String dimension)
      throws EngineIoException {
    return part(site, receipts, chunks, _ -> Set.of(dimension));
  }

  /// Adds to a part already read the chunk files of `chunks` that it lacks, against the manifest
  /// that the part accepted, so that a caller reads the manifest and each chunk file once.
  public static Reading<IndexView> extend(
      Path site, List<StoredReceipt> receipts, IndexView read, Collection<Chunk> chunks)
      throws EngineIoException {
    try {
      List<Chunk> lacking =
          asked(read.manifest(), chunks, Set.of()).stream()
              .filter(chunk -> !read.chunks().containsKey(chunk.path()))
              .toList();
      var all = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
      all.putAll(read.chunks());
      all.putAll(chunksAsked(site, read.manifest(), Known.of(read.manifest(), receipts), lacking));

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
    return part(site, receipts, scope.chunks(), scope::wholeDimensions);
  }

  /// Reads the manifest once, then selects the dimension-wide coverage from that same manifest.
  private static Reading<IndexView> part(
      Path site,
      List<StoredReceipt> receipts,
      Collection<Chunk> chunks,
      Function<IndexManifest, Set<String>> wholeDimensions)
      throws EngineIoException {
    try {
      pending(site);

      List<IndexAcceptance> acceptances = acceptances(site, receipts, partAcceptancePaths(site));
      boolean exists = Files.isRegularFile(site.resolve(MANIFEST), LinkOption.NOFOLLOW_LINKS);
      IndexManifest manifest =
          exists ? manifest(site, receipts, acceptances) : emptyManifest(receipts);

      List<Chunk> asked = asked(manifest, chunks, wholeDimensions.apply(manifest));
      Known known = Known.of(manifest, receipts);
      SortedMap<String, List<IndexRecord>> read = chunksAsked(site, manifest, known, asked);

      return new Reading.Accepted<>(
          new IndexView(exists, manifest, new TreeMap<>(read), acceptances));
    } catch (Abort abort) {
      return new Reading.Refused<>(abort.refusal());
    }
  }

  /// Refuses an index with a change half made, whose commit point is still there.
  private static void pending(Path site) {
    if (Files.exists(site.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) {
      throw breaks(Cause.PENDING, PENDING, "a change to the index is pending");
    }
  }

  /// The paths of every file under `index/` that is not a directory, relative to it, in code point
  /// order.
  private static List<String> walk(Path index) throws EngineIoException {
    try {
      return DirectoryTree.paths(index).stream()
          .filter(path -> !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
          .map(path -> SiteDirectory.relative(index, path))
          .sorted(CodePointOrder.INSTANCE)
          .toList();
    } catch (IOException e) {
      throw new EngineIoException(INDEX, "listing the index", e);
    }
  }

  /// Sorts every file under `index/` by what it is, refusing the first whose path is none of the
  /// index's files.
  private static Listing listing(Path site) throws EngineIoException {
    Path index = site.resolve(INDEX);
    List<String> files = Files.isDirectory(index) ? walk(index) : List.of();
    boolean hasManifest = false;
    var acceptancePaths = new ArrayList<String>();
    var chunks = new ArrayList<Chunk>();

    for (String file : files) {
      switch (member(file)) {
        case Member.Manifest _ -> hasManifest = true;
        case Member.Acceptance(String path) -> acceptancePaths.add(path);
        case Member.Chunked(Chunk chunk) -> chunks.add(chunk);
      }
    }
    return new Listing(hasManifest, acceptancePaths, chunks);
  }

  /// What the file at a path under `index/` is.
  private static Member member(String file) {
    if (file.equals(IndexManifest.NAME)) {
      return new Member.Manifest();
    }

    if (IndexAcceptance.number(file).isPresent()) {
      return new Member.Acceptance(file);
    }

    if (!file.endsWith(Chunk.ENDING)) {
      throw breaks(Cause.WRONG_FILES, INDEX, INDEX + "/" + file + " is not a file of the index");
    }

    Chunk chunk =
        Chunk.parse(file)
            .orElseThrow(() ->
                breaks(
                    Cause.WRONG_FILES, INDEX + "/" + file, "the path is not a chunk file's path"));
    return new Member.Chunked(chunk);
  }

  /// The paths of the acceptance files under `index/accepted/`, relative to `index/`, in code point
  /// order. Nothing else may be there.
  private static List<String> partAcceptancePaths(Path site) throws EngineIoException {
    Path accepted = site.resolve(INDEX).resolve(IndexAcceptance.DIRECTORY);
    if (!Files.isDirectory(accepted, LinkOption.NOFOLLOW_LINKS)) {
      return List.of();
    }

    var paths = new ArrayList<String>();
    for (String file : walk(accepted)) {
      String path = IndexAcceptance.DIRECTORY + "/" + file;
      if (IndexAcceptance.number(path).isEmpty()) {
        throw breaks(Cause.WRONG_FILES, INDEX, INDEX + "/" + path + " is not a file of the index");
      }
      paths.add(path);
    }
    return paths;
  }

  /// The acceptance files at the paths, in code point order, which is the order of their numbers.
  /// They are numbered 1 to their count with no gap, and each is canonical JSON that keeps its
  /// schema and names a receipt that has an index.
  private static List<IndexAcceptance> acceptances(
      Path site, List<StoredReceipt> receipts, List<String> paths) throws EngineIoException {
    for (int i = 0; i < paths.size(); i++) {
      if (IndexAcceptance.number(paths.get(i)).orElseThrow() != i + 1) {
        throw breaks(
            Cause.WRONG_FILES, INDEX, "the acceptance files are not numbered from 1 with no gap");
      }
    }

    var acceptances = new ArrayList<IndexAcceptance>(paths.size());
    for (String path : paths) {
      acceptances.add(acceptance(site, receipts, path));
    }
    return List.copyOf(acceptances);
  }

  /// The acceptance file at the path, whose `receipt` names a receipt that has an index.
  private static IndexAcceptance acceptance(Path site, List<StoredReceipt> receipts, String path)
      throws EngineIoException {
    String shown = INDEX + "/" + path;
    byte[] bytes = read(site.resolve(INDEX).resolve(path), shown);
    JsonValue value = canonical(bytes, shown, "the acceptance file is not canonical JSON");
    IndexAcceptance acceptance = parseAcceptance(value, shown);

    boolean indexed =
        receipts.stream()
            .anyMatch(receipt ->
                receipt.id().equals(acceptance.receipt()) && receipt.indexAfter().isPresent());
    if (!indexed) {
      throw breaks(Cause.INCONSISTENT, shown, "the receipt the acceptance file names has no index");
    }
    return acceptance;
  }

  /// The acceptance file a value holds, refused when it does not keep the file's schema.
  private static IndexAcceptance parseAcceptance(JsonValue value, String shown) {
    return IndexAcceptance.parse(Tree.of(value, Cause.INVALID_MEMBERS, shown, shown));
  }

  /// The manifest, checked to be canonical JSON that keeps its schema, whose tables give no two
  /// members one id and whose ids are all below their counters, and whose `receipt` names a receipt
  /// whose index fingerprint is this manifest's, or whose last acceptance file wrote this manifest.
  /// An index with no manifest is the empty one, whose `files` lists nothing, so a chunk file
  /// without a manifest is a chunk file `files` does not list; and a receipt that has an index with
  /// no manifest is refused.
  private static IndexManifest manifest(
      Path site, List<StoredReceipt> receipts, List<IndexAcceptance> acceptances)
      throws EngineIoException {
    byte[] bytes = read(site.resolve(MANIFEST), MANIFEST);
    JsonValue value = canonical(bytes, MANIFEST, "the manifest is not canonical JSON");
    IndexManifest manifest = parseManifest(value);

    tablesKeepTheirIds(manifest);

    vouchedFor(manifest, Fingerprint.of(bytes).text(), receipts, acceptances);
    return manifest;
  }

  /// The manifest of an index that has none, which no receipt may have left an index at.
  private static IndexManifest emptyManifest(List<StoredReceipt> receipts) {
    boolean anyIndex = receipts.stream().anyMatch(receipt -> receipt.indexAfter().isPresent());
    if (anyIndex) {
      throw breaks(Cause.INCONSISTENT, INDEX, "a receipt has an index but there is no manifest");
    }
    return IndexManifest.empty();
  }

  /// The manifest a value holds, refused when it does not keep the manifest's schema.
  private static IndexManifest parseManifest(JsonValue value) {
    return IndexManifest.parse(Tree.of(value, Cause.INVALID_MEMBERS, MANIFEST, MANIFEST));
  }

  /// No two members of a table have one id, and every id is below its counter.
  private static void tablesKeepTheirIds(IndexManifest manifest) {
    Collection<Integer> elementIds = manifest.elements().values();
    List<Integer> roleIds = manifest.roles().values().stream().map(IndexManifest.Role::id).toList();
    if (new TreeSet<>(elementIds).size() != elementIds.size()
        || new TreeSet<>(roleIds).size() != roleIds.size()) {
      throw breaks(Cause.INCONSISTENT, MANIFEST, "two members of a table have one id");
    }

    if (elementIds.stream().anyMatch(id -> id >= manifest.nextElement())
        || roleIds.stream().anyMatch(id -> id >= manifest.nextRole())) {
      throw breaks(Cause.INCONSISTENT, MANIFEST, "an id is not less than its counter");
    }
  }

  /// The manifest's `receipt` is vouched for by the last acceptance file of that receipt, which
  /// wrote a manifest with the fingerprint `print`, or else by a receipt whose index is that
  /// fingerprint.
  private static void vouchedFor(
      IndexManifest manifest,
      String print,
      List<StoredReceipt> receipts,
      List<IndexAcceptance> acceptances) {
    Optional<IndexAcceptance> last =
        acceptances.reversed().stream()
            .filter(acceptance -> acceptance.receipt().equals(manifest.receipt()))
            .findFirst();
    if (last.isPresent()) {
      if (!last.get().after().equals(print)) {
        throw breaks(
            Cause.INCONSISTENT,
            MANIFEST,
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
          MANIFEST,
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

  /// The records of every chunk file given, by the file's path.
  private static SortedMap<String, List<IndexRecord>> chunks(
      Path site, IndexManifest manifest, Known known, List<Chunk> chunks) throws EngineIoException {
    var read = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (Chunk chunk : chunks) {
      read.put(chunk.path(), chunk(site, manifest, known, chunk));
    }
    return read;
  }

  /// The records of the chunk files that exist, among the chunks asked for. A chunk with no file
  /// has no records, unless the manifest lists its file.
  private static SortedMap<String, List<IndexRecord>> chunksAsked(
      Path site, IndexManifest manifest, Known known, List<Chunk> asked) throws EngineIoException {
    var read = new TreeMap<String, List<IndexRecord>>(CodePointOrder.INSTANCE);
    for (Chunk chunk : asked) {
      Path file = site.resolve(INDEX).resolve(chunk.path());
      if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
        read.put(chunk.path(), chunk(site, manifest, known, chunk));
      } else if (manifest.files().containsKey(chunk.path())) {
        throw breaks(
            Cause.FINGERPRINT_MISMATCH,
            MANIFEST,
            "the manifest's files lists " + chunk.path() + ", which is absent");
      }
    }
    return read;
  }

  /// Every file the manifest lists has been read, so a listed file that is not there is refused.
  private static void everyListedFileRead(
      IndexManifest manifest, SortedMap<String, List<IndexRecord>> read) {
    for (String listed : manifest.files().keySet()) {
      if (!read.containsKey(listed)) {
        throw breaks(
            Cause.FINGERPRINT_MISMATCH,
            MANIFEST,
            "the manifest's files lists " + listed + ", which is absent");
      }
    }
  }

  /// The records of one chunk file: the manifest lists it, its bytes have the fingerprint the
  /// manifest gives and are the layout of a chunk file, and its records keep the invariants in the
  /// type comment.
  private static List<IndexRecord> chunk(
      Path site, IndexManifest manifest, Known known, Chunk chunk) throws EngineIoException {
    String path = chunk.path();
    String shown = INDEX + "/" + path;
    String listed = manifest.files().get(path);
    if (listed == null) {
      throw breaks(
          Cause.FINGERPRINT_MISMATCH, shown, "the manifest's files does not list the chunk file");
    }

    byte[] bytes = read(site.resolve(INDEX).resolve(path), shown);

    if (!Fingerprint.of(bytes).text().equals(listed)) {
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
      return Files.readAllBytes(file);
    } catch (IOException e) {
      throw new EngineIoException(shown, "reading the index", e);
    }
  }
}
