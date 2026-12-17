package org.assemblyengine.engine.render.scene;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.IntUnaryOperator;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.DesignCells;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.render.asset.AssetArchive;
import org.assemblyengine.engine.render.asset.SceneDetail;
import org.assemblyengine.engine.render.asset.SceneDrawings;
import org.assemblyengine.engine.render.asset.SceneQuad;
import org.junit.jupiter.api.Test;

/// Builds every world tile and every design tile of the scene tiles fixtures with the engine's
/// geometry and holds it to the tile the case expects, byte for byte or by its digest, and every
/// refusal of a world tile for a model number or for too many quads to the tile the case refuses.
/// The tile file around the quads, its name and its key are written here by the contract's rules,
/// the snapshot's cells read from its file ([FixtureSnapshot]) and the design cells from the facts
/// of the case ([DesignFacts]), since the request that does those is not this code's.
class SceneTileFixturesTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles");
  private static final Path INPUTS = FIXTURES.resolve("inputs");
  private static final String TILES = ".ae/scene/tiles/";
  private static final int COLUMNS = 64;

  /// One case's request, as far as the world tiles read it, and the cause of the case's refusal.
  private record Request(
      Optional<String> assets,
      int detail,
      List<String> layers,
      Tiles tiles,
      String snapshot,
      Optional<String> refusal) {}

  /// The tiles of a request's region, from the first to the last on each axis.
  private record Tiles(long west, long north, long east, long south) {}

  @Test
  void everyWorldTileOfTheFixturesIsTheTileTheEngineBuilds() throws Exception {
    var checked = new TreeMap<String, Integer>();

    for (Path directory : cases()) {
      Optional<Request> request = request(directory);
      if (request.isEmpty() || !request.get().layers().contains("world")) {
        continue;
      }
      Optional<String> refusal = request.get().refusal();
      if (refusal.isPresent()
          && (!request.get().layers().equals(List.of("world"))
              || !(refusal.get().equals("model_number")
                  || refusal.get().equals("too_many_quads")))) {
        continue;
      }

      var world = new WorldSource(snapshot(request.get().snapshot()));
      checked.put(directory.getFileName().toString(), check(directory, request.get(), world));
    }

    // The world cases of the fixtures with a tile to check, by the count each held.
    assertTrue(checked.size() >= 50, "the world cases checked: " + checked);
    checked.forEach((name, count) -> assertTrue(count > 0, name + " checked no tile"));
  }

  @Test
  void everyDesignTileOfTheFixturesIsTheTileTheEngineBuildsOverTheCompilesDesignCells()
      throws Exception {
    var checked = new TreeMap<String, Integer>();

    for (Path directory : cases()) {
      Optional<Request> request = request(directory);
      if (request.isEmpty()
          || !request.get().layers().contains("design")
          || request.get().refusal().isPresent()) {
        continue;
      }

      Path facts = directory.resolve("design.txt");
      var compile = (RetainedCompile.Bound) DesignFacts.read(Files.readAllLines(facts));
      var design = new DesignSource(compile.design().orElseThrow().get());
      checked.put(directory.getFileName().toString(), check(directory, request.get(), design));
    }

    // The design cases of the fixtures with a tile to check: the ring cases among them.
    assertTrue(checked.size() >= 13, "the design cases checked: " + checked);
    checked.forEach((name, count) -> assertTrue(count > 0, name + " checked no tile"));
  }

  /// Where a layer of a tile gets its cells, and the members of its key and file that depend on it.
  private sealed interface Source permits WorldSource, DesignSource {
    String layerName();

    SceneLayer layer();

    /// The `snapshot` member of the key.
    JsonValue snapshotKey();

    /// The `cells` member of the key for the tile `(tx, tz)`.
    JsonValue cells(int tx, int tz);

    /// The count of unknown cells of the tile.
    long unknown(long tx, long tz);
  }

  /// The world layer of a stored snapshot.
  private record WorldSource(FixtureSnapshot snapshot) implements Source {
    @Override
    public String layerName() {
      return "world";
    }

    @Override
    public SceneLayer layer() {
      return snapshot;
    }

    @Override
    public JsonValue snapshotKey() {
      return new JsonString(Fingerprint.of(snapshot.bytes()).text());
    }

    @Override
    public JsonValue cells(int tx, int tz) {
      return JsonNull.NULL;
    }

    @Override
    public long unknown(long tx, long tz) {
      return snapshot.unknown(tx, tz);
    }
  }

  /// The design layer of the design cells of a compile, whose key holds the fingerprint of the runs
  /// in the tile's columns and the ring around them.
  private record DesignSource(DesignCells cells, DesignLayer layer) implements Source {
    DesignSource(DesignCells cells) {
      this(cells, new DesignLayer(cells));
    }

    @Override
    public String layerName() {
      return "design";
    }

    @Override
    public JsonValue snapshotKey() {
      return JsonNull.NULL;
    }

    @Override
    public JsonValue cells(int tx, int tz) {
      byte[] runs = DesignCellsFile.runs(DesignLayer.ring(cells, tx, tz));
      return new JsonString(Fingerprint.of(runs).text());
    }

    @Override
    public long unknown(long tx, long tz) {
      return 0;
    }
  }

  /// Checks the tiles of one layer of a case in the order of the result, and gives how many it
  /// checked.
  private int check(Path directory, Request request, Source source) throws Exception {
    AssetArchive archive = archive(request);
    var tiles = new SceneTiles(new SceneDrawings(archive.entries()));
    Map<String, String> digests = listedDigests(directory);
    Optional<String> refusal = request.refusal();
    int checked = 0;

    for (long tz = request.tiles().north(); tz <= request.tiles().south(); tz++) {
      for (long tx = request.tiles().west(); tx <= request.tiles().east(); tx++) {
        String name = name(archive, request, source, tx, tz);
        SceneDetail detail = request.detail() == 0 ? SceneDetail.EVERY_QUAD : SceneDetail.CUBE_LIKE;
        TileQuads built = tiles.build(source.layer(), (int) tx, (int) tz, detail);
        Optional<byte[]> expected = expectedBytes(directory, name);
        String where = directory.getFileName() + " tile (" + tx + ", " + tz + ")";

        if (expected.isEmpty() && !digests.containsKey(TILES + name)) {
          String cause = refusal.orElseThrow(() -> new AssertionError(where + " has no file"));
          var refused = assertInstanceOf(TileQuads.Refused.class, built, where);
          assertEquals(cause, refused.refusal().name().toLowerCase(Locale.ROOT), where);
          return checked + 1;
        }

        var quads = assertInstanceOf(TileQuads.Built.class, built, where);
        var text = new Sink(expected.isPresent());
        write(text, quads, archive, request, new Columns(source, tx, tz));
        if (expected.isPresent()) {
          assertEquals(new String(expected.get(), StandardCharsets.UTF_8), text.text(), where);
        } else {
          assertEquals(digests.get(TILES + name), text.digest(), where);
        }
        checked++;
      }
    }
    return checked;
  }

  /// The tile's file name: the digest of the fingerprint of its key's canonical JSON.
  private static String name(
      AssetArchive archive, Request request, Source source, long tx, long tz) {
    var key = new LinkedHashMap<String, JsonValue>();
    key.put(
        "assets",
        request.assets().isPresent() ? new JsonString(archive.fingerprint()) : JsonNull.NULL);
    key.put("cells", source.cells((int) tx, (int) tz));
    key.put("detail", new JsonInteger(request.detail()));
    key.put("format", new JsonInteger(3));
    key.put("layer", new JsonString(source.layerName()));
    key.put("registry", JsonNull.NULL);
    key.put("snapshot", source.snapshotKey());
    key.put("tx", new JsonInteger(tx));
    key.put("tz", new JsonInteger(tz));
    return Fingerprint.of(new JsonObject(key)).digits() + ".json";
  }

  /// The columns of one tile of a layer.
  private record Columns(Source source, long tx, long tz) {}

  /// Writes the canonical text of the tile file around the quads.
  private static void write(
      Sink text, TileQuads.Built quads, AssetArchive archive, Request request, Columns columns) {
    text.append("{\"assets\":");
    text.append(request.assets().isPresent() ? string(archive.fingerprint()) : "null");
    text.append(",\"count\":" + quads.count() + ",\"detail\":" + request.detail());
    text.append(",\"layer\":\"" + columns.source().layerName() + "\",\"quads\":{\"marks\":");
    ints(text, quads.count(), quads::mark);
    text.append(",\"shades\":");
    ints(text, quads.count(), quads::shade);
    text.append(",\"textures\":");
    ints(text, quads.count(), quads::texture);
    text.append(",\"tints\":");
    ints(text, quads.count(), quads::tint);
    text.append(",\"translucent\":");
    ints(text, quads.count(), quads::translucent);
    text.append(",\"vertices\":");
    ints(text, quads.count() * SceneQuad.NUMBERS, i -> quads.vertex(i / 20, i % 20));
    text.append("},\"textures\":[");
    for (int i = 0; i < quads.textures().size(); i++) {
      text.append((i == 0 ? "" : ",") + string(quads.textures().get(i)));
    }
    text.append("],\"tx\":" + columns.tx() + ",\"tz\":" + columns.tz());
    long unknown = columns.source().unknown(columns.tx(), columns.tz());
    text.append(",\"unit\":64,\"unknown\":" + unknown + "}");
  }

  private static void ints(Sink text, int count, IntUnaryOperator at) {
    var line = new StringBuilder("[");
    for (int i = 0; i < count; i++) {
      line.append(i == 0 ? "" : ",").append(at.applyAsInt(i));
      if (line.length() > Sink.CHUNK) {
        text.append(line);
        line.setLength(0);
      }
    }
    text.append(line.append(']'));
  }

  private static String string(String value) {
    return new String(CanonicalJson.write(new JsonString(value)), StandardCharsets.UTF_8);
  }

  /// Where the text of a tile goes: kept when the case keeps the file, and otherwise only hashed,
  /// in pieces, so a tile of a million quads is never held as text.
  private static final class Sink {
    static final int CHUNK = 1 << 16;
    private final StringBuilder kept = new StringBuilder();
    private final MessageDigest digest;
    private final boolean keep;

    Sink(boolean keep) throws NoSuchAlgorithmException {
      this.keep = keep;
      this.digest = MessageDigest.getInstance("SHA-256");
    }

    void append(CharSequence text) {
      if (keep) {
        kept.append(text);
      } else {
        digest.update(text.toString().getBytes(StandardCharsets.UTF_8));
      }
    }

    String text() {
      return kept.toString();
    }

    String digest() {
      return HexFormat.of().formatHex(digest.digest());
    }
  }

  private static List<Path> cases() throws IOException {
    try (Stream<Path> listing = Files.list(FIXTURES)) {
      return listing.filter(Files::isDirectory).filter(d -> !d.equals(INPUTS)).sorted().toList();
    }
  }

  private static Optional<Request> request(Path directory) throws IOException {
    Path file = directory.resolve("request.json");
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    var root =
        (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(file))).value();
    if (!(root.members().get("method") instanceof JsonString(String method))
        || !method.equals("ae/scene/tiles")
        || !(root.members().get("params") instanceof JsonObject params)
        || !(params.members().get("layers") instanceof JsonArray layers)
        || !(params.members().get("region") instanceof JsonObject region)
        || !(params.members().get("detail") instanceof JsonInteger(long detail))
        || !(params.members().get("snapshot") instanceof JsonString(String snapshot))) {
      return Optional.empty();
    }
    Optional<String> assets =
        params.members().get("assets") instanceof JsonString(String path)
            ? Optional.of(path)
            : Optional.empty();
    var words = new ArrayList<String>();
    for (JsonValue layer : layers.elements()) {
      if (layer instanceof JsonString(String word)) {
        words.add(word);
      }
    }
    var tiles =
        new Tiles(
            tile(region, "min", 0),
            tile(region, "min", 2),
            tile(region, "max", 0),
            tile(region, "max", 2));
    return Optional.of(
        new Request(assets, (int) detail, words, tiles, snapshot, refusal(directory)));
  }

  /// The tile coordinate of a corner of a region on an axis.
  private static long tile(JsonObject region, String corner, int axis) {
    var numbers = (JsonArray) region.members().get(corner);
    return Math.floorDiv(((JsonInteger) numbers.elements().get(axis)).value(), COLUMNS);
  }

  /// The cause of the case's refusal, when it expects one.
  private static Optional<String> refusal(Path directory) throws IOException {
    Path file = directory.resolve("expected").resolve("error.json");
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    String text = Files.readString(file, StandardCharsets.UTF_8);
    int at = text.indexOf("\"cause\":\"");
    return at < 0
        ? Optional.of("")
        : Optional.of(text.substring(at + 9, text.indexOf('"', at + 9)));
  }

  private static Optional<byte[]> expectedBytes(Path directory, String name) throws IOException {
    for (Path file :
        List.of(
            directory.resolve("expected").resolve(TILES + name), directory.resolve(TILES + name))) {
      if (Files.exists(file)) {
        return Optional.of(Files.readAllBytes(file));
      }
    }
    return Optional.empty();
  }

  /// The digests of the files `expected/files.txt` lists, by path.
  private static Map<String, String> listedDigests(Path directory) throws IOException {
    Path file = directory.resolve("expected").resolve("files.txt");
    var digests = new LinkedHashMap<String, String>();
    if (Files.exists(file)) {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        int space = line.indexOf(' ');
        digests.put(line.substring(0, space), line.substring(space + 1));
      }
    }
    return digests;
  }

  private static AssetArchive archive(Request request) throws Exception {
    if (request.assets().isEmpty()) {
      return new AssetArchive(Fingerprint.of(new byte[0]).text(), Map.of());
    }
    String path = request.assets().get();
    var opened = AssetArchive.open(path, INPUTS.resolve(path));
    return ((Outcome.Done<AssetArchive>) opened).value();
  }

  /// The one stored snapshot of the fixtures whose name starts with the selector.
  private static FixtureSnapshot snapshot(String selector) throws IOException {
    List<Path> named;
    try (Stream<Path> listing = Files.list(INPUTS.resolve("snapshots"))) {
      named = listing.filter(file -> file.getFileName().toString().startsWith(selector)).toList();
    }

    assertEquals(1, named.size(), "the stored snapshots the selector " + selector + " names");
    return new FixtureSnapshot(Files.readAllBytes(named.getFirst()));
  }
}
