package org.assemblyengine.build.reference;

import com.networknt.schema.Schema;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/// Independent model of ownership index files. It reads index bytes against supplied receipt
/// records and computes the files a merge, unmerge or drift acceptance would leave.
public final class OwnershipIndex {
  /// The directory of the index in a site.
  public static final String DIRECTORY = "index";

  /// The manifest's path in the index.
  public static final String MANIFEST = "manifest.json";

  /// The commit point's path in the site.
  public static final String PENDING = ".ae/index/pending.json";

  /// The directory of the staged files in the site.
  public static final String STAGED = ".ae/index/staged";

  /// The index lock's path in the site.
  static final String LOCK = ".ae/index/lock";

  /// The finding code of a refused index.
  public static final String CODE = "AE5003";

  /// The directory of the acceptance files in the index.
  public static final String ACCEPTED = "accepted";

  private static final String ENDING = ".own";
  private static final Pattern ACCEPTANCE_PATH =
      Pattern.compile(ACCEPTED + "/a-([0-9]{12})\\.json");
  private static final String INTEGER = "(0|-?[1-9][0-9]*)";
  private static final Pattern CHUNK_PATH =
      Pattern.compile(
          "([a-z0-9_.-]+)/([a-z0-9_./-]+)/r\\."
              + INTEGER
              + "\\."
              + INTEGER
              + "/c\\."
              + INTEGER
              + "\\."
              + INTEGER
              + Pattern.quote(ENDING));
  private static final int MAGIC = 0x41454f31;
  private static final int HEADER = 8;
  private static final int RECORD = 8 + 8 + 8 + 4 + 4 + 8 + 8 + 4;
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Map<String, String> CAUSES = causes();

  private OwnershipIndex() {}

  private record Position(long x, long y, long z) {}

  /// A primary owner's share of a cell in one role. `since` names the apply receipt that opens the
  /// span. `until` names the apply receipt that closes it, or is zero for a live share.
  public record Record(
      long x,
      long y,
      long z,
      int role,
      int element,
      long since,
      long until,
      List<Integer> coOwners) {
    /// The order of a chunk file's records.
    static final Comparator<Record> ORDER =
        Comparator.comparingLong(Record::y)
            .thenComparingLong(Record::z)
            .thenComparingLong(Record::x)
            .thenComparingInt(Record::role)
            .thenComparingLong(Record::since);

    /// Copies the co-owners.
    public Record {
      coOwners = List.copyOf(coOwners);
    }

    private Position position() {
      return new Position(x, y, z);
    }

    private boolean at(Position cell) {
      return x == cell.x() && y == cell.y() && z == cell.z();
    }
  }

  /// A stable role id with its declared spatial class and flags.
  public record Role(String spatialClass, int id, boolean scoped, boolean runningWater) {
    /// A role with ordinary air.
    public Role(String spatialClass, int id, boolean scoped) {
      this(spatialClass, id, scoped, false);
    }
  }

  /// The manifest of the index.
  public record Manifest(
      SortedMap<String, Integer> elements,
      SortedMap<String, String> files,
      int nextElement,
      int nextRole,
      String receipt,
      SortedMap<String, Role> roles) {
    /// The tables and counters a site with no `manifest.json` has.
    public static Manifest empty() {
      return new Manifest(
          new TreeMap<>(ReferenceJson::compareCodePoints),
          new TreeMap<>(ReferenceJson::compareCodePoints),
          1,
          1,
          "",
          new TreeMap<>(ReferenceJson::compareCodePoints));
    }

    /// The canonical bytes of the manifest.
    public byte[] bytes() {
      ObjectNode root = JSON.createObjectNode();
      ObjectNode elementsNode = root.putObject("elements");
      elements.forEach(elementsNode::put);
      ObjectNode filesNode = root.putObject("files");
      files.forEach(filesNode::put);
      root.put("next_element", nextElement).put("next_role", nextRole).put("receipt", receipt);
      ObjectNode rolesNode = root.putObject("roles");
      roles.forEach((name, role) -> {
        var entry =
            rolesNode
                .putObject(name)
                .put("class", role.spatialClass())
                .put("id", role.id())
                .put("scoped", role.scoped());
        if (role.runningWater()) entry.put("running_water", true);
      });

      try {
        return ReferenceJson.write(ReferenceJson.parse(JSON.writeValueAsBytes(root)));
      } catch (ReferenceJson.Refused e) {
        throw new IllegalStateException("a manifest holds only values canonical JSON can write", e);
      }
    }
  }

  /// An index the reader accepted or a change computed: its manifest and the records of each chunk
  /// file, by the file's path relative to `index/`.
  public record Index(Manifest manifest, SortedMap<String, List<Record>> chunks) {
    /// The files of the index by path relative to `index/`, none for an index with no manifest.
    public SortedMap<String, byte[]> files(boolean present) {
      var files = new TreeMap<String, byte[]>(ReferenceJson::compareCodePoints);
      if (!present) {
        return files;
      }

      chunks.forEach((path, records) -> files.put(path, layout(records)));
      files.put(MANIFEST, manifest.bytes());
      return files;
    }

    /// The count of records of every chunk file.
    public long records() {
      return chunks.values().stream().mapToLong(List::size).sum();
    }
  }

  /// A violated index invariant and the path where the finding belongs.
  public record Break(String id, String path) implements Comparable<Break> {
    /// The cause of the `AE5003` finding for it.
    public String cause() {
      return CAUSES.get(id);
    }

    @Override
    public int compareTo(Break other) {
      return Comparator.comparing(Break::id).thenComparing(Break::path).compare(this, other);
    }
  }

  /// Index diagnostics and any decoded data. A readable manifest can yield an index alongside
  /// breaks, so callers must check the diagnostics before using the index as validated input.
  public record Reading(
      SortedSet<Break> breaks, Optional<Index> index, SortedMap<String, JsonNode> acceptances) {}

  private record AcceptanceReading(SortedMap<String, JsonNode> acceptances, Set<Break> breaks) {}

  private record ManifestReading(Optional<Manifest> manifest, Set<Break> breaks) {}

  private record RecordReading(Optional<List<Record>> records, Set<Break> breaks) {}

  /// The schemas a read validates against: the manifest's and the acceptance file's.
  public record Schemas(Schema manifest, Schema acceptance) {}

  /// The chunk a chunk file's path names.
  public record Chunk(String dimension, long cx, long cz) {
    /// The path of the chunk's file relative to `index/`.
    public String path() {
      int colon = dimension.indexOf(':');
      return dimension.substring(0, colon)
          + "/"
          + dimension.substring(colon + 1)
          + "/r."
          + Math.floorDiv(cx, 32)
          + "."
          + Math.floorDiv(cz, 32)
          + "/c."
          + cx
          + "."
          + cz
          + ENDING;
    }

    /// The chunk of a cell of a dimension.
    public static Chunk of(String dimension, long x, long z) {
      return new Chunk(dimension, Math.floorDiv(x, 16), Math.floorDiv(z, 16));
    }

    boolean holds(Record record) {
      return Math.floorDiv(record.x(), 16) == cx && Math.floorDiv(record.z(), 16) == cz;
    }
  }

  /// Ownership recorded for a written or confirmed cell.
  public sealed interface Claim permits Owned, Ownerless {}

  /// The paired element and role of an owned cell.
  public record Owned(String element, String role) implements Claim {
    public Owned {
      Objects.requireNonNull(element);
      Objects.requireNonNull(role);
    }
  }

  /// A cell no element owns.
  public record Ownerless() implements Claim {}

  /// The plan evidence that touches a cell.
  public enum CellKind {
    /// A plan write, including a clear.
    WRITE,
    /// Adoption in place, which replaces every live role even under a scoped owner.
    CONFIRM
  }

  /// One written or confirmed cell and its resulting ownership.
  public record Cell(long x, long y, long z, Claim claim, List<String> coOwners, CellKind kind) {
    /// Copies the co-owners. A confirmation adopts the cell for one owner.
    public Cell {
      Objects.requireNonNull(claim);
      Objects.requireNonNull(kind);
      coOwners = List.copyOf(coOwners);
      if (kind == CellKind.CONFIRM && (!(claim instanceof Owned) || !coOwners.isEmpty())) {
        throw new IllegalArgumentException("a confirmation has one owner and no co-owners");
      }
    }

    /// A written cell, including a clear.
    public Cell(long x, long y, long z, Claim claim, List<String> coOwners) {
      this(x, y, z, claim, coOwners, CellKind.WRITE);
    }

    private Position position() {
      return new Position(x, y, z);
    }
  }

  /// Chunk selection for an index read.
  public sealed interface Selection permits Whole, Partial {}

  /// Read every chunk.
  public record Whole() implements Selection {}

  /// Read the named chunk paths.
  public record Partial(Set<String> paths) implements Selection {
    public Partial {
      paths = Set.copyOf(paths);
    }
  }

  /// The chunk a path is the file of, when it is exactly that chunk's path: the integers in
  /// shortest form, the region the chunk's, and no segment empty, `.` or `..`.
  public static Optional<Chunk> chunk(String path) {
    Matcher matcher = CHUNK_PATH.matcher(path);
    if (!matcher.matches()) {
      return Optional.empty();
    }

    for (String segment : path.split("/", -1)) {
      if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
        return Optional.empty();
      }
    }

    try {
      var chunk =
          new Chunk(
              matcher.group(1) + ":" + matcher.group(2),
              Long.parseLong(matcher.group(5)),
              Long.parseLong(matcher.group(6)));
      return chunk.path().equals(path) ? Optional.of(chunk) : Optional.empty();
    } catch (NumberFormatException _) {
      return Optional.empty();
    }
  }

  /// Checks the manifest and acceptances even for a partial read. A partial read verifies only the
  /// selected chunk files against the manifest.
  ///
  /// @param files the files of `index/` by path relative to it
  /// @param pending whether `.ae/index/pending.json` exists
  /// @param receipts each `receipt.json` of the store by receipt id
  /// @param selection the chunks to read
  /// @param schemas the manifest schema and the acceptance schema
  public static Reading read(
      SortedMap<String, byte[]> files,
      boolean pending,
      SortedMap<String, JsonNode> receipts,
      Selection selection,
      Schemas schemas) {
    Objects.requireNonNull(selection);
    var breaks = new TreeSet<Break>();
    if (pending) {
      breaks.add(new Break("R-INDEX-62", PENDING));
    }

    var chunkFiles = new TreeMap<String, Chunk>(ReferenceJson::compareCodePoints);
    var acceptanceFiles = new TreeMap<String, byte[]>(ReferenceJson::compareCodePoints);
    for (String path : files.keySet()) {
      if (path.equals(MANIFEST)) {
        continue;
      }

      if (ACCEPTANCE_PATH.matcher(path).matches()) {
        acceptanceFiles.put(path, files.get(path));
        continue;
      }

      Optional<Chunk> chunk = chunk(path);

      if (selection instanceof Partial part) {
        if (path.startsWith(ACCEPTED + "/")) {
          breaks.add(new Break("R-INDEX-82", DIRECTORY));
        }

        chunk.filter(c -> part.paths().contains(path)).ifPresent(c -> chunkFiles.put(path, c));
      } else if (!path.endsWith(ENDING)) {
        breaks.add(new Break("R-INDEX-82", DIRECTORY));
      } else if (chunk.isEmpty()) {
        breaks.add(new Break("R-INDEX-3", DIRECTORY + "/" + path));
      } else {
        chunkFiles.put(path, chunk.get());
      }
    }

    AcceptanceReading acceptanceReading =
        acceptances(acceptanceFiles, receipts, schemas.acceptance());
    breaks.addAll(acceptanceReading.breaks());
    SortedMap<String, JsonNode> acceptances = acceptanceReading.acceptances();

    ManifestReading manifestReading =
        manifest(files.get(MANIFEST), receipts, acceptances, schemas.manifest());
    breaks.addAll(manifestReading.breaks());
    Optional<Manifest> manifest = manifestReading.manifest();
    if (manifest.isEmpty()) {
      return new Reading(breaks, Optional.empty(), acceptances);
    }

    var recordRules = new ChunkRecordRules(manifest.get(), merged(receipts));
    var chunks = new TreeMap<String, List<Record>>(ReferenceJson::compareCodePoints);
    for (Map.Entry<String, Chunk> file : chunkFiles.entrySet()) {
      RecordReading reading =
          records(
              file.getKey(),
              file.getValue(),
              files.get(file.getKey()),
              manifest.get(),
              recordRules);
      breaks.addAll(reading.breaks());
      reading.records().ifPresent(r -> chunks.put(file.getKey(), r));
    }

    for (String listed : manifest.get().files().keySet()) {
      if (!files.containsKey(listed)
          && (!(selection instanceof Partial part) || part.paths().contains(listed))) {
        breaks.add(new Break("R-INDEX-7", DIRECTORY + "/" + MANIFEST));
      }
    }
    return new Reading(breaks, Optional.of(new Index(manifest.get(), chunks)), acceptances);
  }

  /// The acceptance files checked against the contract's acceptance rules, each that could be read
  /// by its path relative to `index/`.
  private static AcceptanceReading acceptances(
      SortedMap<String, byte[]> files, SortedMap<String, JsonNode> receipts, Schema schema) {
    var read = new TreeMap<String, JsonNode>(ReferenceJson::compareCodePoints);
    var breaks = new TreeSet<Break>();
    long expected = 1;
    for (String path : files.keySet()) {
      if (acceptanceNumber(path) != expected++) {
        breaks.add(new Break("R-INDEX-83", DIRECTORY));
      }
    }

    for (Map.Entry<String, byte[]> file : files.entrySet()) {
      String at = DIRECTORY + "/" + file.getKey();
      try {
        ReferenceJson.read(file.getValue());
      } catch (ReferenceJson.Refused _) {
        breaks.add(new Break("R-INDEX-84", at));
        continue;
      }

      JsonNode root = JSON.readTree(file.getValue());
      if (!schema.validate(root).isEmpty()) {
        breaks.add(new Break("R-INDEX-85", at));
        continue;
      }

      if (!receipts
          .getOrDefault(root.path("receipt").asString(), JSON.createObjectNode())
          .has("index")) {
        breaks.add(new Break("R-INDEX-86", at));
      }
      read.put(file.getKey(), root);
    }
    return new AcceptanceReading(read, breaks);
  }

  /// The number of an acceptance file's path, its 12 digits as an integer.
  static long acceptanceNumber(String path) {
    Matcher matcher = ACCEPTANCE_PATH.matcher(path);
    if (!matcher.matches()) {
      throw new IllegalArgumentException(path + " is no acceptance file's path");
    }

    return Long.parseLong(matcher.group(1));
  }

  /// The path relative to `index/` of the acceptance file with a number.
  public static String acceptancePath(long number) {
    return ACCEPTED + "/" + acceptanceId(number) + ".json";
  }

  /// The id of the acceptance file with a number, `a-` and its 12 digits.
  public static String acceptanceId(long number) {
    return "a-" + String.format(Locale.ROOT, "%012d", number);
  }

  /// The numbers of the apply receipts a record may name.
  static Set<Long> merged(SortedMap<String, JsonNode> receipts) {
    var numbers = new TreeSet<Long>();
    for (Map.Entry<String, JsonNode> receipt : receipts.entrySet()) {
      String state = receipt.getValue().path("state").asString();
      if (receipt.getValue().path("kind").asString().equals("apply")
          && (state.equals("done") || state.equals("rolled_back"))
          && receipt.getValue().has("index")) {
        numbers.add(number(receipt.getKey()));
      }
    }
    return numbers;
  }

  /// The number of a receipt id, its 12 digits as an integer.
  public static long number(String id) {
    return Long.parseLong(id.substring(2));
  }

  /// Checks table ids, counters and the manifest's fingerprint. The latest acceptance for the named
  /// receipt supplies the fingerprint when present. Otherwise the receipt supplies it.
  private static ManifestReading manifest(
      byte[] bytes,
      SortedMap<String, JsonNode> receipts,
      SortedMap<String, JsonNode> acceptances,
      Schema schema) {
    var breaks = new TreeSet<Break>();
    String at = DIRECTORY + "/" + MANIFEST;
    if (bytes == null) {
      if (receipts.values().stream().anyMatch(r -> r.has("index"))) {
        breaks.add(new Break("R-INDEX-25", DIRECTORY));
      }
      return new ManifestReading(Optional.of(Manifest.empty()), breaks);
    }

    try {
      ReferenceJson.read(bytes);
    } catch (ReferenceJson.Refused _) {
      breaks.add(new Break("R-INDEX-5", at));
      return new ManifestReading(Optional.empty(), breaks);
    }

    JsonNode root = JSON.readTree(bytes);
    if (!schema.validate(root).isEmpty()) {
      breaks.add(new Break("R-INDEX-6", at));
      return new ManifestReading(Optional.empty(), breaks);
    }

    var elements = new TreeMap<String, Integer>(ReferenceJson::compareCodePoints);
    root.path("elements").properties().forEach(e -> elements.put(e.getKey(), e.getValue().asInt()));
    var roles = new TreeMap<String, Role>(ReferenceJson::compareCodePoints);
    root.path("roles")
        .properties()
        .forEach(e ->
            roles.put(
                e.getKey(),
                new Role(
                    e.getValue().path("class").asString(),
                    e.getValue().path("id").asInt(),
                    e.getValue().path("scoped").asBoolean(),
                    e.getValue().path("running_water").asBoolean())));
    var listed = new TreeMap<String, String>(ReferenceJson::compareCodePoints);
    root.path("files").properties().forEach(e -> listed.put(e.getKey(), e.getValue().asString()));
    var manifest =
        new Manifest(
            elements,
            listed,
            root.path("next_element").asInt(),
            root.path("next_role").asInt(),
            root.path("receipt").asString(),
            roles);

    List<Integer> roleIds = roles.values().stream().map(Role::id).toList();
    if (new TreeSet<>(elements.values()).size() != elements.size()
        || new TreeSet<>(roleIds).size() != roleIds.size()) {
      breaks.add(new Break("R-INDEX-9", at));
    }
    if (elements.values().stream().anyMatch(id -> id >= manifest.nextElement())
        || roleIds.stream().anyMatch(id -> id >= manifest.nextRole())) {
      breaks.add(new Break("R-INDEX-10", at));
    }

    String print = ReferenceJson.fingerprint(bytes);
    // The highest-numbered acceptance of the manifest's receipt, if any, wrote the manifest.
    Optional<JsonNode> last =
        acceptances.values().stream()
            .filter(a -> a.path("receipt").asString().equals(manifest.receipt()))
            .reduce((first, second) -> second);
    if (last.isPresent()) {
      if (!last.get().path("after").asString().equals(print)) {
        breaks.add(new Break("R-INDEX-88", at));
      }
      return new ManifestReading(Optional.of(manifest), breaks);
    }

    JsonNode named = receipts.get(manifest.receipt());
    if (named == null || !named.path("index").path("after").asString().equals(print)) {
      breaks.add(new Break("R-INDEX-87", at));
    }
    return new ManifestReading(Optional.of(manifest), breaks);
  }

  /// Checks the chunk fingerprint and validates the decoded ownership spans against the manifest
  /// tables and merged receipts.
  private static RecordReading records(
      String path, Chunk chunk, byte[] bytes, Manifest manifest, ChunkRecordRules rules) {
    var breaks = new TreeSet<Break>();
    String at = DIRECTORY + "/" + path;
    String listed = manifest.files().get(path);
    if (listed == null) {
      breaks.add(new Break("R-INDEX-7", at));
    } else if (!listed.equals(ReferenceJson.fingerprint(bytes))) {
      breaks.add(new Break("R-INDEX-8", at));
    }
    Optional<List<Record>> parsed = parse(bytes);
    if (parsed.isEmpty()) {
      breaks.add(new Break("R-INDEX-13", at));
      return new RecordReading(Optional.empty(), breaks);
    }

    rules.violations(chunk, parsed.get()).forEach(id -> breaks.add(new Break(id, at)));
    return new RecordReading(parsed, breaks);
  }

  /// Decodes a complete chunk file. Truncated records or trailing bytes invalidate the layout.
  static Optional<List<Record>> parse(byte[] bytes) {
    ByteBuffer in = ByteBuffer.wrap(bytes);
    if (in.remaining() < HEADER || in.getInt() != MAGIC) {
      return Optional.empty();
    }

    int count = in.getInt();
    if (count < 0) {
      return Optional.empty();
    }

    var records = new ArrayList<Record>();
    for (int i = 0; i < count; i++) {
      if (in.remaining() < RECORD) {
        return Optional.empty();
      }

      long x = in.getLong();
      long y = in.getLong();
      long z = in.getLong();
      int role = in.getInt();
      int element = in.getInt();
      long since = in.getLong();
      long until = in.getLong();
      int coOwners = in.getInt();

      if (coOwners < 0 || in.remaining() / 4 < coOwners) {
        return Optional.empty();
      }

      var ids = new ArrayList<Integer>();
      for (int j = 0; j < coOwners; j++) {
        ids.add(in.getInt());
      }
      records.add(new Record(x, y, z, role, element, since, until, ids));
    }
    return in.hasRemaining() ? Optional.empty() : Optional.of(records);
  }

  /// The bytes of a chunk file of the records, in the order given.
  static byte[] layout(List<Record> records) {
    int size = HEADER;
    for (Record record : records) {
      size += RECORD + 4 * record.coOwners().size();
    }

    ByteBuffer out = ByteBuffer.allocate(size);
    out.putInt(MAGIC).putInt(records.size());
    for (Record record : records) {
      out.putLong(record.x())
          .putLong(record.y())
          .putLong(record.z())
          .putInt(record.role())
          .putInt(record.element())
          .putLong(record.since())
          .putLong(record.until());
      out.putInt(record.coOwners().size());
      record.coOwners().forEach(out::putInt);
    }
    return out.array();
  }

  /// Computes a merge with a single receipt boundary for new and retired shares. Names receive ids
  /// in code point order so that write order has no effect on id allocation.
  ///
  /// @param before the index before the merge
  /// @param dimension the plan's dimension
  /// @param declared each role the plan's manifest declares, with its class and scoped flag
  /// @param cells the selected request's writes, clears and confirmations, each position once
  /// @param receipt the apply receipt's id
  /// @param releases the names of the elements the plan releases
  /// @param releaseChunks the paths of the chunk files the receipt's `release_chunks` names
  public static Index merge(
      Index before,
      String dimension,
      SortedMap<String, Role> declared,
      List<Cell> cells,
      String receipt,
      List<String> releases,
      Set<String> releaseChunks) {
    long number = number(receipt);
    var elements = new TreeMap<>(before.manifest().elements());
    var roles = new TreeMap<>(before.manifest().roles());
    var newElements = new TreeSet<String>(ReferenceJson::compareCodePoints);
    var newRoles = new TreeSet<String>(ReferenceJson::compareCodePoints);

    for (Cell cell : cells) {
      if (cell.claim() instanceof Owned claim) {
        if (!elements.containsKey(claim.element())) {
          newElements.add(claim.element());
        }

        for (String coOwner : cell.coOwners()) {
          if (!elements.containsKey(coOwner)) {
            newElements.add(coOwner);
          }
        }

        if (!roles.containsKey(claim.role())) {
          newRoles.add(claim.role());
        }
      }
    }

    int nextElement = before.manifest().nextElement();
    for (String name : newElements) {
      elements.put(name, nextElement++);
    }

    int nextRole = before.manifest().nextRole();
    declared.forEach((name, role) ->
        roles.computeIfPresent(
            name,
            (_, held) ->
                new Role(held.spatialClass(), held.id(), held.scoped(), role.runningWater())));
    for (String name : newRoles) {
      Role role = declared.get(name);
      roles.put(
          name, new Role(role.spatialClass(), nextRole++, role.scoped(), role.runningWater()));
    }

    var chunks = new TreeMap<String, List<Record>>(ReferenceJson::compareCodePoints);
    before.chunks().forEach((path, records) -> chunks.put(path, new ArrayList<>(records)));

    release(chunks, before.manifest().elements(), cells, roles, releases, releaseChunks, number);

    for (Cell cell : cells) {
      Position at = cell.position();
      List<Record> records =
          chunks.computeIfAbsent(
              Chunk.of(dimension, cell.x(), cell.z()).path(), p -> new ArrayList<>());
      records.replaceAll(r ->
          r.at(at) && r.until() == 0 && replaces(cell, r.role(), roles)
              ? new Record(
                  r.x(), r.y(), r.z(), r.role(), r.element(), r.since(), number, r.coOwners())
              : r);
      if (cell.claim() instanceof Owned claim) {
        List<Integer> coOwners = cell.coOwners().stream().map(elements::get).sorted().toList();
        records.add(
            new Record(
                cell.x(),
                cell.y(),
                cell.z(),
                roles.get(claim.role()).id(),
                elements.get(claim.element()),
                number,
                0,
                coOwners));
      }
    }

    return changed(chunks, elements, nextElement, nextRole, roles, receipt);
  }

  /// Only a scoped write retains other live roles. A confirmation adopts the whole cell.
  private static boolean replaces(Cell cell, int heldRole, SortedMap<String, Role> roles) {
    if (cell.kind() == CellKind.CONFIRM || !(cell.claim() instanceof Owned owner)) {
      return true;
    }
    Role role = roles.get(owner.role());
    return !role.scoped() || role.id() == heldRole;
  }

  /// Retires released shares in the receipt's release chunks. When the primary owner stays, carry
  /// its share forward only if the same merge will leave that role in place.
  private static void release(
      SortedMap<String, List<Record>> chunks,
      SortedMap<String, Integer> elements,
      List<Cell> cells,
      SortedMap<String, Role> roles,
      List<String> releases,
      Set<String> releaseChunks,
      long number) {
    var released = new TreeSet<Integer>();
    for (String name : releases) {
      Integer id = elements.get(name);
      if (id != null) {
        released.add(id);
      }
    }
    if (released.isEmpty()) {
      return;
    }

    // Lookup only. Chunk paths and record order determine the output in changed().
    var touched = new HashMap<Position, Cell>();
    for (Cell cell : cells) {
      touched.put(cell.position(), cell);
    }

    for (String path : releaseChunks) {
      List<Record> records = chunks.get(path);
      if (records == null) {
        continue;
      }

      var next = new ArrayList<Record>();
      for (Record r : records) {
        boolean held =
            r.until() == 0
                && (released.contains(r.element())
                    || r.coOwners().stream().anyMatch(released::contains));
        if (!held) {
          next.add(r);
          continue;
        }

        next.add(
            new Record(
                r.x(), r.y(), r.z(), r.role(), r.element(), r.since(), number, r.coOwners()));
        Cell cell = touched.get(r.position());
        if (!released.contains(r.element()) && (cell == null || !replaces(cell, r.role(), roles))) {
          next.add(
              new Record(
                  r.x(),
                  r.y(),
                  r.z(),
                  r.role(),
                  r.element(),
                  number,
                  0,
                  r.coOwners().stream().filter(id -> !released.contains(id)).toList()));
        }
      }
      chunks.put(path, next);
    }
  }

  /// Reverses an apply after rollback admission. Drops spans opened by the apply and reopens spans
  /// it closed. The rollback advances the receipt pointer while preserving the tables and counters.
  public static Index unmerge(Index before, long number, String receipt) {
    var chunks = new TreeMap<String, List<Record>>(ReferenceJson::compareCodePoints);
    before
        .chunks()
        .forEach((path, records) -> {
          var kept = new ArrayList<Record>();
          for (Record r : records) {
            if (r.since() != number) {
              kept.add(
                  r.until() == number
                      ? new Record(
                          r.x(), r.y(), r.z(), r.role(), r.element(), r.since(), 0, r.coOwners())
                      : r);
            }
          }
          chunks.put(path, kept);
        });

    Manifest was = before.manifest();
    return changed(chunks, was.elements(), was.nextElement(), was.nextRole(), was.roles(), receipt);
  }

  /// Removes drifted records without changing the receipt boundary or allocating ids.
  ///
  /// @param before the index before the acceptance
  /// @param retired the drifted records by the path of their chunk file
  public static Index accept(Index before, SortedMap<String, List<Record>> retired) {
    var chunks = new TreeMap<String, List<Record>>(ReferenceJson::compareCodePoints);
    before
        .chunks()
        .forEach((path, records) -> {
          var kept = new ArrayList<Record>(records);
          kept.removeAll(retired.getOrDefault(path, List.of()));
          chunks.put(path, kept);
        });

    Manifest was = before.manifest();
    return changed(
        chunks, was.elements(), was.nextElement(), was.nextRole(), was.roles(), was.receipt());
  }

  // The index of the records of each chunk, sorted, with the empty chunks gone.
  private static Index changed(
      SortedMap<String, List<Record>> records,
      SortedMap<String, Integer> elements,
      int nextElement,
      int nextRole,
      SortedMap<String, Role> roles,
      String receipt) {
    var chunks = new TreeMap<String, List<Record>>(ReferenceJson::compareCodePoints);
    var files = new TreeMap<String, String>(ReferenceJson::compareCodePoints);
    records.forEach((path, list) -> {
      if (!list.isEmpty()) {
        List<Record> sorted = list.stream().sorted(Record.ORDER).toList();
        chunks.put(path, sorted);
        files.put(path, ReferenceJson.fingerprint(layout(sorted)));
      }
    });

    return new Index(new Manifest(elements, files, nextElement, nextRole, receipt, roles), chunks);
  }

  private static Map<String, String> causes() {
    var causes = new TreeMap<String, String>();
    for (int id : new int[] {3, 82, 83}) {
      causes.put("R-INDEX-" + id, "wrong_files");
    }
    for (int id : new int[] {4, 5, 13, 84}) {
      causes.put("R-INDEX-" + id, "not_canonical");
    }

    causes.put("R-INDEX-6", "invalid_members");
    causes.put("R-INDEX-85", "invalid_members");
    causes.put("R-INDEX-7", "fingerprint_mismatch");
    causes.put("R-INDEX-8", "fingerprint_mismatch");

    for (int id = 14; id <= 21; id++) {
      causes.put("R-INDEX-" + id, "invalid_records");
    }
    causes.put("R-INDEX-179", "invalid_records");
    for (int id : new int[] {9, 10, 22, 23, 25, 86, 87, 88}) {
      causes.put("R-INDEX-" + id, "inconsistent");
    }

    causes.put("R-INDEX-62", "pending");
    return Map.copyOf(causes);
  }
}
