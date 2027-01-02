package org.assemblyengine.engine.index;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.SpatialClass;
import org.jspecify.annotations.Nullable;

/// `index/manifest.json`: the element and role tables, the id counters, the fingerprint of every
/// chunk file and the receipt that last changed the index. Its shape is
/// `schemas/index-manifest.schema.json`.
///
/// @param elements the id of each element, by its name
/// @param roles the id, class and flags of each role, by its name
/// @param nextElement the id the next element is given
/// @param nextRole the id the next role is given
/// @param files the fingerprint of each chunk file's bytes, by its path
/// @param writtenBy the receipt whose change wrote the manifest, and empty for the manifest of an
///   index that no receipt has written
/// @param claims the checked companion fingerprints for a shared manifest, including hidden-only
///   chunks
/// @param heads the history fingerprints in publication order, when the manifest carries heads
/// @param last the newest head on each path in that history, including retired chunks
public record IndexManifest(
    SortedMap<String, Integer> elements,
    SortedMap<String, Role> roles,
    int nextElement,
    int nextRole,
    SortedMap<String, String> files,
    Optional<String> writtenBy,
    Optional<SortedMap<String, String>> claims,
    Optional<List<Head>> heads,
    Optional<Map<String, Head>> last) {
  /// The manifest's path relative to `index/`.
  public static final String NAME = "manifest.json";

  private static final List<String> MEMBERS =
      List.of("elements", "files", "next_element", "next_role", "receipt", "roles");
  private static final Pattern ELEMENT = Pattern.compile("[a-z][a-z0-9_]*");
  private static final Pattern CHUNK_PATH =
      Pattern.compile(
          "[a-z0-9_.-]+/[a-z0-9_./-]+/r\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)"
              + "/c\\.(0|-?[1-9][0-9]*)\\.(0|-?[1-9][0-9]*)\\.own");
  private static final Pattern FINGERPRINT = Pattern.compile("sha256:[0-9a-f]{64}");
  private static final Pattern RECEIPT = Pattern.compile("r-[0-9]{12}");
  private static final Pattern HEAD = Pattern.compile("[ra]-[0-9]{12}");
  private static final long MAX_ID = 2147483646L;

  /// One indexed change. The order of these pairs is independent of the order of the file paths.
  public record Head(String id, Fingerprint fingerprint) {
    /// Only receipt and acceptance IDs can name a head file.
    public Head {
      if (!HEAD.matcher(id).matches()) throw new IllegalArgumentException("Invalid head ID.");
    }

    /// The canonical pair shared by the ordered list and both link tables.
    public JsonValue json() {
      return new JsonArray(List.of(new JsonString(id), new JsonString(fingerprint.text())));
    }

    /// Check both members before a pair can identify a head.
    private static Head parse(Tree entry) {
      var pair = entry.array();
      if (pair.size() != 2) throw entry.mismatch("must be an id and fingerprint pair");
      var id = pair.getFirst().string(HEAD, "must be a receipt or acceptance id");
      return new Head(
          id, new Fingerprint(pair.getLast().string(FINGERPRINT, "must be a fingerprint")));
    }

    /// A null predecessor starts a chain. Even a retired path must be a canonical chunk.
    public static Map<String, Predecessor> previous(Tree listed) {
      var links = new LinkedHashMap<String, Predecessor>();
      listed
          .entries()
          .forEach((path, node) -> {
            checkPath(path, node);
            links.put(
                path,
                node.value() instanceof JsonNull ? Predecessor.FIRST : Predecessor.of(parse(node)));
          });
      return links;
    }

    /// Both link tables use numerical paths even for companion-only chunks.
    private static void checkPath(String path, Tree node) {
      if (Chunk.parse(path).isEmpty()) throw node.mismatch("is not a history chunk path");
    }
  }

  /// A present path with no earlier head starts a chain. An absent path is outside this change.
  public record Predecessor(Optional<Head> head) {
    public static final Predecessor FIRST = new Predecessor(Optional.empty());

    /// Capture the previous value of the checked prefix before advancing the path.
    public static Predecessor of(@Nullable Head head) {
      return head == null ? FIRST : new Predecessor(Optional.of(head));
    }

    /// A first change has an explicit null rather than an omitted key.
    public JsonValue json() {
      return head.map(Head::json).orElse(JsonNull.NULL);
    }
  }

  /// A role's entry in `roles`.
  ///
  /// @param spatialClass its spatial class, such as `body`
  /// @param id the id records name it by
  /// @param scoped whether it is scoped
  /// @param runningWater whether owned air admits running water
  public record Role(String spatialClass, int id, boolean scoped, boolean runningWater) {
    /// A role whose air must stay clear of water.
    public Role(String spatialClass, int id, boolean scoped) {
      this(spatialClass, id, scoped, false);
    }
  }

  /// A manifest written by a receipt.
  public IndexManifest(
      SortedMap<String, Integer> elements,
      SortedMap<String, Role> roles,
      int nextElement,
      int nextRole,
      SortedMap<String, String> files,
      String receipt) {
    this(elements, roles, nextElement, nextRole, files, Optional.of(receipt));
  }

  /// Preserve the manifest shape of worlds without shared claims.
  public IndexManifest(
      SortedMap<String, Integer> elements,
      SortedMap<String, Role> roles,
      int nextElement,
      int nextRole,
      SortedMap<String, String> files,
      Optional<String> writtenBy) {
    this(
        elements,
        roles,
        nextElement,
        nextRole,
        files,
        writtenBy,
        Optional.empty(),
        Optional.empty(),
        Optional.empty());
  }

  /// The companion table can be prepared before the history inventory is attached.
  public IndexManifest(
      SortedMap<String, Integer> elements,
      SortedMap<String, Role> roles,
      int nextElement,
      int nextRole,
      SortedMap<String, String> files,
      Optional<String> writtenBy,
      Optional<SortedMap<String, String>> claims) {
    this(
        elements,
        roles,
        nextElement,
        nextRole,
        files,
        writtenBy,
        claims,
        Optional.empty(),
        Optional.empty());
  }

  /// Copies the tables and the files into code point order.
  public IndexManifest {
    elements = sorted(elements);
    roles = sorted(roles);
    files = sorted(files);
    claims = claims.map(IndexManifest::sorted);
    heads = heads.map(List::copyOf);
    last = last.map(IndexManifest::sorted);
    if (heads.isPresent() != last.isPresent())
      throw new IllegalArgumentException("Expected both history heads and last links.");
    if (heads.isPresent()) {
      if (claims.isEmpty() || writtenBy.isEmpty())
        throw new IllegalArgumentException("Expected a written shared index.");
      var ids = new LinkedHashSet<String>();
      for (var head : heads.orElseThrow()) {
        if (!ids.add(head.id())) throw new IllegalArgumentException("Duplicate head ID.");
      }
    }
  }

  /// Attach the checked history without changing the receipt pointer or numerical tables.
  public IndexManifest withHeads(List<Head> history, Map<String, Head> links) {
    return new IndexManifest(
        elements,
        roles,
        nextElement,
        nextRole,
        files,
        writtenBy,
        claims,
        Optional.of(history),
        Optional.of(links));
  }

  /// The manifest of an index that holds nothing yet, which no file holds: a merge into it writes
  /// its first manifest.
  public static IndexManifest empty() {
    return new IndexManifest(
        Collections.emptySortedMap(),
        Collections.emptySortedMap(),
        1,
        1,
        Collections.emptySortedMap(),
        Optional.empty());
  }

  /// The receipt of a written manifest.
  public String receipt() {
    return writtenBy.orElseThrow(() -> new IllegalStateException("manifest is not written"));
  }

  /// The same manifest with other files and another receipt.
  public IndexManifest with(SortedMap<String, String> nextFiles, String nextReceipt) {
    return new IndexManifest(elements, roles, nextElement, nextRole, nextFiles, nextReceipt);
  }

  private static <V> SortedMap<String, V> sorted(Map<String, V> map) {
    var copy = new TreeMap<String, V>(CodePointOrder.INSTANCE);
    copy.putAll(map);
    return Collections.unmodifiableSortedMap(copy);
  }

  /// The manifest's bytes, canonical JSON.
  public byte[] bytes() {
    return bytes(null);
  }

  /// Serializes the full owner table with the world that owns it.
  public byte[] bytes(@Nullable WorldView layout) {
    return bytes(
        layout, claims.isPresent() ? Objects.requireNonNull(layout).features() : List.of());
  }

  /// Prepare the new declaration's bytes while the checked layout still has its earlier features.
  public byte[] activationBytes(WorldView layout, List<String> features) {
    if (claims.isEmpty()
        || !features.contains(WorldFormat.SHARED_CLAIMS)
        || layout.features().contains(WorldFormat.SHARED_CLAIMS)
        || !features.containsAll(layout.features())) {
      throw new IllegalArgumentException("Expected activation of shared_claims.");
    }
    return bytes(layout, new WorldFormat(Optional.empty(), Map.of(), features).features());
  }

  /// Encode both forms from the same numerical tables and world identity.
  private byte[] bytes(@Nullable WorldView layout, List<String> features) {
    var members = fields(layout);
    if (claims.isPresent()) {
      members.put(
          "features", new JsonArray(features.stream().<JsonValue>map(JsonString::new).toList()));
      var companions = new LinkedHashMap<String, JsonValue>();
      claims.orElseThrow().forEach((path, print) -> companions.put(path, new JsonString(print)));
      members.put("claims", new JsonObject(companions));
      var history = heads.orElseThrow(() -> new IllegalStateException("Missing history heads."));
      members.put("heads", new JsonArray(history.stream().map(Head::json).toList()));
      var links = new LinkedHashMap<String, JsonValue>();
      last.orElseThrow().forEach((path, head) -> links.put(path, head.json()));
      members.put("last", new JsonObject(links));
    }
    return CanonicalJson.write(new JsonObject(members));
  }

  /// Activation leaves the last earlier receipt's fingerprint tied to the old schema.
  byte[] earlierBytes(WorldView layout) {
    return CanonicalJson.write(new JsonObject(fields(layout)));
  }

  /// The earlier and shared manifests use identical numerical tables.
  private Map<String, JsonValue> fields(@Nullable WorldView layout) {
    var members = new LinkedHashMap<String, JsonValue>();
    IndexScope.identify(members, layout);
    var elementIds = new LinkedHashMap<String, JsonValue>();
    elements.forEach((name, id) -> elementIds.put(name, new JsonInteger(id)));
    members.put("elements", new JsonObject(elementIds));

    var prints = new LinkedHashMap<String, JsonValue>();
    files.forEach((path, print) -> prints.put(path, new JsonString(print)));
    members.put("files", new JsonObject(prints));

    members.put("next_element", new JsonInteger(nextElement));
    members.put("next_role", new JsonInteger(nextRole));
    members.put("receipt", new JsonString(receipt()));

    var roleEntries = new LinkedHashMap<String, JsonValue>();
    roles.forEach((name, role) -> {
      var entry = new LinkedHashMap<String, JsonValue>();
      entry.put("class", new JsonString(role.spatialClass()));
      entry.put("id", new JsonInteger(role.id()));
      entry.put("scoped", role.scoped() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
      if (role.runningWater()) {
        entry.put("running_water", JsonBoolean.TRUE);
      }

      roleEntries.put(name, new JsonObject(entry));
    });
    members.put("roles", new JsonObject(roleEntries));
    return members;
  }

  /// Reads the manifest from a tree carrying its reader's context.
  static IndexManifest parse(Tree tree) {
    return parse(tree, IndexScope.SITE);
  }

  /// Parse the original schema before applying any name projection.
  static IndexManifest parse(Tree tree, IndexScope scope) {
    boolean shared = scope.shared() && !scope.imported();
    var members = new ArrayList<>(MEMBERS);
    if (shared) members.addAll(List.of("features", "claims", "heads", "last"));
    Tree root = scope.check(tree, members, List.of());
    if (shared
        && !root.member("features").array().stream()
            .map(Tree::string)
            .toList()
            .equals(Objects.requireNonNull(scope.layout()).features())) {
      throw root.member("features").mismatch("must match the world features");
    }

    // The members are read in this order, and the first that is wrong is the one a refusal names.
    SortedMap<String, Integer> elements = elements(root.member("elements"), scope);
    SortedMap<String, Role> roles = roles(root.member("roles"));
    SortedMap<String, String> files = files(root.member("files"));

    Counters counters = counters(root);

    var claims = root.optional("claims").map(IndexManifest::companions);
    return new IndexManifest(
        elements,
        roles,
        counters.nextElement(),
        counters.nextRole(),
        files,
        Optional.of(counters.receipt()),
        claims,
        root.optional("heads").map(IndexManifest::heads),
        root.optional("last").map(IndexManifest::last));
  }

  /// Reject repeated IDs even when the two fingerprints differ.
  private static List<Head> heads(Tree listed) {
    var ids = new LinkedHashSet<String>();
    var heads = new ArrayList<Head>();
    for (var entry : listed.array()) {
      var head = Head.parse(entry);
      if (!ids.add(head.id())) throw entry.mismatch("repeated history head id");
      heads.add(head);
    }
    return heads;
  }

  /// Each path in the manifest must name a head, even when its chunk has been removed.
  private static Map<String, Head> last(Tree listed) {
    var links = new LinkedHashMap<String, Head>();
    listed
        .entries()
        .forEach((path, node) -> {
          Head.checkPath(path, node);
          links.put(path, Head.parse(node));
        });
    return links;
  }

  /// A companion may exist without a numerical chunk, but never outside its canonical path.
  private static SortedMap<String, String> companions(Tree listed) {
    return table(
        listed.entries(),
        entry -> {
          var node = entry.getValue();
          if (Chunk.parseClaims(entry.getKey()).isEmpty())
            throw node.mismatch("is not a claim chunk path");
          return node.string(FINGERPRINT, "must be a fingerprint");
        });
  }

  /// The id counters and receipt read after the tables.
  private record Counters(int nextElement, int nextRole, String receipt) {}

  /// The next ids and the receipt, read in manifest member order.
  private static Counters counters(Tree root) {
    int nextElement = counter(root.member("next_element"));
    int nextRole = counter(root.member("next_role"));
    String receipt = root.member("receipt").string(RECEIPT, "must be a receipt id");

    return new Counters(nextElement, nextRole, receipt);
  }

  /// The id of each element, by its name.
  private static SortedMap<String, Integer> elements(Tree listed, IndexScope scope) {
    if (scope.layout() == null) {
      return table(listed.entries(), entry -> element(entry.getKey(), entry.getValue()));
    }
    var elements = new TreeMap<String, Integer>(CodePointOrder.INSTANCE);
    listed.entries().forEach((name, node) -> elements.put(scope.element(name, node), id(node)));
    return elements;
  }

  /// An element's id, after its name is checked.
  private static Integer element(String name, Tree node) {
    if (!ELEMENT.matcher(name).matches()) {
      throw node.mismatch("is not an element name");
    }

    return id(node);
  }

  /// The entry of each role, by its name. Every name is checked before any entry is read.
  private static SortedMap<String, Role> roles(Tree listed) {
    return table(listed.resourceIdEntries(), entry -> role(entry.getValue()));
  }

  /// A role's entry: its class, then its id, then its flags.
  private static Role role(Tree node) {
    Tree declared = node.object(List.of("class", "id", "scoped"), List.of("running_water"));
    SpatialClass spatialClass = spatialClass(declared.member("class"));
    int id = id(declared.member("id"));
    boolean scoped = declared.member("scoped").bool();

    return new Role(spatialClass.text(), id, scoped, declared.flag("running_water"));
  }

  /// The spatial class a string names.
  private static SpatialClass spatialClass(Tree node) {
    String text = node.string();
    return Arrays.stream(SpatialClass.values())
        .filter(spatialClass -> spatialClass.text().equals(text))
        .findFirst()
        .orElseThrow(() -> node.mismatch("must be a spatial class"));
  }

  /// The fingerprint of each chunk file's bytes, by the file's path.
  private static SortedMap<String, String> files(Tree listed) {
    return table(listed.entries(), entry -> file(entry.getKey(), entry.getValue()));
  }

  /// A chunk file's fingerprint, after its path is checked.
  private static String file(String path, Tree node) {
    if (!CHUNK_PATH.matcher(path).matches()) {
      throw node.mismatch("is not a chunk path");
    }

    return node.string(FINGERPRINT, "must be a fingerprint");
  }

  /// Reads named entries into a code point-sorted table.
  private static <V> SortedMap<String, V> table(
      Map<String, Tree> entries, Function<Map.Entry<String, Tree>, V> read) {
    return entries.entrySet().stream()
        .collect(
            Collectors.toMap(
                Map.Entry::getKey,
                read,
                (left, right) -> left,
                () -> new TreeMap<>(CodePointOrder.INSTANCE)));
  }

  private static int id(Tree node) {
    return (int) node.integerBetween(1, MAX_ID);
  }

  private static int counter(Tree node) {
    return (int) node.integerBetween(1, MAX_ID + 1);
  }
}
