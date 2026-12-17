package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.imageio.ImageIO;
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
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.command.ImageKind;
import org.assemblyengine.engine.command.RenderOutcome;
import org.assemblyengine.engine.command.RenderRequest;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.editor.RetainedCompile;
import org.assemblyengine.engine.editor.SceneReply;
import org.assemblyengine.engine.render.BiomeObservations;
import org.assemblyengine.engine.render.scene.DesignFacts;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;

/// Runs the cases of `engine/conformance/fixtures/biome-colors`, as the fixtures' README lays them
/// out, through the engine. A `cell` case is a chunk of a stored snapshot that the snapshot view
/// answers biome by biome. A `color` case lays the registry's biomes and the archive's colormaps,
/// as PNG images of the sizes and pixels the case gives, under a model that colors every face with
/// a `tintindex`, and holds the tint of each face the scene tile drawings give to the case's color.
/// A `request` case is an `ae/scene/tiles` request on a site of real stored files whose digests
/// stand in for the case's, with the selectors changed to match, and a `source` case is a render or
/// a tile request that must color a floor of biomes from the one registry dump the case names.
class BiomeColorsConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "biome-colors");
  private static final Path RENDERS =
      Path.of(System.getProperty("assembly.fixtureRoot"), "renders", "inputs");
  private static final Path SCENE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "scene-tiles", "inputs");
  private static final Pattern ROW = Pattern.compile("^\\| `([a-z0-9-]+)` \\| `([a-z]+)` \\|.*");
  private static final String GRASS_MAP = "assets/minecraft/textures/colormap/grass.png";
  private static final String FOLIAGE_MAP = "assets/minecraft/textures/colormap/foliage.png";
  private static final String PLAIN_GRASS = "91BD59";

  @TempDir Path work;

  @TestFactory
  Stream<DynamicTest> everyCaseIsAnsweredAsItsFixtureSays() throws IOException {
    var cases = new TreeMap<String, String>();
    for (String line : Files.readAllLines(FIXTURES.resolve("README.md"))) {
      Matcher row = ROW.matcher(line);
      if (row.matches() && !Set.of("cell", "color", "request", "source").contains(row.group(1))) {
        cases.put(row.group(1), row.group(2));
      }
    }
    assertTrue(cases.size() >= 42, "the cases found: " + cases.size());

    return cases.entrySet().stream()
        .map(found ->
            dynamicTest(
                found.getKey(),
                () -> {
                  Path directory = FIXTURES.resolve(found.getKey());
                  switch (found.getValue()) {
                    case "cell" -> cell(directory);
                    case "color" -> color(directory);
                    case "request" -> request(directory);
                    default -> source(directory);
                  }
                }));
  }

  // ---- cell

  // The plan marker identifies a position in the fixture, and this lookup checks its stored biome.
  // Plan rendering with the stored biome is checked by
  // plannedGrassUsesSnapshotBiomeInAfterAndChangeRenders.

  private static void cell(Path directory) throws IOException {
    JsonObject chunk = object(directory.resolve("chunk.json"));
    for (String line : Files.readAllLines(directory.resolve("cells.txt"))) {
      String[] part = parts(line, " ");
      int at = part[0].equals("plan") ? 1 : 0;
      assertEquals(
          part[at + 3].equals("-") ? Optional.empty() : Optional.of(part[at + 3]),
          BiomeObservations.biomeAt(
              chunk,
              Long.parseLong(part[at]),
              Long.parseLong(part[at + 1]),
              Long.parseLong(part[at + 2])),
          directory.getFileName() + ": " + line);
    }
  }

  // ---- color

  private static void color(Path directory) throws IOException {
    Map<String, byte[]> archive = colormaps(directory.resolve("colormaps.json"));
    JsonValue entries = new JsonObject(Map.of());
    if (Files.exists(directory.resolve("biomes.json"))) {
      var root = new LinkedHashMap<String, JsonValue>();
      root.put("biomes", value(directory.resolve("biomes.json")));
      entries = new JsonObject(root);
    }

    for (String line : Files.readAllLines(directory.resolve("faces.txt"))) {
      String[] part = parts(line, " ");
      String[] biomes = parts(part[0], "/");
      String own = biomes[0];
      String lower = biomes[biomes.length - 1];
      int tintindex = Integer.parseInt(part[2]);
      // A tile has no face of water or of a bubble column, only the quads of the liquid they hold,
      // whose water color no `tintindex` decides, so there is no face to have no color.
      boolean liquidOnly =
          part[1].equals("minecraft:water") || part[1].equals("minecraft:bubble_column");
      if (liquidOnly && tintindex == -1) {
        continue;
      }

      var files = new TreeMap<>(archive);
      files.putAll(tintedModels(tintindex, blocks(directory)));
      var observed =
          BiomeObservations.tint((JsonObject) entries, archive, files, part[1], own, lower);
      assertTrue(observed.quads(), line);
      int tint = observed.tint();

      assertEquals(
          part[3].equals("none") ? "none" : part[3],
          tint < 0 ? "none" : String.format("%06X", tint),
          directory.getFileName() + ": " + line);
    }
  }

  /// The blocks the faces of a case name.
  private static Set<String> blocks(Path directory) {
    try {
      var blocks = new TreeSet<String>();
      for (String line : Files.readAllLines(directory.resolve("faces.txt"))) {
        String block = parts(line, " ")[1];
        blocks.add(block.contains("[") ? block.substring(0, block.indexOf('[')) : block);
      }
      return blocks;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /// A blockstate for every block, each selecting one model whose six faces have this `tintindex`,
  /// and the one texture the model names.
  private static Map<String, byte[]> tintedModels(int tintindex, Set<String> blocks) {
    var files = new TreeMap<String, byte[]>();
    String face =
        tintindex == -1
            ? "{\"texture\":\"#t\"}"
            : "{\"texture\":\"#t\",\"tintindex\":" + tintindex + "}";
    String faces =
        String.join(
            ",",
            Stream.of("down", "up", "north", "south", "west", "east")
                .map(side -> "\"" + side + "\":" + face)
                .toList());
    files.put(
        "assets/fixture/models/block/tinted.json",
        ("{\"textures\":{\"t\":\"fixture:block/t\"},\"elements\":[{\"from\":[0,0,0],\"to\":[16,16,16],\"faces\":{"
                + faces
                + "}}]}")
            .getBytes(StandardCharsets.UTF_8));
    files.put("assets/fixture/textures/block/t.png", png(1, 1, new int[] {0xFFFFFFFF}));
    for (String block : blocks) {
      String[] id = parts(block, ":");
      files.put(
          "assets/" + id[0] + "/blockstates/" + id[1] + ".json",
          "{\"variants\":{\"\":{\"model\":\"fixture:block/tinted\"}}}"
              .getBytes(StandardCharsets.UTF_8));
    }
    return files;
  }

  /// The archive entries of the two colormaps a case gives, as PNG images of the size and the
  /// pixels it states, or bytes that are no PNG.
  private static Map<String, byte[]> colormaps(Path file) throws IOException {
    var entries = new TreeMap<String, byte[]>();
    if (!Files.exists(file)) {
      return entries;
    }

    JsonObject maps = object(file);
    for (Map.Entry<String, String> map :
        Map.of("grass", GRASS_MAP, "foliage", FOLIAGE_MAP).entrySet()) {
      if (!(maps.members().get(map.getKey()) instanceof JsonObject given)) {
        continue;
      }
      if (given.members().get("not_png") == JsonBoolean.TRUE) {
        entries.put(map.getValue(), "not a png".getBytes(StandardCharsets.UTF_8));
        continue;
      }

      int width = (int) integer(given.members().get("width"));
      int height = (int) integer(given.members().get("height"));
      int[] pixels = new int[width * height];
      java.util.Arrays.fill(pixels, argb(string(given, "fill")));
      for (JsonValue pixel : array(given, "pixels")) {
        List<JsonValue> at = ((JsonArray) pixel).elements();
        pixels[(int) integer(at.get(1)) * width + (int) integer(at.get(0))] =
            argb(((JsonString) at.get(2)).value());
      }
      entries.put(map.getValue(), png(width, height, pixels));
    }
    return entries;
  }

  /// A color of six hexadecimal digits, opaque, or of eight with the alpha first.
  private static int argb(String hex) {
    return hex.length() == 6
        ? 0xFF000000 | Integer.parseInt(hex, 16)
        : (int) Long.parseLong(hex, 16);
  }

  /// A PNG of 8-bit RGBA pixels, row by row from the top as `0xAARRGGBB`.
  private static byte[] png(int width, int height, int[] argb) {
    var raw = new ByteArrayOutputStream();
    for (int y = 0; y < height; y++) {
      raw.write(0);
      for (int x = 0; x < width; x++) {
        int pixel = argb[y * width + x];
        raw.write(pixel >> 16);
        raw.write(pixel >> 8);
        raw.write(pixel);
        raw.write(pixel >>> 24);
      }
    }
    var compressed = new ByteArrayOutputStream();
    try (var deflater = new Deflater()) {
      deflater.setInput(raw.toByteArray());
      deflater.finish();
      byte[] buffer = new byte[8192];
      while (!deflater.finished()) {
        compressed.write(buffer, 0, deflater.deflate(buffer));
      }
    }

    var out = new ByteArrayOutputStream();
    out.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
    var header = new ByteArrayOutputStream();
    header.writeBytes(be(width));
    header.writeBytes(be(height));
    header.writeBytes(new byte[] {8, 6, 0, 0, 0});
    chunk(out, "IHDR", header.toByteArray());
    chunk(out, "IDAT", compressed.toByteArray());
    chunk(out, "IEND", new byte[0]);
    return out.toByteArray();
  }

  private static void chunk(ByteArrayOutputStream out, String type, byte[] data) {
    out.writeBytes(be(data.length));
    byte[] name = type.getBytes(StandardCharsets.US_ASCII);
    out.writeBytes(name);
    out.writeBytes(data);
    var crc = new CRC32();
    crc.update(name);
    crc.update(data);
    out.writeBytes(be((int) crc.getValue()));
  }

  private static byte[] be(int value) {
    return new byte[] {
      (byte) (value >> 24), (byte) (value >> 16), (byte) (value >> 8), (byte) value
    };
  }

  // ---- request

  /// Pairs a fixture's stand-in digest with the name of the file installed in the site.
  private record StoredDigest(String standIn, String name) {}

  /// A registry fixture can require a file that the stored-dump reader refuses.
  private record RegistryInput(String digest, String refusal) {}

  /// The site's actual request and the bindings used to check the returned tile keys.
  private record SceneRequest(
      Path root,
      JsonObject params,
      RetainedCompile retained,
      List<StoredDigest> snapshots,
      List<StoredDigest> registry) {}

  private void request(Path directory) throws Exception {
    JsonObject given = object(directory.resolve("case.json"));
    var original = ((JsonObject) given.members().get("params")).members();
    String expected = string(given, "expected");
    Path root = Files.createDirectories(work.resolve(directory.getFileName().toString()));
    SceneRequest request = prepareRequest(root, (JsonObject) given.members().get("site"), original);
    SceneReply reply = new Engine(root).sceneTiles(request.params(), request.retained());

    String[] words = Pattern.compile(" ").split(expected, 3);
    String where = directory.getFileName() + ": " + expected;
    switch (words[0]) {
      case "invalid-params" -> {
        var refused = assertInstanceOf(SceneReply.Refused.class, reply, where);
        assertEquals(
            "{\"code\":-32602,\"message\":\"Invalid params\"}", canonical(refused.error()), where);
      }
      case "AE8003", "AE7003" -> {
        var refused = assertInstanceOf(SceneReply.Refused.class, reply, where);
        var finding = finding(refused.error());
        assertEquals(words[0], string(finding, "code"), where);
        assertEquals(words[1], string(finding, "cause"), where);
        String wanted = words[2];
        // A finding names the request's translated selector. Registry takes precedence if both
        // selectors in the fixture have the same text.
        if (original.get("registry") instanceof JsonString(String asked) && wanted.equals(asked)) {
          wanted = string(request.params(), "registry");
        } else if (original.get("snapshot") instanceof JsonString(String asked)
            && wanted.equals(asked)) {
          wanted = string(request.params(), "snapshot");
        }
        assertEquals(wanted, string(finding, "name"), where);
      }
      default -> {
        var result = assertInstanceOf(SceneReply.Result.class, reply, where);
        keys(directory, expected, (JsonObject) result.value(), request);
      }
    }
  }

  private static SceneRequest prepareRequest(
      Path root, JsonObject site, Map<String, JsonValue> original) throws IOException {
    for (JsonValue archive : array(site, "archives")) {
      Files.copy(SCENE.resolve("assets.zip"), root.resolve(((JsonString) archive).value()));
    }
    List<StoredDigest> snapshots = storeSnapshots(root, array(site, "snapshots"));
    List<RegistryInput> dumps =
        array(site, "registry").stream()
            .map(file -> {
              var dump = (JsonObject) file;
              String refusal =
                  dump.members().get("refused") instanceof JsonString(String cause) ? cause : "";
              return new RegistryInput(string(dump, "digest"), refusal);
            })
            .toList();
    List<StoredDigest> registry = storeRegistry(root, dumps);

    var params = new LinkedHashMap<>(original);
    params.put("snapshot", remap((JsonString) params.get("snapshot"), snapshots));
    if (params.get("registry") instanceof JsonString selector) {
      params.put("registry", remap(selector, registry));
    }
    RetainedCompile retained =
        params.get("compile") instanceof JsonString(String identity)
            ? DesignFacts.read(
                List.of("compile " + identity, "element road", "cell 1 1 1 road minecraft:stone"))
            : RetainedCompile.NONE;
    return new SceneRequest(root, new JsonObject(params), retained, snapshots, registry);
  }

  /// The fixture's snapshot declarations bind to the first stored snapshots in name order.
  private static List<StoredDigest> storeSnapshots(Path root, List<JsonValue> declared)
      throws IOException {
    List<Path> realSnapshots;
    try (Stream<Path> list = Files.list(SCENE.resolve("snapshots"))) {
      realSnapshots = list.sorted().toList();
    }
    Path snapshots = Files.createDirectories(root.resolve(".ae/snapshots"));
    var bindings = new ArrayList<StoredDigest>();
    for (int i = 0; i < declared.size(); i++) {
      Path source = realSnapshots.get(i);
      Files.copy(source, snapshots.resolve(source.getFileName()));
      bindings.add(new StoredDigest(string((JsonObject) declared.get(i), "digest"), stem(source)));
    }
    return List.copyOf(bindings);
  }

  /// Holds the key of every tile of a result to the registry the case expects for its layer: the
  /// key of a world tile is the fingerprint of its members with the fingerprint of the chosen dump,
  /// and that of a design tile is the key it has when the request names no dump at all.
  private static void keys(Path directory, String expected, JsonObject result, SceneRequest request)
      throws IOException, InterruptedException {
    var wanted = new LinkedHashMap<String, String>();
    for (String word : parts(expected.substring("ok".length()).strip(), " ")) {
      wanted.put(word.substring(0, word.indexOf('=')), word.substring(word.indexOf('=') + 1));
    }

    var withoutDump = new LinkedHashMap<>(request.params().members());
    withoutDump.put("registry", JsonNull.NULL);
    var plain =
        (JsonObject)
            ((SceneReply.Result)
                    new Engine(request.root())
                        .sceneTiles(new JsonObject(withoutDump), request.retained()))
                .value();

    List<JsonValue> tiles = ((JsonArray) result.members().get("tiles")).elements();
    List<JsonValue> plainTiles = ((JsonArray) plain.members().get("tiles")).elements();
    assertEquals(plainTiles.size(), tiles.size());
    int world = 0;
    for (int i = 0; i < tiles.size(); i++) {
      var tile = ((JsonObject) tiles.get(i)).members();
      String layer = ((JsonString) tile.get("layer")).value();
      String key = ((JsonString) tile.get("key")).value();
      String value = wanted.get(layer);
      String where = directory.getFileName() + " " + layer;
      if (layer.equals("design")) {
        assertEquals("null", value, where);
        assertEquals(((JsonObject) plainTiles.get(i)).members().get("key"), tile.get("key"), where);
        continue;
      }

      world++;
      var members = new LinkedHashMap<String, JsonValue>();
      members.put("assets", result.members().get("assets"));
      members.put("cells", JsonNull.NULL);
      members.put("detail", request.params().members().get("detail"));
      members.put("format", new JsonInteger(3));
      members.put("layer", new JsonString("world"));
      members.put(
          "registry",
          value.equals("null")
              ? JsonNull.NULL
              : storedRegistryDigest(value, request.registry(), where));
      members.put("snapshot", new JsonString("sha256:" + request.snapshots().getFirst().name()));
      members.put("tx", tile.get("tx"));
      members.put("tz", tile.get("tz"));
      assertEquals(Fingerprint.of(new JsonObject(members)).text(), key, where);
    }
    assertTrue(world > 0 || !wanted.containsKey("world"), directory.getFileName().toString());
  }

  private static JsonString storedRegistryDigest(
      String fingerprint, List<StoredDigest> registry, String where) {
    String standIn = fingerprint.substring("sha256:".length());
    return registry.stream()
        .filter(dump -> dump.standIn().equals(standIn))
        .findFirst()
        .map(dump -> new JsonString("sha256:" + dump.name()))
        .orElseThrow(() -> new AssertionError(where + ": no registry fixture for " + fingerprint));
  }

  /// The finding of a refusal, as the object of the error's `data`.
  private static JsonObject finding(JsonValue error) {
    JsonObject data = (JsonObject) ((JsonObject) error).members().get("data");
    return (JsonObject) data.members().get("finding");
  }

  /// A selector in the case's terms, changed to the real digests: one that is a prefix of a
  /// stand-in digest, with or without `sha256:`, becomes the same length of the real one, and any
  /// other stays as it is.
  private static JsonString remap(JsonString selector, List<StoredDigest> bindings) {
    String text = selector.value();
    String digits = text.startsWith("sha256:") ? text.substring("sha256:".length()) : text;
    if (!digits.matches("[0-9a-f]+")) {
      return selector;
    }
    for (StoredDigest binding : bindings) {
      if (binding.standIn().startsWith(digits)) {
        return new JsonString(
            text.substring(0, text.length() - digits.length())
                + binding.name().substring(0, digits.length()));
      }
    }
    return selector;
  }

  /// Stores the case's registry dumps: each as a variant of one valid dump, under its own digest,
  /// so that two stand-ins that share a prefix of three digits are two dumps that do, and one a
  /// reader refuses for its name or its form under the stand-in's name. Returns the digest each is
  /// selected by.
  private static List<StoredDigest> storeRegistry(Path root, List<RegistryInput> inputs)
      throws IOException {
    Path directory = Files.createDirectories(root.resolve(".ae/registry"));
    var bindings = new ArrayList<StoredDigest>();
    for (int i = 0; i < inputs.size(); i++) {
      RegistryInput input = inputs.get(i);
      String refused = input.refusal();
      if (!refused.isEmpty()) {
        switch (refused) {
          case "misnamed" -> {
            Files.write(directory.resolve(input.digest() + ".json"), variant(1_000_000 + i));
            bindings.add(new StoredDigest(input.digest(), input.digest()));
          }
          case "not_canonical" -> {
            byte[] bytes =
                (new String(variant(1_000_000 + i), StandardCharsets.UTF_8) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            String digest = Fingerprint.of(bytes).digits();
            Files.write(directory.resolve(digest + ".json"), bytes);
            bindings.add(new StoredDigest(input.digest(), digest));
          }
          case "invalid_members" -> {
            byte[] bytes = CanonicalJson.write(new JsonObject(Map.of()));
            String digest = Fingerprint.of(bytes).digits();
            Files.write(directory.resolve(digest + ".json"), bytes);
            bindings.add(new StoredDigest(input.digest(), digest));
          }
          default -> throw new AssertionError("a dump refused as " + refused + " has no real file");
        }
        continue;
      }

      // The first variant whose digest shares as many leading digits, up to three, with each dump
      // before it as the stand-in does, and no more than that with any other.
      for (int n = 0; ; n++) {
        byte[] bytes = variant(i * 100_000 + n);
        String digest = Fingerprint.of(bytes).digits();
        if (fits(digest, i, inputs, bindings)) {
          Files.write(directory.resolve(digest + ".json"), bytes);
          bindings.add(new StoredDigest(input.digest(), digest));
          break;
        }
      }
    }
    return List.copyOf(bindings);
  }

  private static boolean fits(
      String digest, int index, List<RegistryInput> inputs, List<StoredDigest> bindings) {
    if (digest.startsWith("0000") || digest.startsWith("ffff")) {
      return false;
    }
    for (int before = 0; before < index; before++) {
      if (!inputs.get(before).refusal().isEmpty()) {
        continue;
      }
      StoredDigest prior = bindings.get(before);
      int wanted = Math.min(common(prior.standIn(), inputs.get(index).digest()), 3);
      int has = common(prior.name(), digest);
      if (wanted == 3 ? has != 3 : has >= 3) {
        return false;
      }
    }
    return true;
  }

  private static int common(String a, String b) {
    int n = 0;
    while (n < a.length() && n < b.length() && a.charAt(n) == b.charAt(n)) {
      n++;
    }
    return n;
  }

  /// A valid registry dump that differs from the others by its game version.
  private static byte[] variant(int n) throws IOException {
    byte[] base;
    try (Stream<Path> list = Files.list(RENDERS.resolve("colors/.ae/registry"))) {
      base = Files.readAllBytes(list.findFirst().orElseThrow());
    }
    var root = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(base)).value();
    var members = new LinkedHashMap<>(root.members());
    members.put("game", new JsonString("1.20.1+" + n));
    return CanonicalJson.write(new JsonObject(members));
  }

  // ---- source

  @Test
  void plannedGrassUsesSnapshotBiomeInAfterAndChangeRenders() throws Exception {
    Path root = Files.createDirectories(work.resolve("planned-grass"));
    copy(RENDERS.resolve("biomes"), root);
    Path design = root.resolve("floor.ae");
    Files.writeString(
        design, Files.readString(design).replace("minecraft:stone", "minecraft:grass_block"));
    Path snapshots = root.resolve(".ae/snapshots");
    Path snapshot;
    try (Stream<Path> list = Files.list(snapshots)) {
      snapshot = list.findFirst().orElseThrow();
    }
    byte[] stone =
        Files.readString(snapshot)
            .replace("minecraft:grass_block", "minecraft:stone")
            .getBytes(StandardCharsets.UTF_8);
    Files.delete(snapshot);
    String snapshotDigest = Fingerprint.of(stone).digits();
    Files.write(snapshots.resolve(snapshotDigest + ".json"), stone);
    Path registry;
    try (Stream<Path> list = Files.list(root.resolve(".ae/registry"))) {
      registry = list.findFirst().orElseThrow();
    }
    assertInstanceOf(
        Outcome.Done.class,
        new Engine(root).plan(new DigestPrefix(snapshotDigest), new DigestPrefix(stem(registry))));
    String plan;
    try (Stream<Path> list = Files.list(root.resolve(".ae/plans"))) {
      plan =
          list.filter(path -> !path.getFileName().toString().equals("p-2f4524f0202a1843"))
              .findFirst()
              .orElseThrow()
              .getFileName()
              .toString();
    }
    Files.write(root.resolve("assets.zip"), biomesArchive(true));
    for (ImageKind kind : List.of(ImageKind.AFTER, ImageKind.CHANGE)) {
      var rendered =
          assertInstanceOf(
              RenderOutcome.Rendered.class,
              new Engine(root).render(new RenderRequest(plan, "assets.zip", "top", kind)));
      BufferedImage image = ImageIO.read(root.resolve(rendered.path()).toFile());
      var pixels = new TreeSet<Integer>();
      for (int y = 0; y < image.getHeight(); y++) {
        for (int x = 0; x < image.getWidth(); x++) {
          pixels.add(image.getRGB(x, y) & 0xFFFFFF);
        }
      }
      // The desert selects BFB755; change overlays the write tint 33CC66 at 40 percent.
      assertTrue(
          pixels.contains(kind == ImageKind.AFTER ? 0xBFB755 : 0x87BF5B), kind + " " + pixels);
    }
  }

  /// The pixels of a colormap in the archive of a source case: the grass pixel each name selects.
  private static final Map<String, int[]> DUMPS =
      Map.of(
          "plan-dump",
          new int[] {9, 9},
          "request-dump",
          new int[] {10, 10},
          "newer-dump",
          new int[] {11, 11});

  private static final Map<String, String> DUMP_COLORS =
      Map.of("plan-dump", "BFB755", "request-dump", "2E8B57", "newer-dump", "7E5A3C");

  private void source(Path directory) throws Exception {
    JsonObject given = object(directory.resolve("case.json"));
    String consumer = string(given, "consumer");
    String expected = string(given, "expected");
    String where = directory.getFileName() + ": " + expected;

    String color = expected.equals("plains") ? PLAIN_GRASS : DUMP_COLORS.get(expected);
    if (consumer.equals("render")) {
      assertTrue(renderColors(given).contains(color), where);
      return;
    }

    Set<String> colors = tileColors(consumer, given);
    assertTrue(colors.contains(color), where + " " + colors);
    assertEquals(1, colors.size(), where + " " + colors);
  }

  /// The colors of the grass of the biomes floor that a render of the plan in the case draws, in
  /// the top view.
  private Set<String> renderColors(JsonObject given) throws Exception {
    Path root = Files.createDirectories(work.resolve("render-" + System.nanoTime()));
    copy(RENDERS.resolve("biomes"), root);
    String plan = "p-2f4524f0202a1843";
    Path archive = root.resolve("assets.zip");
    Files.write(archive, biomesArchive(true));

    if (given.members().get("plan_registry") instanceof JsonNull) {
      // A plan made against a dump with no biomes, over the same snapshot.
      Path registries = root.resolve(".ae/registry");
      try (Stream<Path> list = Files.list(registries)) {
        for (Path file : list.toList()) {
          Files.delete(file);
        }
      }
      Path plain;
      try (Stream<Path> list = Files.list(RENDERS.resolve("colors/.ae/registry"))) {
        plain = list.findFirst().orElseThrow();
      }
      Files.copy(plain, registries.resolve(plain.getFileName().toString()));
      Path snapshot;
      try (Stream<Path> list = Files.list(root.resolve(".ae/snapshots"))) {
        snapshot = list.findFirst().orElseThrow();
      }
      var planned =
          new Engine(root).plan(new DigestPrefix(stem(snapshot)), new DigestPrefix(stem(plain)));
      assertInstanceOf(Outcome.Done.class, planned);
      try (Stream<Path> list = Files.list(root.resolve(".ae/plans"))) {
        plan =
            list.filter(path -> !path.getFileName().toString().equals("p-2f4524f0202a1843"))
                .findFirst()
                .orElseThrow()
                .getFileName()
                .toString();
      }
    }

    RenderOutcome outcome =
        new Engine(root).render(new RenderRequest(plan, "assets.zip", "top", ImageKind.BEFORE));
    var rendered = assertInstanceOf(RenderOutcome.Rendered.class, outcome);
    BufferedImage image =
        ImageIO.read(new ByteArrayInputStream(Files.readAllBytes(root.resolve(rendered.path()))));
    var colors = new TreeSet<String>();
    for (int y = 0; y < image.getHeight(); y++) {
      for (int x = 0; x < image.getWidth(); x++) {
        colors.add(String.format("%06X", image.getRGB(x, y) & 0xFFFFFF));
      }
    }
    return colors;
  }

  private static String stem(Path file) {
    String name = file.getFileName().toString();
    return name.substring(0, name.length() - ".json".length());
  }

  /// The archive of the biomes site: a white grass block with a `tintindex`, and colormaps.
  private static byte[] biomesArchive(boolean withMaps) throws IOException {
    var files = new TreeMap<String, byte[]>(tintedModels(0, Set.of("minecraft:grass_block")));
    if (withMaps) {
      files.putAll(sourceMaps());
    }
    var out = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(out)) {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        var entry = new ZipEntry(file.getKey());
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(file.getValue());
        zip.closeEntry();
      }
    }
    return out.toByteArray();
  }

  /// The colormaps of the source cases: each dump's position holds its own color, and the others
  /// the dark forest's and the grove's.
  private static Map<String, byte[]> sourceMaps() {
    int[] pixels = new int[256 * 256];
    java.util.Arrays.fill(pixels, 0xFF808080);
    DUMPS.forEach((name, at) ->
        pixels[at[1] * 256 + at[0]] = 0xFF000000 | Integer.parseInt(DUMP_COLORS.get(name), 16));
    pixels[7 * 256 + 7] = 0xFFF0F0F0;
    pixels[71 * 256 + 50] = 0xFF5E8D3A;
    var entries = new TreeMap<String, byte[]>();
    entries.put(GRASS_MAP, png(256, 256, pixels));
    entries.put(FOLIAGE_MAP, png(256, 256, pixels));
    return entries;
  }

  /// The grass colors of the tile a world or design request over a floor of desert builds, when it
  /// names the registry dump the case names, or none.
  private Set<String> tileColors(String consumer, JsonObject given) throws Exception {
    Path root = Files.createDirectories(work.resolve("tile-" + System.nanoTime()));
    Files.write(root.resolve("assets.zip"), biomesArchive(true));
    Path snapshots = Files.createDirectories(root.resolve(".ae/snapshots"));
    byte[] snapshot = BiomeObservations.desertSnapshot();
    String snapshotDigest = Fingerprint.of(snapshot).digits();
    Files.write(snapshots.resolve(snapshotDigest + ".json"), snapshot);

    // The dumps by name: each reads the desert's colors at its own position of the colormaps.
    Path registries = Files.createDirectories(root.resolve(".ae/registry"));
    var digests = new TreeMap<String, String>();
    var names = new ArrayList<String>();
    for (String key : List.of("plan_registry", "request_registry")) {
      if (given.members().get(key) instanceof JsonString(String name)) {
        names.add(name);
      }
    }
    array(given, "site_registries").forEach(name -> names.add(((JsonString) name).value()));
    for (String name : names) {
      byte[] dump = desertDump(DUMPS.get(name));
      Files.write(registries.resolve(Fingerprint.of(dump).digits() + ".json"), dump);
      digests.put(name, Fingerprint.of(dump).digits());
    }

    boolean design = consumer.equals("design-tiles");
    var params = new LinkedHashMap<String, JsonValue>();
    params.put("assets", new JsonString("assets.zip"));
    params.put("compile", design ? new JsonString("a".repeat(64)) : JsonNull.NULL);
    params.put("detail", new JsonInteger(0));
    params.put("layers", new JsonArray(List.of(new JsonString(design ? "design" : "world"))));
    var box = new LinkedHashMap<String, JsonValue>();
    box.put(
        "max",
        new JsonArray(List.of(new JsonInteger(15), new JsonInteger(0), new JsonInteger(15))));
    box.put(
        "min", new JsonArray(List.of(new JsonInteger(0), new JsonInteger(0), new JsonInteger(0))));
    params.put("region", new JsonObject(box));
    JsonValue request = given.members().get("request_registry");
    params.put(
        "registry",
        request instanceof JsonString(String name)
            ? new JsonString(digests.get(name))
            : JsonNull.NULL);
    params.put("snapshot", new JsonString(snapshotDigest));

    RetainedCompile retained =
        design
            ? DesignFacts.read(
                List.of(
                    "compile " + "a".repeat(64),
                    "element road",
                    "cell 1 0 1 road minecraft:grass_block[snowy=false]"))
            : RetainedCompile.NONE;
    var result =
        assertInstanceOf(
            SceneReply.Result.class, new Engine(root).sceneTiles(new JsonObject(params), retained));
    var colors = new TreeSet<String>();
    for (JsonValue tile :
        ((JsonArray) ((JsonObject) result.value()).members().get("tiles")).elements()) {
      String path = ((JsonString) ((JsonObject) tile).members().get("path")).value();
      var file =
          (JsonObject)
              ((ReadResult.Accepted) CanonicalJson.read(Files.readAllBytes(root.resolve(path))))
                  .value();
      var quads = (JsonObject) file.members().get("quads");
      for (JsonValue tint : ((JsonArray) quads.members().get("tints")).elements()) {
        long value = ((JsonInteger) tint).value();
        if (value >= 0) {
          colors.add(String.format("%06X", value));
        }
      }
    }
    return colors;
  }

  /// A registry dump whose desert reads the colormaps at a position.
  private static byte[] desertDump(int[] at) throws IOException {
    byte[] base;
    try (Stream<Path> list = Files.list(RENDERS.resolve("colors/.ae/registry"))) {
      base = Files.readAllBytes(list.findFirst().orElseThrow());
    }
    var root = (JsonObject) ((ReadResult.Accepted) CanonicalJson.read(base)).value();
    var members = new LinkedHashMap<>(root.members());
    var colormap = new LinkedHashMap<String, JsonValue>();
    colormap.put("x", new JsonInteger(at[0]));
    colormap.put("y", new JsonInteger(at[1]));
    var desert = new LinkedHashMap<String, JsonValue>();
    desert.put("colormap", new JsonObject(colormap));
    desert.put("grass_modifier", new JsonString("none"));
    desert.put("water_color", new JsonInteger(4159204));
    var biomes = new LinkedHashMap<String, JsonValue>();
    biomes.put("minecraft:desert", new JsonObject(desert));
    members.put("biomes", new JsonObject(biomes));
    return CanonicalJson.write(new JsonObject(members));
  }

  // ---- files

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> walk = Files.walk(from)) {
      for (Path path : walk.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target);
        }
      }
    }
  }

  /// The parts of a text between occurrences of a separator, empty parts among them.
  private static String[] parts(String text, String separator) {
    return Pattern.compile(Pattern.quote(separator)).split(text, -1);
  }

  private static JsonObject object(Path file) throws IOException {
    return (JsonObject) value(file);
  }

  private static JsonValue value(Path file) throws IOException {
    return ((ReadResult.Accepted) CanonicalJson.readValue(Files.readAllBytes(file))).value();
  }

  private static List<JsonValue> array(JsonObject object, String name) {
    return ((JsonArray) object.members().get(name)).elements();
  }

  private static String string(JsonObject object, String name) {
    return ((JsonString) object.members().get(name)).value();
  }

  private static long integer(JsonValue value) {
    return ((JsonInteger) value).value();
  }

  private static String canonical(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }
}
