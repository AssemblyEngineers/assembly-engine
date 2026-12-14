package org.assemblyengine.engine.render.scene;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.DesignCells;
import org.assemblyengine.engine.core.DigestPrefix;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.RetainedCompile;
import org.assemblyengine.engine.core.SceneReply;
import org.assemblyengine.engine.reader.Reading;
import org.assemblyengine.engine.render.asset.AssetArchive;
import org.assemblyengine.engine.render.asset.BiomeColors;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.store.SnapshotLoad;
import org.assemblyengine.engine.store.SnapshotStore;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredFile;
import org.assemblyengine.engine.store.StoredFindings;
import org.assemblyengine.engine.store.StoredKind;
import org.assemblyengine.sync.protocol.Parsed;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Answers `ae/scene/tiles`: the scene tiles of the world layer of a stored snapshot and of the
/// design layer of the retained compile over a region, each written to the site's scene store under
/// the digest of its key and listed in the result.
///
/// The checks are made in a fixed order and the first that fails is the refusal: the shape of the
/// parameters, the detail, the layers, the region, the count of tiles, the snapshot, the registry
/// dump, the asset archive, the compile, the store, and then each tile as it is built. A refusal
/// before the tiles writes nothing, and a tile that is refused leaves the tiles before it written.
/// A tile whose file is at its name already is not built again, since its key names everything its
/// bytes depend on.
///
/// The request takes no lock of the snapshot store, as no command that only reads the store does,
/// so a prune of the store that removes the selected snapshot while the request reads it ends the
/// request with a failure to read it or with the refusal of a selector that names no file.
public final class TilesRequest {
  /// The method of the request, which a finding names it by.
  static final String METHOD = "ae/scene/tiles";

  // The most tiles of one layer a request may ask for, a block of 5 by 5.
  private static final int MOST_TILES = 25;
  private static final int COLUMNS = 64;
  // The version of the quads this engine builds, which every key holds.
  private static final int FORMAT = 3;
  private static final String WORLD = "world";
  private static final String DESIGN = "design";
  private static final String FINGERPRINT = "sha256:";
  private static final Set<String> LAYERS = Set.of(WORLD, DESIGN);
  private static final Set<String> MEMBERS =
      Set.of("assets", "compile", "detail", "layers", "region", "registry", "snapshot");

  private final Path site;
  private final SnapshotStore snapshots;

  /// A request on the site, which reads its stored snapshots through `snapshots`.
  public TilesRequest(Path site, SnapshotStore snapshots) {
    this.site = site;
    this.snapshots = snapshots;
  }

  /// Parameters of the right shape.
  ///
  /// @param assets the path of the asset archive, or empty for none
  /// @param compile the identity of the compile asked for, or empty for none
  /// @param registry the selector of the registry dump that colors the world layer, or empty for
  ///   none
  private record Asked(
      Optional<String> assets,
      Optional<String> compile,
      long detail,
      List<String> layers,
      SceneParams.Box box,
      Optional<String> registry,
      String snapshot) {}

  /// The registry dump a request read, or the dump of no biomes that stands for none.
  ///
  /// @param fingerprint the fingerprint of the dump's bytes, or `null` for none
  /// @param biomes the biomes the dump holds by id, none for no dump or a dump without biomes
  private record Dump(JsonValue fingerprint, Map<String, BiomeColors.Entry> biomes) {}

  /// The tiles of each layer of a request: from the first to the last on each axis.
  private record Tiles(int west, int north, int east, int south) {
    /// The tiles of a region's columns.
    static Tiles of(DesignCells.Region region) {
      return new Tiles(
          Math.toIntExact(Math.floorDiv(region.minX(), COLUMNS)),
          Math.toIntExact(Math.floorDiv(region.minZ(), COLUMNS)),
          Math.toIntExact(Math.floorDiv(region.maxX(), COLUMNS)),
          Math.toIntExact(Math.floorDiv(region.maxZ(), COLUMNS)));
    }

    long count() {
      return ((long) east - west + 1) * ((long) south - north + 1);
    }
  }

  /// The asset archive a request read, or the archive of no entries that stands for none.
  ///
  /// @param fingerprint the fingerprint of the archive's bytes, or `null` for none
  private record Archive(JsonValue fingerprint, Map<String, byte[]> entries) {}

  /// What every tile of a request shares: where it is written, how its cells are drawn, and the
  /// members of its key and file that come from the request.
  ///
  /// @param level the detail as the key and the file hold it
  /// @param assets the fingerprint of the asset archive, or `null`
  private record Shared(
      SceneStore store, SceneTiles drawn, SceneDetail detail, long level, JsonValue assets) {}

  /// What the entry of a tile says about its file.
  private record Entry(Fingerprint key, String path, int quads, boolean built) {}

  /// The tiles of a request, or one of them: their entries in the result, or the cause the first
  /// that cannot be built is refused for.
  private sealed interface Placed {
    /// The tiles are in the store.
    ///
    /// @param value the entry of one tile, or the array of the entries of every tile
    record Listed(JsonValue value) implements Placed {}

    /// The tile cannot be built.
    record Refused(Cause cause) implements Placed {}
  }

  /// Answers a request, with the retained compile of the session for its design layer.
  ///
  /// @param params the request's parameters
  /// @param retained the latest bound compile of the session, or none
  /// @throws EngineIoException when a stored file, the asset archive or a tile cannot be read, or a
  ///   tile cannot be written
  /// @throws InterruptedException when the request is cancelled between two tiles; the tiles
  ///   written before stay, whole
  public SceneReply answer(JsonValue params, RetainedCompile retained)
      throws EngineIoException, InterruptedException {
    return answer(params, () -> retained);
  }

  /// Answers a request, obtaining the retained compile only when its design layer needs it.
  public SceneReply answer(JsonValue params, Supplier<RetainedCompile> retained)
      throws EngineIoException, InterruptedException {
    Optional<Asked> shape = shape(params);
    if (shape.isEmpty()) {
      return SceneReply.invalid();
    }

    Asked asked = shape.orElseThrow();
    Optional<Cause> refusal = refusal(asked);
    if (refusal.isPresent()) {
      return SceneReply.refusal(refusal.orElseThrow(), METHOD);
    }

    return switch (snapshot(asked.snapshot())) {
      case Outcome.Refused<SnapshotLoad> refused -> refused(refused.findings());
      case Outcome.Done<SnapshotLoad> loaded -> registered(asked, loaded.value(), retained);
    };
  }

  /// Answers a request whose snapshot was read, from its registry dump on.
  private SceneReply registered(
      Asked asked, SnapshotLoad snapshot, Supplier<RetainedCompile> retained)
      throws EngineIoException, InterruptedException {
    return switch (registry(asked)) {
      case Outcome.Refused<Dump> refused -> refused(refused.findings());
      case Outcome.Done<Dump> dump -> archived(asked, snapshot, dump.value(), retained);
    };
  }

  /// Answers a request whose registry dump was read, from its asset archive on.
  private SceneReply archived(
      Asked asked, SnapshotLoad snapshot, Dump dump, Supplier<RetainedCompile> retained)
      throws EngineIoException, InterruptedException {
    Outcome<Archive> archive = archive(asked);
    if (archive instanceof Outcome.Refused<Archive> refused) {
      return refused(refused.findings());
    }

    Optional<RetainedDesign> design = design(asked, retained);
    if (design.isPresent() && design.get() instanceof RetainedDesign.Refused refused) {
      return refused.reply();
    }

    Archive read = ((Outcome.Done<Archive>) archive).value();
    var found = design.map(RetainedDesign.Found.class::cast);
    return stored(new Read(asked, snapshot, dump, read, found));
  }

  /// What a request read before it checks its store.
  ///
  /// @param found the design cells of the compile, or empty for a request without the design layer
  private record Read(
      Asked asked,
      SnapshotLoad snapshot,
      Dump dump,
      Archive archive,
      Optional<RetainedDesign.Found> found) {}

  /// Answers a request whose inputs were read, from the check of its store on.
  private SceneReply stored(Read read) throws EngineIoException, InterruptedException {
    var store = new SceneStore(site);
    if (store.hasLink()) {
      return SceneReply.refusal(Cause.STORE_IS_LINK, METHOD);
    }

    Asked asked = read.asked();
    SceneDetail detail = asked.detail() == 0 ? SceneDetail.EVERY_QUAD : SceneDetail.CUBE_LIKE;
    var colors = BiomeColors.of(read.dump().biomes(), read.archive().entries());
    var drawings = new SceneDrawings(read.archive().entries(), colors);
    var drawn = new SceneTiles(drawings);
    var shared = new Shared(store, drawn, detail, asked.detail(), read.archive().fingerprint());

    var layers = new ArrayList<Layer>();
    for (String name : asked.layers()) {
      // Only a request whose layers hold the design layer has found a compile.
      layers.add(
          name.equals(WORLD)
              ? new World(read.snapshot(), read.dump().fingerprint(), drawings)
              : new Design(read.found().orElseThrow().cells().get()));
    }

    Tiles tiles = Tiles.of(asked.box().region().orElseThrow());
    return switch (tiles(shared, layers, tiles)) {
      case Placed.Refused refused -> SceneReply.refusal(refused.cause(), METHOD);
      case Placed.Listed listed -> new SceneReply.Result(result(read, listed));
    };
  }

  /// Builds or finds every tile of every layer in the order of the result, and gives their entries
  /// as one array, or the refusal of the first tile that cannot be built.
  private static Placed tiles(Shared shared, List<Layer> layers, Tiles tiles)
      throws EngineIoException, InterruptedException {
    var entries = new ArrayList<JsonValue>();

    for (Layer layer : layers) {
      for (int tz = tiles.north(); tz <= tiles.south(); tz++) {
        for (int tx = tiles.west(); tx <= tiles.east(); tx++) {
          if (Thread.interrupted()) {
            throw new InterruptedException("the scene request was cancelled");
          }

          Placed placed = tile(shared, layer, tx, tz);
          if (placed instanceof Placed.Refused) {
            return placed;
          }
          entries.add(((Placed.Listed) placed).value());
        }
      }
    }

    return new Placed.Listed(new JsonArray(entries));
  }

  /// Finds the tile `(tx, tz)` of a layer in the store, or builds and writes it, and gives its
  /// entry.
  private static Placed tile(Shared shared, Layer layer, int tx, int tz) throws EngineIoException {
    Fingerprint key = key(shared, layer, tx, tz);
    String digest = key.digits();
    if (shared.store().holds(SceneStore.Folder.TILES, digest)) {
      String path = SceneStore.path(SceneStore.Folder.TILES, digest);
      var kept = new Entry(key, path, count(shared.store(), digest), false);
      return new Placed.Listed(entry(shared, layer, tx, tz, kept));
    }

    return switch (shared.drawn().build(layer.layer(), tx, tz, shared.detail())) {
      case TileQuads.Refused refused -> new Placed.Refused(cause(refused.refusal()));
      case TileQuads.Built quads -> {
        String assets = new String(CanonicalJson.write(shared.assets()), StandardCharsets.UTF_8);
        long unknown = layer.unknown(tx, tz);
        var header =
            new TileFile.Header(assets, (int) shared.level(), layer.name(), tx, tz, unknown);

        SceneStore.Placed written =
            shared
                .store()
                .place(SceneStore.Folder.TILES, digest, out -> TileFile.write(out, header, quads));
        var listed = new Entry(key, written.path(), quads.count(), written.built());
        yield new Placed.Listed(entry(shared, layer, tx, tz, listed));
      }
    };
  }

  /// The fingerprint of the key of the tile `(tx, tz)` of a layer, whose digest names its file.
  private static Fingerprint key(Shared shared, Layer layer, int tx, int tz) {
    var key = new LinkedHashMap<String, JsonValue>();

    key.put("assets", shared.assets());
    key.put("cells", layer.cells(tx, tz));
    key.put("detail", new JsonInteger(shared.level()));
    key.put("format", new JsonInteger(FORMAT));
    key.put("layer", new JsonString(layer.name()));
    key.put("registry", layer.registry());
    key.put("snapshot", layer.snapshot());
    key.put("tx", new JsonInteger(tx));
    key.put("tz", new JsonInteger(tz));

    return Fingerprint.of(new JsonObject(key));
  }

  /// The entry of a tile in the result.
  private static JsonValue entry(Shared shared, Layer layer, int tx, int tz, Entry tile) {
    var members = new LinkedHashMap<String, JsonValue>();

    members.put("built", tile.built() ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    members.put("detail", new JsonInteger(shared.level()));
    members.put("key", new JsonString(tile.key().text()));
    members.put("layer", new JsonString(layer.name()));
    members.put("path", new JsonString(tile.path()));
    members.put("quads", new JsonInteger(tile.quads()));
    members.put("tx", new JsonInteger(tx));
    members.put("tz", new JsonInteger(tz));

    return new JsonObject(members);
  }

  /// The count of quads of a tile whose file is at its name, from the start of the file.
  ///
  /// @throws EngineIoException when the file cannot be read or does not start as a tile does
  private static int count(SceneStore store, String digest) throws EngineIoException {
    byte[] start = store.start(SceneStore.Folder.TILES, digest, TileFile.START);
    OptionalInt count = TileFile.count(start);
    if (count.isEmpty()) {
      String path = SceneStore.path(SceneStore.Folder.TILES, digest);
      throw new EngineIoException(
          path, "reading the count of quads of a scene tile", new NotATile());
    }

    return count.getAsInt();
  }

  /// The result: the archive and the compile the tiles were built from, and their entries. A
  /// request without the design layer has no compile, is not stale and has no versions.
  private static JsonValue result(Read read, Placed.Listed tiles) {
    Optional<RetainedCompile.Bound> compile = read.found().map(RetainedDesign.Found::compile);
    JsonValue identity =
        compile.<JsonValue>map(bound -> new JsonString(bound.identity())).orElse(JsonNull.NULL);
    boolean stale = compile.filter(RetainedCompile.Bound::stale).isPresent();
    JsonValue versions =
        compile.map(RetainedDesign::versions).orElseGet(() -> new JsonObject(Map.of()));

    var members = new LinkedHashMap<String, JsonValue>();
    members.put("assets", read.archive().fingerprint());
    members.put("compile", identity);
    members.put("stale", stale ? JsonBoolean.TRUE : JsonBoolean.FALSE);
    members.put("tiles", tiles.value());
    members.put("versions", versions);

    return new JsonObject(members);
  }

  /// The refusal of the first of the checks of the detail, the layers, the region and the count of
  /// tiles that a request fails, or nothing when it passes them all.
  private static Optional<Cause> refusal(Asked asked) {
    if (asked.detail() != 0 && asked.detail() != 1) {
      return Optional.of(Cause.DETAIL);
    }

    List<String> layers = asked.layers();
    boolean known = LAYERS.containsAll(layers);
    if (layers.isEmpty() || !known || layers.stream().distinct().count() != layers.size()) {
      return Optional.of(Cause.LAYERS);
    }

    Optional<DesignCells.Region> region = asked.box().region();
    if (region.isEmpty()) {
      return Optional.of(Cause.REGION);
    }

    return Tiles.of(region.orElseThrow()).count() > MOST_TILES
        ? Optional.of(Cause.TOO_MANY_TILES)
        : Optional.empty();
  }

  /// The snapshot a selector names, read as `ae plan` reads one. A selector that is not a prefix of
  /// a digest names no stored file.
  private Outcome<SnapshotLoad> snapshot(String selector) throws EngineIoException {
    Optional<DigestPrefix> prefix = DigestPrefix.parse(selector);
    if (prefix.isEmpty()) {
      return new Outcome.Refused<>(List.of(StoredFindings.absent(selector, Cause.UNKNOWN)));
    }

    return snapshots.loadSnapshot(prefix.orElseThrow());
  }

  /// The registry dump a selector names, read as `ae plan --registry` reads one: a selector that is
  /// not a prefix of a digest names no stored file, and a file its reader or the protocol's model
  /// refuses is refused with the cause of the refusal. A request that names none reads none.
  private Outcome<Dump> registry(Asked asked) throws EngineIoException {
    if (asked.registry().isEmpty()) {
      return new Outcome.Done<>(new Dump(JsonNull.NULL, Map.of()));
    }

    String selector = asked.registry().orElseThrow();
    Optional<DigestPrefix> prefix = DigestPrefix.parse(selector);
    if (prefix.isEmpty()) {
      return new Outcome.Refused<>(List.of(StoredFindings.absent(selector, Cause.UNKNOWN)));
    }

    return switch (snapshots.open(StoredKind.REGISTRY, prefix.orElseThrow())) {
      case Outcome.Refused<StoredFile> refused -> refused.refusedAs();
      case Outcome.Done<StoredFile> found -> dump(selector, found.value());
    };
  }

  /// The dump a found file holds, if the reader accepts it. The reader checks the schema, and the
  /// protocol's model the rules a schema cannot state, so a refusal by either is a file that does
  /// not match its members.
  private static Outcome<Dump> dump(String selector, StoredFile found) {
    Reading<String> reading =
        StoreReader.read(StoredKind.REGISTRY, found.fileName(), found.bytes());
    if (reading instanceof Reading.Refused<String> refused) {
      return new Outcome.Refused<>(
          List.of(StoredFindings.refused(StoredKind.REGISTRY, found, selector, refused.refusal())));
    }

    if (Registry.read(found.bytes()) instanceof Parsed.Invalid<Registry>) {
      return new Outcome.Refused<>(
          List.of(StoredFindings.invalidMembers(StoredKind.REGISTRY, found, selector)));
    }

    Map<String, BiomeColors.Entry> biomes =
        CanonicalJson.read(found.bytes()) instanceof ReadResult.Accepted(var value)
            ? BiomeColors.entriesOf(value)
            : Map.of();
    return new Outcome.Done<>(
        new Dump(new JsonString(Fingerprint.of(found.bytes()).text()), biomes));
  }

  /// The asset archive at a path relative to the site unless it is absolute, read as `ae render`
  /// reads one, or the archive of no entries when the request names none. A path the file system
  /// cannot name has no file.
  private Outcome<Archive> archive(Asked asked) throws EngineIoException {
    if (asked.assets().isEmpty()) {
      return new Outcome.Done<>(new Archive(JsonNull.NULL, Map.of()));
    }

    String path = asked.assets().orElseThrow();
    Path file;
    try {
      file = site.resolve(path);
    } catch (InvalidPathException _) {
      Finding missing = new Finding.Named(Code.RENDER_ASSETS, Cause.MISSING, Place.NONE, path);
      return new Outcome.Refused<>(List.of(missing));
    }

    return switch (AssetArchive.open(path, file)) {
      case Outcome.Refused<AssetArchive> refused -> new Outcome.Refused<>(refused.findings());
      case Outcome.Done<AssetArchive> opened ->
          new Outcome.Done<>(
              new Archive(new JsonString(opened.value().fingerprint()), opened.value().entries()));
    };
  }

  /// The design cells of the compile a request asks for, or the refusal of a request that cannot
  /// have them, or nothing for a request whose layers do not hold the design layer.
  private static Optional<RetainedDesign> design(Asked asked, Supplier<RetainedCompile> retained) {
    if (!asked.layers().contains(DESIGN)) {
      return Optional.empty();
    }

    return Optional.of(
        asked.compile().isEmpty()
            ? new RetainedDesign.Refused(SceneReply.refusal(Cause.NO_DESIGN, METHOD))
            : RetainedDesign.of(retained.get(), asked.compile().orElseThrow(), METHOD));
  }

  /// The refusal of a request for the first finding a reader gave.
  private static SceneReply refused(List<Finding> findings) {
    return new SceneReply.Refused(
        SceneReply.INVALID_PARAMS, "Invalid params", Optional.of(findings.getFirst()));
  }

  /// The cause of the refusal of a tile.
  private static Cause cause(TileQuads.Refusal refusal) {
    return switch (refusal) {
      case MODEL_NUMBER -> Cause.MODEL_NUMBER;
      case TOO_MANY_QUADS -> Cause.TOO_MANY_QUADS;
    };
  }

  /// The members of parameters of the right shape, or nothing when they break the schema of the
  /// request: an object of exactly its seven members, `assets` a text or null, `compile` an
  /// identity or null, `detail` a whole number, `layers` an array of texts, `region` a box,
  /// `registry` a text or null and `snapshot` a text.
  private static Optional<Asked> shape(JsonValue params) {
    if (!(params instanceof JsonObject object) || !object.members().keySet().equals(MEMBERS)) {
      return Optional.empty();
    }

    Map<String, JsonValue> members = object.members();
    JsonValue assets = member(members, "assets");
    JsonValue compile = member(members, "compile");
    JsonValue registry = member(members, "registry");
    boolean identity = compile instanceof JsonString(String text) && SceneParams.isIdentity(text);
    boolean nullable =
        (assets instanceof JsonNull || assets instanceof JsonString)
            && (registry instanceof JsonNull || registry instanceof JsonString)
            && (compile instanceof JsonNull || identity);
    if (!nullable
        || !(members.get("detail") instanceof JsonInteger(long detail))
        || !(members.get("snapshot") instanceof JsonString(String snapshot))
        || !(members.get("layers") instanceof JsonArray(List<JsonValue> layers))) {
      return Optional.empty();
    }

    Optional<List<String>> words = words(layers);
    Optional<SceneParams.Box> box = SceneParams.box(member(members, "region"));
    return words.isEmpty() || box.isEmpty()
        ? Optional.empty()
        : Optional.of(
            new Asked(
                text(assets),
                text(compile),
                detail,
                words.get(),
                box.get(),
                text(registry),
                snapshot));
  }

  /// A member of parameters whose names are the request's.
  private static JsonValue member(Map<String, JsonValue> members, String name) {
    return Objects.requireNonNull(members.get(name), "the parameters were found to hold " + name);
  }

  /// The text of a value that is a text, or empty for null.
  private static Optional<String> text(JsonValue value) {
    return value instanceof JsonString(String text) ? Optional.of(text) : Optional.empty();
  }

  /// The texts of an array whose elements are all texts, or nothing.
  private static Optional<List<String>> words(List<JsonValue> elements) {
    var words = new ArrayList<String>();
    for (JsonValue element : elements) {
      if (!(element instanceof JsonString(String word))) {
        return Optional.empty();
      }
      words.add(word);
    }

    return Optional.of(words);
  }

  /// A layer of a request, and the members of its tiles' keys and files that depend on it.
  private sealed interface Layer permits World, Design {
    /// The layer's name in a key, a file and an entry.
    String name();

    /// The cells the layer draws, worked out when a tile of it is first built.
    SceneLayer layer();

    /// The `cells` member of the key of the tile `(tx, tz)`.
    JsonValue cells(int tx, int tz);

    /// The `snapshot` member of the key.
    JsonValue snapshot();

    /// The `registry` member of the key.
    JsonValue registry();

    /// The count of the tile's unknown cells.
    long unknown(int tx, int tz);
  }

  /// The world layer of a stored snapshot, whose tiles' keys hold its fingerprint and that of the
  /// registry dump that colors it.
  private static final class World implements Layer {
    private final SnapshotLoad snapshot;
    private final JsonValue registry;
    private final SceneDrawings drawings;
    // The view is worked out only for a request that builds a world tile.
    private @Nullable WorldLayer cells;

    World(SnapshotLoad snapshot, JsonValue registry, SceneDrawings drawings) {
      this.snapshot = snapshot;
      this.registry = registry;
      this.drawings = drawings;
    }

    @Override
    public JsonValue registry() {
      return registry;
    }

    @Override
    public String name() {
      return WORLD;
    }

    @Override
    public SceneLayer layer() {
      return built();
    }

    @Override
    public JsonValue cells(int tx, int tz) {
      return JsonNull.NULL;
    }

    @Override
    public JsonValue snapshot() {
      return new JsonString(FINGERPRINT + snapshot.digest());
    }

    @Override
    public long unknown(int tx, int tz) {
      return built().unknown(tx, tz);
    }

    /// The cells of the snapshot, worked out on the first call.
    private WorldLayer built() {
      WorldLayer known = cells;
      if (known == null) {
        known = new WorldLayer(snapshot.snapshot(), drawings);
        cells = known;
      }
      return known;
    }
  }

  /// The design layer of design cells, whose tiles' keys hold the fingerprint of the runs in the
  /// tile's columns and the ring of cells around them, and which counts no cell unknown.
  private static final class Design implements Layer {
    private final DesignCells design;
    private @Nullable DesignLayer cells;

    Design(DesignCells design) {
      this.design = design;
    }

    @Override
    public String name() {
      return DESIGN;
    }

    @Override
    public SceneLayer layer() {
      DesignLayer known = cells;
      if (known == null) {
        known = new DesignLayer(design);
        cells = known;
      }
      return known;
    }

    @Override
    public JsonValue cells(int tx, int tz) {
      byte[] runs = DesignCellsFile.runs(DesignLayer.ring(design, tx, tz));
      return new JsonString(Fingerprint.of(runs).text());
    }

    @Override
    public JsonValue snapshot() {
      return JsonNull.NULL;
    }

    @Override
    public JsonValue registry() {
      return JsonNull.NULL;
    }

    @Override
    public long unknown(int tx, int tz) {
      return 0;
    }
  }

  /// A file at a tile's name that does not start as a tile does.
  private static final class NotATile extends IOException {
    private static final long serialVersionUID = 1L;
  }
}
