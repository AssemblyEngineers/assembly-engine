package org.assemblyengine.build.vanilla;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.build.findings.Finding;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/// The generator and the gate of the vanilla 1.20.1 block pack. The pack's source is
/// `engine/packs/vanilla-1.20.1/source.txt`, a list of block ids with their kind, and the game's
/// registry dump kept beside it. Its jar is a pure function of those two files: each listed block
/// gets the family of its kind, and each block of the dump with a property `snowy` gets a family
/// that only masks it. The tool writes the jar, and the check fails when the checked-in jar differs
/// from what the tool writes, or when the source disagrees with the dump.
public final class VanillaPack {
  public static final String DIRECTORY = "engine/packs/vanilla-1.20.1";
  static final String SOURCE = DIRECTORY + "/source.txt";
  static final String REGISTRY = DIRECTORY + "/registry-1.20.1.json";
  static final String JAR = DIRECTORY + "/vanilla-1.20.1.jar";

  static final String COMPONENT_ID = "vanilla_1_20_1";
  private static final String ENTRY_CLASS = "vanilla.v1_20_1.Entry";
  // The engine's API level, which a component is built against. A test in the engine holds the
  // checked-in jar to exactly that level, so any move of the engine's level fails the build until
  // this value and the jar follow.
  private static final String API_LEVEL = "0.5.29";
  private static final Pattern BLOCK_ID = Pattern.compile("minecraft:[a-z0-9_]+");
  private static final List<String> SIDES = List.of("east", "north", "south", "west");
  private static final Set<String> BOOLEANS = Set.of("false", "true");
  // A block with this property gets a family for its mask alone, whatever else its dump entry says.
  private static final String SNOWY = "snowy";
  private static final ObjectMapper JSON = new ObjectMapper();

  /// The kinds of block the source lists. A connection kind fixes a block's properties in the
  /// game's registry, the properties its mask lists, the values of the rules that predict its
  /// sides, and the kinds of block the game connects it to. A physics kind fixes the `physics` its
  /// family declares and the properties its mask lists, and, for a leaf and a log, its properties
  /// in the registry. A falling block and a block that raises a post may have any properties, so
  /// the dump checks only that it exists.
  enum Kind {
    BARS("bars", "true", "false", fenceProperties()),
    FALLS("falls", "", "", Map.of()),
    GATE("gate", "", "", gateProperties()),
    LEAF("leaf", "", "", leafProperties()),
    LOG("log", "", "", Map.of("axis", Set.of("x", "y", "z"))),
    NETHER_FENCE("nether_fence", "true", "false", fenceProperties()),
    RAISES_POST("raises_post", "", "", Map.of()),
    STAIRS("stairs", "", "", stairProperties()),
    WALL("wall", "low", "none", wallProperties()),
    WOODEN_FENCE("wooden_fence", "true", "false", fenceProperties());

    private final String word;
    private final String connected;
    private final String unconnected;
    private final Map<String, Set<String>> properties;

    Kind(String word, String connected, String unconnected, Map<String, Set<String>> properties) {
      this.word = word;
      this.connected = connected;
      this.unconnected = unconnected;
      this.properties = properties;
    }

    // The kinds of block the game connects a block of this kind to, besides a neighbor with a
    // sturdy face toward the block.
    private Set<Kind> neighborKinds() {
      return switch (this) {
        case WOODEN_FENCE -> Set.of(WOODEN_FENCE, GATE);
        case NETHER_FENCE -> Set.of(NETHER_FENCE, GATE);
        case BARS -> Set.of(BARS, WALL);
        case WALL -> Set.of(WALL, BARS, GATE);
        case GATE, FALLS, LEAF, LOG, RAISES_POST, STAIRS -> Set.of();
      };
    }

    // The properties the game works out again from a block's neighbors, which its mask lists.
    // A fence gate's `in_wall` follows the walls beside it, which the game sets in its own shape
    // update, a leaf's `distance` follows the logs and leaves around it, and a stair's `shape`
    // follows the stairs beside it. A wall's sides stay masked, since the dump cannot tell every
    // block above that makes one `tall`, and its `up` is planned by the post rule and compared.
    private List<String> mask() {
      return switch (this) {
        case BARS, NETHER_FENCE, WALL, WOODEN_FENCE -> SIDES;
        case GATE -> List.of("in_wall");
        case LEAF -> List.of("distance");
        case STAIRS -> List.of("shape");
        case FALLS, LOG, RAISES_POST -> List.of();
      };
    }

    // The `physics` of a family of this kind, as canonical JSON, or empty for a kind of none.
    private Optional<String> physics() {
      return switch (this) {
        case FALLS -> Optional.of("{\"role\":\"falls\"}");
        case LEAF -> Optional.of("{\"kept\":{\"persistent\":\"true\"},\"role\":\"leaf\"}");
        case LOG -> Optional.of("{\"role\":\"log\"}");
        case BARS, GATE, NETHER_FENCE, RAISES_POST, STAIRS, WALL, WOODEN_FENCE -> Optional.empty();
      };
    }

    // Whether a family of this kind has a connection rule for each side: not a gate, which follows
    // no neighbor by a rule, and not a kind of physics or one that raises a post.
    private boolean connects() {
      return switch (this) {
        case BARS, NETHER_FENCE, WALL, WOODEN_FENCE -> true;
        case FALLS, GATE, LEAF, LOG, RAISES_POST, STAIRS -> false;
      };
    }

    // Whether a block of this kind covers the middle of the post of a wall under it: one of the
    // game's wall post override tag, and bars, panes and fences, whose own posts stand there.
    private boolean raisesPost() {
      return switch (this) {
        case BARS, NETHER_FENCE, RAISES_POST, WOODEN_FENCE -> true;
        case FALLS, GATE, LEAF, LOG, STAIRS, WALL -> false;
      };
    }

    // Whether a listed block of this kind has to have exactly the kind's properties and values in
    // the dump: not for a falling block or one that raises a post, whose blocks have several
    // shapes.
    private boolean shaped() {
      return this != FALLS && this != RAISES_POST;
    }

    // Whether each block of the dump with this kind's properties and values has to be listed: not
    // for a log, since many blocks that are no log have `axis`, nor a falling block or one that
    // raises a post.
    private boolean complete() {
      return this != FALLS && this != LOG && this != RAISES_POST;
    }
  }

  /// One line of the source: a block id and its kind.
  record Block(Kind kind, String id, int line) {}

  /// The source read, and the findings it gave.
  record Source(List<Block> blocks, List<Finding> findings) {}

  /// A block of the registry dump, with the values of each of its properties.
  private record Dumped(Map<String, Set<String>> properties) {}

  private VanillaPack() {}

  private static Map<String, Set<String>> fenceProperties() {
    var properties = new TreeMap<String, Set<String>>();
    SIDES.forEach(side -> properties.put(side, BOOLEANS));
    properties.put("waterlogged", BOOLEANS);
    return properties;
  }

  private static Map<String, Set<String>> wallProperties() {
    var properties = new TreeMap<String, Set<String>>();
    SIDES.forEach(side -> properties.put(side, Set.of("low", "none", "tall")));
    properties.put("up", BOOLEANS);
    properties.put("waterlogged", BOOLEANS);
    return properties;
  }

  private static Map<String, Set<String>> leafProperties() {
    var properties = new TreeMap<String, Set<String>>();
    properties.put("distance", Set.of("1", "2", "3", "4", "5", "6", "7"));
    properties.put("persistent", BOOLEANS);
    properties.put("waterlogged", BOOLEANS);
    return properties;
  }

  private static Map<String, Set<String>> stairProperties() {
    var properties = new TreeMap<String, Set<String>>();
    properties.put("facing", Set.of("east", "north", "south", "west"));
    properties.put("half", Set.of("bottom", "top"));
    properties.put(
        "shape", Set.of("inner_left", "inner_right", "outer_left", "outer_right", "straight"));
    properties.put("waterlogged", BOOLEANS);
    return properties;
  }

  private static Map<String, Set<String>> gateProperties() {
    var properties = new TreeMap<String, Set<String>>();
    properties.put("facing", Set.of("east", "north", "south", "west"));
    properties.put("in_wall", BOOLEANS);
    properties.put("open", BOOLEANS);
    properties.put("powered", BOOLEANS);
    return properties;
  }

  /// Checks the checked-in jar and source against the generator and the registry dump, and returns
  /// a finding for each part that disagrees.
  static List<Finding> check(Path repository) throws IOException {
    var findings = new ArrayList<Finding>();
    Path sourceFile = repository.resolve(SOURCE);
    Path registryFile = repository.resolve(REGISTRY);
    Path jarFile = repository.resolve(JAR);

    for (String path : List.of(SOURCE, REGISTRY, JAR)) {
      if (!Files.isRegularFile(repository.resolve(path))) {
        findings.add(new Finding(path, 0, "is missing"));
      }
    }

    if (!findings.isEmpty()) {
      return List.copyOf(findings);
    }

    Source source = parse(Files.readString(sourceFile, StandardCharsets.UTF_8));
    byte[] dump = Files.readAllBytes(registryFile);
    findings.addAll(source.findings());
    findings.addAll(againstRegistry(source.blocks(), dump));

    if (findings.isEmpty()
        && !Arrays.equals(jar(source.blocks(), snowed(dump)), Files.readAllBytes(jarFile))) {
      findings.add(
          new Finding(
              JAR,
              0,
              "is not what the generator writes for "
                  + SOURCE
                  + "; run vanillaPackGenerate and commit the jar"));
    }

    return List.copyOf(findings);
  }

  /// Writes the jar for the checked-in source, or fails with the findings the source or the
  /// registry dump gives.
  static List<Finding> generate(Path repository) throws IOException {
    Source source = parse(Files.readString(repository.resolve(SOURCE), StandardCharsets.UTF_8));
    byte[] dump = Files.readAllBytes(repository.resolve(REGISTRY));
    var findings = new ArrayList<>(source.findings());
    findings.addAll(againstRegistry(source.blocks(), dump));

    if (findings.isEmpty()) {
      Files.write(repository.resolve(JAR), jar(source.blocks(), snowed(dump)));
    }

    return List.copyOf(findings);
  }

  /// Reads the source: one block per line as its kind, a space and its block id, in code point
  /// order of the kind and then the id. A line that starts with `#` and a blank line are comments.
  static Source parse(String text) {
    var findings = new ArrayList<Finding>();
    var blocks = new ArrayList<Block>();
    var seen = new TreeSet<String>();
    String[] lines = text.split("\n", -1);

    for (int i = 0; i < lines.length; i++) {
      String line = lines[i];
      int number = i + 1;
      if (line.isBlank() || line.startsWith("#")) {
        continue;
      }

      String[] words = line.split(" ", -1);
      Optional<Kind> kind = words.length == 2 ? kindOf(words[0]) : Optional.empty();
      if (kind.isEmpty() || !BLOCK_ID.matcher(words[1]).matches()) {
        findings.add(
            new Finding(
                SOURCE,
                number,
                "is not a kind of the vanilla pack, a space and a minecraft block id"));
        continue;
      }

      if (!seen.add(words[1])) {
        findings.add(new Finding(SOURCE, number, words[1] + " is listed twice"));
        continue;
      }

      var block = new Block(kind.get(), words[1], number);
      if (!blocks.isEmpty() && order().compare(blocks.getLast(), block) >= 0) {
        findings.add(new Finding(SOURCE, number, words[1] + " is out of order"));
      }
      blocks.add(block);
    }

    return new Source(List.copyOf(blocks), List.copyOf(findings));
  }

  private static Comparator<Block> order() {
    return Comparator.comparing((Block block) -> block.kind().word).thenComparing(Block::id);
  }

  private static Optional<Kind> kindOf(String word) {
    for (Kind kind : Kind.values()) {
      if (kind.word.equals(word)) {
        return Optional.of(kind);
      }
    }

    return Optional.empty();
  }

  /// Check both directions. Every entry must exist, but only a complete shape in the registry
  /// demands an entry. The dump contains no tags for falling blocks or logs.
  private static List<Finding> againstRegistry(List<Block> blocks, byte[] dump) {
    var findings = new ArrayList<Finding>();
    JsonNode root = JSON.readTree(dump);
    if (!"1.20.1".equals(root.path("game").asString())) {
      findings.add(new Finding(REGISTRY, 0, "is not a dump of game 1.20.1"));
    }
    var registry = registryShapes(root.path("blocks"));
    var listed = new LinkedHashMap<String, Block>();
    for (Block block : blocks) {
      listed.put(block.id(), block);

      Dumped dumped = registry.get(block.id());
      if (dumped == null) {
        findings.add(
            new Finding(
                SOURCE,
                block.line(),
                block.id() + " is no block of the registry dump " + REGISTRY));
      } else if (dumped.properties().containsKey(SNOWY)) {
        findings.add(
            new Finding(
                SOURCE,
                block.line(),
                block.id()
                    + " has `snowy` in "
                    + REGISTRY
                    + ", so the generator gives it its family and the source does not list it"));
      } else if (block.kind().shaped() && !dumped.properties().equals(block.kind().properties)) {
        findings.add(
            new Finding(
                SOURCE,
                block.line(),
                block.id()
                    + " does not have the properties and values of a "
                    + block.kind().word
                    + " in "
                    + REGISTRY));
      }
    }

    registry.forEach((id, dumped) -> checkCoverage(id, dumped, listed.get(id), findings));
    return List.copyOf(findings);
  }

  /// The blocks of the registry dump with a property `snowy`, which the game sets from the block
  /// above.
  static Set<String> snowed(byte[] dump) {
    var snowed = new TreeSet<String>();
    registryShapes(JSON.readTree(dump).path("blocks"))
        .forEach((id, dumped) -> {
          if (dumped.properties().containsKey(SNOWY)) {
            snowed.add(id);
          }
        });
    return snowed;
  }

  private static Map<String, Dumped> registryShapes(JsonNode blocks) {
    var registry = new TreeMap<String, Dumped>();
    for (var entry : blocks.properties()) {
      var properties = new TreeMap<String, Set<String>>();
      for (var property : entry.getValue().path("states").path("properties").properties()) {
        var values = new TreeSet<String>();
        for (var value : property.getValue()) values.add(value.asString());
        properties.put(property.getKey(), values);
      }
      registry.put(entry.getKey(), new Dumped(properties));
    }
    return registry;
  }

  /// Fences, panes and iron bars share a shape. The source, not the dump, distinguishes them.
  /// Report a missing shape once, with its first matching kind in declaration order.
  private static void checkCoverage(String id, Dumped dumped, Block block, List<Finding> findings) {
    if (block != null && block.kind().shaped()) return;
    var sharing = new ArrayList<String>();
    for (Kind kind : Kind.values()) {
      if (kind.complete() && dumped.properties().equals(kind.properties)) sharing.add(kind.word);
    }
    if (sharing.isEmpty()) return;
    if (block == null) {
      findings.add(
          new Finding(
              SOURCE,
              0,
              id
                  + " has the properties and values of a "
                  + sharing.getFirst()
                  + " in "
                  + REGISTRY
                  + " and is not listed"));
      return;
    }

    String shape =
        sharing.size() == 1
            ? sharing.get(0)
            : String.join(", ", sharing.subList(0, sharing.size() - 1))
                + " or "
                + sharing.get(sharing.size() - 1);

    findings.add(
        new Finding(
            SOURCE,
            block.line(),
            id
                + " has the shape of "
                + shape
                + " in "
                + REGISTRY
                + " and is listed as "
                + block.kind().word));
  }

  /// The jar for the blocks: stored entries dated 1980-01-01 00:00:02 in a fixed order. Each
  /// entry's size and checksum are set before it is written and its time is a local date-time, so
  /// the jar is a function of the blocks alone, whatever the machine's clock or time zone is.
  static byte[] jar(List<Block> blocks, Set<String> snowed) {
    var names =
        List.of("component.json", ENTRY_CLASS.replace('.', '/') + ".class", "families.json");
    var data = List.of(componentJson(), entryClass(), familiesJson(blocks, snowed));
    var jar = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(jar)) {
      for (int i = 0; i < names.size(); i++) {
        var entry = new ZipEntry(names.get(i));
        var crc = new CRC32();
        crc.update(data.get(i));

        entry.setMethod(ZipEntry.STORED);
        entry.setSize(data.get(i).length);
        entry.setCompressedSize(data.get(i).length);
        entry.setCrc(crc.getValue());
        entry.setTimeLocal(ENTRY_TIME);

        zip.putNextEntry(entry);
        zip.write(data.get(i));
        zip.closeEntry();
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }

    return jar.toByteArray();
  }

  // A time the zip writer stores as a plain DOS time and reads back as written. At 00:00:00 it
  // takes the time for the DOS epoch's sentinel and adds an extended timestamp, which holds an
  // instant that depends on the time zone, and a DOS time has two-second steps, so 00:00:01 would
  // read back as 00:00:00.
  private static final LocalDateTime ENTRY_TIME = LocalDateTime.of(1980, 1, 1, 0, 0, 2);

  private static byte[] componentJson() {
    String json =
        "{\"api\":\""
            + API_LEVEL
            + "\",\"entry\":\""
            + ENTRY_CLASS
            + "\",\"exports\":[],\"id\":\""
            + COMPONENT_ID
            + "\",\"requires\":[]}\n";

    return json.getBytes(StandardCharsets.UTF_8);
  }

  // The entry class: a public class that implements `Component`, constructs with no argument and
  // registers nothing, since the pack is data only. It names only `Object` of the platform, which
  // alone the component allow-list lets a class extend.
  //
  // The class file is at version 65 (Java 21), which any runtime that loads a component reads. The
  // class has no branch, so it needs no stack map.
  static byte[] entryClass() {
    var registerType =
        MethodTypeDesc.ofDescriptor("(Lorg/assemblyengine/extension/api/Registry;)V");

    return ClassFile.of()
        .build(
            ClassDesc.of(ENTRY_CLASS),
            builder ->
                builder
                    .withVersion(65, 0)
                    .withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL | ClassFile.ACC_SUPER)
                    .withInterfaceSymbols(
                        ClassDesc.of("org.assemblyengine.extension.api.Component"))
                    .withMethodBody(
                        ConstantDescs.INIT_NAME,
                        ConstantDescs.MTD_void,
                        ClassFile.ACC_PUBLIC,
                        code ->
                            code.aload(0)
                                .invokespecial(
                                    ConstantDescs.CD_Object,
                                    ConstantDescs.INIT_NAME,
                                    ConstantDescs.MTD_void)
                                .return_())
                    .withMethodBody(
                        "register", registerType, ClassFile.ACC_PUBLIC, code -> code.return_()));
  }

  /// The `families.json` of the pack: a family for each block of the source and for each snowed
  /// block, in code point order of block ids, with the members in the order of canonical JSON.
  static byte[] familiesJson(List<Block> blocks, Set<String> snowed) {
    var byKind = new EnumMap<Kind, List<String>>(Kind.class);
    for (Kind kind : Kind.values()) {
      byKind.put(kind, new ArrayList<>());
    }

    blocks.forEach(block -> byKind.get(block.kind()).add(block.id()));
    byKind.values().forEach(ids -> ids.sort(Comparator.naturalOrder()));

    var families = new TreeMap<String, String>();
    snowed.forEach(id -> families.put(id, "{" + mask(List.of(SNOWY)) + "}"));
    blocks.forEach(block -> families.put(block.id(), family(block.kind(), byKind)));

    var json = new StringBuilder("{");
    boolean first = true;
    for (var family : families.entrySet()) {
      json.append(first ? "" : ",").append('"').append(family.getKey()).append("\":");
      json.append(family.getValue());
      first = false;
    }

    return json.append("}\n").toString().getBytes(StandardCharsets.UTF_8);
  }

  private static String mask(List<String> properties) {
    return "\"mask\":{\"fields\":[],\"properties\":["
        + String.join(",", properties.stream().map(property -> "\"" + property + "\"").toList())
        + "],\"transition\":[]}";
  }

  private static String family(Kind kind, Map<Kind, List<String>> byKind) {
    var json = new StringBuilder("{");

    // A gate follows no neighbor by a rule: only its mask says that the game owns `in_wall`. A
    // block of a physics kind, one that raises a post or a stair connects to nothing.
    if (kind.connects()) {
      connections(json, kind, byKind);
      json.append(",");
    }

    // The game's stair rule reads the facing and half of the stairs beside one.
    if (kind == Kind.STAIRS) {
      json.append(
          "\"corner\":{\"facing\":\"facing\",\"half\":\"half\","
              + "\"inner_left\":\"inner_left\",\"inner_right\":\"inner_right\","
              + "\"outer_left\":\"outer_left\",\"outer_right\":\"outer_right\","
              + "\"property\":\"shape\",\"straight\":\"straight\"},");
    }

    json.append(mask(kind.mask()));

    kind.physics().ifPresent(physics -> json.append(",\"physics\":").append(physics));

    // The game's post rule reads a wall's sides and the block above it.
    if (kind == Kind.WALL) {
      json.append(",\"post\":{\"lowered\":\"false\",\"property\":\"up\",\"raised\":\"true\"}");
    }

    if (kind.raisesPost()) {
      json.append(",\"raises_post\":true");
    }

    return json.append("}").toString();
  }

  private static void connections(StringBuilder json, Kind kind, Map<Kind, List<String>> byKind) {
    json.append("\"connections\":{");
    for (int i = 0; i < SIDES.size(); i++) {
      String side = SIDES.get(i);
      json.append(i == 0 ? "" : ",")
          .append('"')
          .append(side)
          .append("\":{\"connected\":\"")
          .append(kind.connected);
      // A wall's side is tall when the block above covers it.
      if (kind == Kind.WALL) {
        json.append("\",\"covered\":\"tall");
      }
      json.append("\",\"direction\":\"").append(side).append("\",\"neighbors\":[");

      boolean first = true;
      for (Kind neighborKind : kind.neighborKinds().stream().sorted().toList()) {
        for (String id : byKind.get(neighborKind)) {
          if (neighborKind == Kind.GATE) {
            for (String facing : across(side)) {
              json.append(first ? "" : ",")
                  .append("{\"block\":\"")
                  .append(id)
                  .append("\",\"when\":{\"facing\":\"")
                  .append(facing)
                  .append("\"}}");

              first = false;
            }
          } else {
            json.append(first ? "" : ",").append("{\"block\":\"").append(id).append("\"}");

            first = false;
          }
        }
      }

      // The face of the neighbor toward the block, which the game connects when it is sturdy.
      json.append(first ? "" : ",").append("{\"sturdy\":\"").append(opposite(side)).append("\"}");
      json.append("],\"unconnected\":\"").append(kind.unconnected).append("\"}");
    }

    json.append("}");
  }

  // The side a neighbor on the given side faces the block with.
  private static String opposite(String side) {
    return switch (side) {
      case "east" -> "west";
      case "west" -> "east";
      case "north" -> "south";
      case "south" -> "north";
      default -> throw new IllegalArgumentException(side);
    };
  }

  // The facings of a fence gate that connect to a block on the given side: the gate's axis is the
  // one across the side, as `FenceGateBlock.connectsToDirection` has it in the game.
  private static List<String> across(String side) {
    return side.equals("north") || side.equals("south")
        ? List.of("east", "west")
        : List.of("north", "south");
  }
}
