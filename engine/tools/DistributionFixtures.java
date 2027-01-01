import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.EdECPublicKey;
import java.security.spec.NamedParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/// Specifies the distribution case files, signing keys and expected outputs for author-time
/// maintenance. Source-built jars come from an explicit materialized fixture tree; this tool never
/// writes a compiled archive into the source fixture tree.
///
/// Run from `engine/` with Java 25 as `java tools/DistributionFixtures.java
/// <materialized-fixture-root> [--check]`. Checking compares textual expectations in the source
/// tree and archive bytes in the generated tree without rewriting either. Authoring case changes
/// also updates the signed indexes.
///
/// The three keys are for the fixtures only. Each private key is derived from the SHA-256 digest of
/// a phrase printed below, so anyone can sign as them, and no machine trusts them unless its
/// distribution file lists them.
public final class DistributionFixtures {
  private static final Path OUT = Path.of("conformance", "fixtures", "distribution");
  private static final String COMMENT = "assembly engine distribution fixture";
  private static final String KEY_PHRASE =
      "assembly engine distribution fixtures: signing key, for tests only";
  private static final String SECOND_PHRASE =
      "assembly engine distribution fixtures: second signing key, for tests only";
  private static final String STRANGER_PHRASE =
      "assembly engine distribution fixtures: a key no machine lists, for tests only";
  private static final HexFormat HEX = HexFormat.of();
  private static final String LIMIT_TEXT = "1048576";

  private static final String LIBRARY_ENTRIES = "META-INF/assembly/library/";
  private static final String LIBRARIES = ".ae/libraries/";

  private static final Map<String, byte[]> FILES = new TreeMap<>();
  private static final Map<String, byte[]> JARS = new LinkedHashMap<>();
  // The files of the library each of the jars of fixture.kit and fixture.twin carries, by path.
  private static final Map<String, Map<String, byte[]>> CARRIED = new LinkedHashMap<>();
  // The same files by the path in the site a run writes them to.
  private static final Map<String, byte[]> LIBRARY_FILES = new TreeMap<>();
  private static final List<Case> CASES = new ArrayList<>();

  private static KeyPair primary;
  private static KeyPair second;
  private static KeyPair stranger;

  private DistributionFixtures() {}

  /// A fixture case: the files that make it and what the run gives.
  private static final class Case {
    final String name;
    final String shows;
    final List<String> requirements;
    List<String> command = List.of();
    final Map<String, byte[]> site = new TreeMap<>();
    final Map<String, byte[]> served = new TreeMap<>();
    final List<String> removed = new ArrayList<>();
    final List<String> removedSite = new ArrayList<>();
    final List<String> statuses = new ArrayList<>();
    final Map<String, byte[]> config = new TreeMap<>();
    final List<String> hangs = new ArrayList<>();
    final List<String> endless = new ArrayList<>();
    final List<String> closes = new ArrayList<>();
    final List<String> during = new ArrayList<>();
    final Map<String, byte[]> duringFiles = new TreeMap<>();
    List<String> requests = List.of();
    String stdout = "";
    String stderr = "";
    String findings = "";
    String lock = null;
    List<String> written = List.of();
    int exit;

    Case(String name, String shows, String... requirements) {
      this.name = name;
      this.shows = shows;
      this.requirements = List.of(requirements);
      CASES.add(this);
    }

    Case run(String... words) {
      command = List.of(words);
      return this;
    }

    Case site(String path, String text) {
      site.put(path, text.getBytes(StandardCharsets.UTF_8));
      return this;
    }

    Case site(String path, byte[] bytes) {
      site.put(path, bytes);
      return this;
    }

    /// A jar the site already holds at the path its digest gives.
    Case storedJar(String jar) {
      site.put(jarPath(jar), JARS.get(jar));
      return this;
    }

    /// A library the site already holds in the directory of this digest.
    Case library(String digest, Map<String, byte[]> files) {
      files.forEach((path, bytes) -> site.put(LIBRARIES + digest + "/" + path, bytes));
      return this;
    }

    Case served(String path, byte[] bytes) {
      served.put(path, bytes);
      return this;
    }

    Case served(String path, String text) {
      served.put(path, text.getBytes(StandardCharsets.UTF_8));
      return this;
    }

    Case removed(String path) {
      removed.add(path);
      return this;
    }

    Case withoutSiteFile(String path) {
      removedSite.add(path);
      return this;
    }

    Case status(String path, int status) {
      statuses.add(path + " " + status);
      return this;
    }

    /// A redirect that points at a path the host serves.
    Case redirect(String path, int status, String location) {
      statuses.add(path + " " + status + " " + location);
      return this;
    }

    /// A file of the directory outside the site, laid over the base one.
    Case config(String path, String text) {
      config.put(path, text.getBytes(StandardCharsets.UTF_8));
      return this;
    }

    /// The host accepts a request for the path and never answers it.
    Case hangs(String path) {
      hangs.add(path);
      return this;
    }

    /// The host answers the path with its file and then goes on without end.
    Case endless(String path) {
      endless.add(path);
      return this;
    }

    /// The host reads each of its first `count` requests for the path and closes the connection
    /// with no status line, and answers the ones after them as it answers any path.
    Case closes(String path, int count) {
      closes.add(path + " " + count);
      return this;
    }

    /// When the host receives a request for the path it replaces a file of the site.
    Case during(String path, String siteFile, String text) {
      during.add(path + " " + siteFile);
      duringFiles.put(siteFile, text.getBytes(StandardCharsets.UTF_8));
      return this;
    }

    Case requests(String... lines) {
      requests = List.of(lines);
      return this;
    }

    /// A run that finishes and prints these lines.
    Case prints(String text) {
      stdout = text;
      return this;
    }

    /// A refusal printed as text, and listed in the case's findings file.
    Case refused(Found... found) {
      var out = new StringBuilder();
      var listed = new StringBuilder();
      for (Found f : found) {
        out.append(f.text());
        listed.append(f.listed());
      }
      stdout = out.toString();
      findings = listed.toString();
      exit = 1;
      return this;
    }

    /// A refusal as a JSON stream after the started event.
    Case refusedJson(String started, Found... found) {
      var out = new StringBuilder(started);
      out.append("{\"event\":\"refused\",\"findings\":[");
      for (int i = 0; i < found.length; i++) {
        out.append(i == 0 ? "" : ",").append(found[i].json());
      }
      out.append("]}\n");
      stdout = out.toString();
      exit = 1;
      return this;
    }

    Case usage(String cause) {
      stderr = "AE1003 " + cause + ": The command line is not accepted: " + cause + ".\n";
      findings = "AE1003 " + cause + " - -\n";
      exit = 2;
      return this;
    }

    Case missing(String remedy) {
      usage("missing_option");
      stderr =
          "AE1003 missing_option: The command line is not accepted: missing_option: "
              + remedy
              + ".\n";
      return this;
    }

    /// What a person reads in place of the line `--json` prints: a heading and its help lines.
    Case reads(String heading, String... help) {
      var out = new StringBuilder("error[AE1003]: ").append(heading).append('\n');
      for (String line : help) {
        out.append("  = help: ").append(line).append('\n');
      }
      stderr = out.toString();
      return this;
    }

    /// An option or an argument the command takes no second time.
    Case givenTwice(String option) {
      return reads("`" + option + "` is given twice.", "Give it once.");
    }

    Case needsValue(String option, String value) {
      return reads("`" + option + "` needs a value.", "Write `" + option + " " + value + "`.");
    }

    Case noOption(String option) {
      return reads(
          "`ae component add` has no option `" + option + "`.",
          "Run `ae component add --help` for its options.");
    }

    /// A refusal that is answered with both forms of the command.
    Case bothForms(String heading) {
      return reads(
          heading,
          "Usage: ae component add <id> [<id> ...] --distribution <file> [--version <version>]"
              + " [--replace] [--help]",
          "Usage: ae component add --file <jar> [--file <jar> ...] [--replace] [--help]");
    }

    Case badId(String word) {
      return reads(
          "`" + word + "` is not accepted for `<id>`.",
          "A component id is one or more lowercase names joined by `.`. For example, `acme.lamps`.");
    }

    Case badVersion(String word) {
      return reads(
          "`" + word + "` is not accepted for `--version`.",
          "A version is three numbers joined by `.`, each with no leading zero and at most nine"
              + " digits. For example, `1.4.0`.");
    }

    Case nothingToAdd() {
      return reads(
          "`ae component add` needs `<id>` and `--distribution <file>`, or `--file <jar>`.",
          "Write `ae component add <id> --distribution <file>`.",
          "Or write `ae component add --file <jar>`.");
    }

    Case ioFailure(String path, String message) {
      stderr = "io failure " + path + ": " + message + "\n";
      exit = 4;
      return this;
    }

    Case wrote(String lockText, String... paths) {
      lock = lockText;
      written = List.of(paths);
      return this;
    }
  }

  /// A finding of a refusal.
  private record Found(String code, String cause, String place, String message, String name) {
    String text() {
      return code + " " + cause + (place == null ? "" : " at " + place) + ": " + message + "\n";
    }

    String listed() {
      return code + " " + cause + " " + (place == null ? "-" : place) + " -\n";
    }

    String json() {
      // A finding whose message names a part has the name as a member, as every event does.
      return "{\"cause\":\""
          + cause
          + "\",\"code\":\""
          + code
          + "\",\"message\":\""
          + message
          + "\""
          + (name == null ? "" : ",\"name\":\"" + name + "\"")
          + (place == null ? "" : ",\"path\":\"" + place + "\"")
          + "}";
    }
  }

  private static Found index(String cause, String name) {
    return new Found(
        "AE8019",
        cause,
        null,
        "The distribution " + name + " cannot be used: " + cause + ".",
        name);
  }

  private static Found config(String cause, String file) {
    return new Found(
        "AE8019",
        cause,
        file,
        "The distribution " + file + " cannot be used: " + cause + ".",
        file);
  }

  private static Found component(String cause, String name) {
    return new Found(
        "AE8020", cause, null, "The component " + name + " cannot be added: " + cause + ".", name);
  }

  private static Found loaded(String cause, String id, String jar) {
    return new Found(
        "AE8006",
        cause,
        jarPath(jar),
        "The component " + id + " cannot be loaded: " + cause + ".",
        id);
  }

  private static Found unmet(String required, String id, String jar) {
    return new Found(
        "AE8006",
        "unknown_requirement",
        jarPath(jar),
        "The component "
            + id
            + " cannot be loaded: unknown_requirement: it requires "
            + required
            + ", which the world does not lock, so add that component first",
        id);
  }

  private static Found unreadPack(String cause, String id, String jar) {
    return new Found(
        "AE8010",
        cause,
        jarPath(jar),
        "The block pack " + id + " cannot be read: " + cause + ".",
        id);
  }

  private static Found family(String jar) {
    return new Found(
        "AE8011",
        "shared_family",
        jarPath(jar),
        "The block pack family minecraft:chest cannot be used: shared_family.",
        "minecraft:chest");
  }

  private static Found lockFile(String cause) {
    return new Found("AE8005", cause, "ae.lock", "ae.lock is not accepted: " + cause + ".", null);
  }

  private static final String HOST = "http://127.0.0.1:{port}/";
  private static final String INDEX = "GET /index.json";
  private static final String SIGNATURE = "GET /index.json.sig";

  public static void main(String[] args) throws Exception {
    boolean check = args.length == 2 && args[1].equals("--check");
    if (!(args.length == 1 || check)) {
      System.err.println(
          "usage: java tools/DistributionFixtures.java <materialized-fixture-root> [--check]");
      System.exit(2);
    }
    Path fixtures = Path.of(args[0]);
    if (!Files.isDirectory(fixtures)) {
      throw new IOException("materialized fixture root is missing: " + fixtures);
    }

    primary = pair(KEY_PHRASE);
    second = pair(SECOND_PHRASE);
    stranger = pair(STRANGER_PHRASE);
    loadJars(fixtures);
    byte[] baseIndex = bytes(indexText(String.valueOf(JARS.get("bedrock").length), "1"));
    baseFiles(baseIndex);
    cases(baseIndex);
    for (Case c : CASES) {
      caseFiles(c);
    }
    readme();

    if (check) {
      System.exit(compare(fixtures.resolve("distribution")) ? 0 : 1);
    }
    write();
    System.out.println(FILES.size() + " files, " + CASES.size() + " cases");
  }

  // The jars, by the name the cases use, each a copy of a component jar of the transitive requires
  // fixtures with a zip file comment, found by the case and the id of its component.json.
  private static void loadJars(Path fixtures) throws IOException {
    var sources = new LinkedHashMap<String, String[]>();
    sources.put("transport", new String[] {"chain", "fixture.transport"});
    sources.put("infrastructure", new String[] {"chain", "fixture.infrastructure"});
    sources.put("earthworks19", new String[] {"chain", "fixture.earthworks"});
    sources.put("earthworks110", new String[] {"outside-closure", "fixture.earthworks"});
    sources.put("earthworks12", new String[] {"long-chain", "fixture.earthworks"});
    sources.put("bedrock", new String[] {"long-chain", "fixture.bedrock"});
    sources.put("north", new String[] {"cycle", "fixture.north"});
    sources.put("south", new String[] {"cycle", "fixture.south"});
    sources.put("apex", new String[] {"diamond", "fixture.apex"});
    sources.put("left", new String[] {"diamond", "fixture.left"});
    sources.put("right", new String[] {"diamond", "fixture.right"});
    sources.put("base", new String[] {"diamond", "fixture.base"});
    sources.put("ghost", new String[] {"missing-deep", "fixture.earthworks"});
    for (var source : sources.entrySet()) {
      JARS.put(
          source.getKey(),
          withComment(
              find(fixtures, "transitive-requires", source.getValue()[0], source.getValue()[1])));
    }
    // Two block packs that declare the same block, from the block pack fixtures.
    JARS.put(
        "chests", withComment(find(fixtures, "block-packs", "shared-family", "fixture.chests")));
    JARS.put(
        "storage", withComment(find(fixtures, "block-packs", "shared-family", "fixture.storage")));
    JARS.put(
        "broken",
        "this is not a jar, and it is longer than the shortest zip file\n"
            .getBytes(StandardCharsets.UTF_8));
    loadLibraryJars(fixtures);
  }

  // The jars of fixture.kit and fixture.twin, which the build makes from recipes of their own,
  // found by the name in the zip file comment.
  private static void loadLibraryJars(Path fixtures) throws IOException {
    Path served = fixtures.resolve("distribution").resolve("base").resolve("served");
    for (String name :
        List.of(
            "kit",
            "kit2",
            "kit-bare",
            "kit-no-file",
            "kit-invalid",
            "kit-unlocked",
            "kit-uppercase",
            "kit-nested",
            "kit-families",
            "twin")) {
      byte[] jar = built(served.resolve("components"), name);
      JARS.put(name, jar);
      Map<String, byte[]> library = libraryOf(jar);
      CARRIED.put(name, library);
      String directory = LIBRARIES + libraryDigest(library) + "/";
      library.forEach((path, bytes) -> LIBRARY_FILES.put(directory + path, bytes));
    }
    // One byte of a library file of this jar does not match its CRC-32, so it has no library that
    // could be read out of it.
    JARS.put("kit-damaged", built(served.resolve("components"), "kit-damaged"));
  }

  // The comment is the last bytes of the file, after its own length. One jar of the directory is
  // no zip file, so none is opened as one here.
  private static byte[] built(Path directory, String name) throws IOException {
    byte[] comment = (COMMENT + " " + name).getBytes(StandardCharsets.US_ASCII);
    try (Stream<Path> jars = Files.list(directory)) {
      for (Path jar : jars.sorted().toList()) {
        byte[] bytes = Files.readAllBytes(jar);
        int at = bytes.length - comment.length;
        if (at >= 2
            && bytes[at - 2] == comment.length
            && bytes[at - 1] == 0
            && Arrays.equals(bytes, at, bytes.length, comment, 0, comment.length)) {
          return bytes;
        }
      }
    }
    throw new IllegalStateException(directory + " has no jar " + name);
  }

  // Each entry under the library's prefix by the rest of its name. The jars with an entry that is
  // no library file are used only by cases that refuse them, which name no library of theirs.
  private static Map<String, byte[]> libraryOf(byte[] jar) throws IOException {
    var files = new TreeMap<String, byte[]>();
    try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(jar))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (entry.getName().startsWith(LIBRARY_ENTRIES)) {
          files.put(entry.getName().substring(LIBRARY_ENTRIES.length()), zip.readAllBytes());
        }
      }
    }
    return files;
  }

  // The fingerprint of a directory of these files as the registry gives it: that of the canonical
  // JSON list of each path, in code point order, and the fingerprint of its bytes. The paths are
  // ASCII, so their natural order is that order.
  private static String libraryDigest(Map<String, byte[]> files) {
    var list = new StringBuilder("[");
    for (var file : new TreeMap<>(files).entrySet()) {
      list.append(list.length() == 1 ? "" : ",")
          .append("[\"")
          .append(file.getKey())
          .append("\",\"sha256:")
          .append(HEX.formatHex(sha256(file.getValue())))
          .append("\"]");
    }
    return HEX.formatHex(sha256(bytes(list.append(']').toString())));
  }

  private static String carried(String jar) {
    return libraryDigest(CARRIED.get(jar));
  }

  private static List<String> libraryPaths(String jar) {
    return CARRIED.get(jar).keySet().stream()
        .map(path -> LIBRARIES + carried(jar) + "/" + path)
        .toList();
  }

  // The paths of written.txt, in order, where a list stands for each path in it.
  private static String[] written(Object... parts) {
    var paths = new ArrayList<String>();
    for (Object part : parts) {
      if (part instanceof List<?> list) {
        list.forEach(path -> paths.add((String) path));
      } else {
        paths.add((String) part);
      }
    }
    return paths.toArray(String[]::new);
  }

  private static byte[] find(Path fixtures, String group, String fixture, String id)
      throws IOException {
    Path directory = fixtures.resolve(group).resolve(fixture).resolve(".ae").resolve("components");
    try (Stream<Path> jars = Files.list(directory)) {
      for (Path jar : jars.sorted().toList()) {
        byte[] bytes = Files.readAllBytes(jar);
        if (componentJson(bytes).replaceAll("\\s", "").contains("\"id\":\"" + id + "\"")) {
          return bytes;
        }
      }
    }
    throw new IllegalStateException(directory + " has no jar of " + id);
  }

  private static String componentJson(byte[] jar) throws IOException {
    try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(jar))) {
      for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
        if (entry.getName().equals("component.json")) {
          return new String(zip.readAllBytes(), StandardCharsets.UTF_8);
        }
      }
    }
    return "";
  }

  // The jar with a zip file comment: the end of central directory record is its last 22 bytes when
  // it has no comment, and its last two fields are the comment's length and the comment.
  private static byte[] withComment(byte[] jar) {
    int at = jar.length - 22;
    boolean record =
        jar[at] == 0x50
            && jar[at + 1] == 0x4b
            && jar[at + 2] == 5
            && jar[at + 3] == 6
            && jar[at + 20] == 0
            && jar[at + 21] == 0;
    if (!record) {
      throw new IllegalStateException(
          "a jar with no end of central directory record or with a comment already");
    }
    byte[] comment = COMMENT.getBytes(StandardCharsets.US_ASCII);
    byte[] out = Arrays.copyOf(jar, jar.length + comment.length);
    out[at + 20] = (byte) comment.length;
    System.arraycopy(comment, 0, out, jar.length, comment.length);
    return out;
  }

  private static String digest(String jar) {
    return HEX.formatHex(sha256(JARS.get(jar)));
  }

  private static String fp(String jar) {
    return "sha256:" + digest(jar);
  }

  private static String jarPath(String jar) {
    return ".ae/components/" + digest(jar) + ".jar";
  }

  private static String request(String jar) {
    return "GET /components/" + digest(jar) + ".jar";
  }

  private static String servedPath(String jar) {
    return "components/" + digest(jar) + ".jar";
  }

  private static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  // A key pair whose private key is the digest of a phrase: the key pair generator draws the
  // private key from its source of randomness, which here always gives the same bytes.
  private static KeyPair pair(String phrase) throws Exception {
    byte[] seed = sha256(phrase.getBytes(StandardCharsets.UTF_8));
    var fixed =
        new SecureRandom() {
          @Override
          public void nextBytes(byte[] bytes) {
            System.arraycopy(seed, 0, bytes, 0, bytes.length);
          }
        };
    KeyPairGenerator generator = KeyPairGenerator.getInstance("Ed25519");
    generator.initialize(NamedParameterSpec.ED25519, fixed);
    return generator.generateKeyPair();
  }

  // The 32-byte Ed25519 encoding: the y coordinate little-endian, with the parity of x in
  // the top bit.
  private static String publicKey(KeyPair pair) {
    var point = ((EdECPublicKey) pair.getPublic()).getPoint();
    byte[] big = point.getY().toByteArray();
    byte[] raw = new byte[32];
    for (int i = 0; i < big.length && i < 32; i++) {
      raw[i] = big[big.length - 1 - i];
    }
    if (point.isXOdd()) {
      raw[31] |= (byte) 0x80;
    }
    return HEX.formatHex(raw);
  }

  private static String sign(KeyPair pair, byte[] message) throws Exception {
    Signature signature = Signature.getInstance("Ed25519");
    signature.initSign(pair.getPrivate());
    signature.update(message);
    return HEX.formatHex(signature.sign());
  }

  // The index of the fixtures: a component for each jar, and the entries some cases need. The
  // versions of fixture.earthworks are in an order whose last, first and textual maximum are all
  // not its highest version.
  private static String indexText(String size, String format) {
    var entries = new LinkedHashMap<String, List<String[]>>();
    entries.put("fixture.apex", versions("1.0.0", "apex"));
    entries.put("fixture.base", versions("1.0.0", "base"));
    entries.put("fixture.bedrock", versions("1.0.0", "bedrock"));
    entries.put("fixture.broken", versions("1.0.0", "broken"));
    entries.put("fixture.chests", versions("1.0.0", "chests"));
    entries.put(
        "fixture.earthworks",
        versions("1.9.0", "earthworks19", "1.10.0", "earthworks110", "1.2.0", "earthworks12"));
    entries.put("fixture.infrastructure", versions("1.0.0", "infrastructure"));
    entries.put("fixture.left", versions("1.0.0", "left"));
    entries.put("fixture.mislabeled", versions("1.0.0", "bedrock"));
    entries.put("fixture.north", versions("1.0.0", "north"));
    entries.put("fixture.right", versions("1.0.0", "right"));
    entries.put("fixture.south", versions("1.0.0", "south"));
    entries.put("fixture.transport", versions("1.0.0", "transport"));
    return indexOf(entries, size, format);
  }

  // Versions as pairs of a version and the name of a jar.
  private static List<String[]> versions(String... pairs) {
    var list = new ArrayList<String[]>();
    for (int i = 0; i < pairs.length; i += 2) {
      list.add(new String[] {pairs[i], pairs[i + 1]});
    }
    return list;
  }

  private static String indexOf(
      Map<String, List<String[]>> entries, String bedrockSize, String format) {
    var out = new StringBuilder("{\n  \"format\": " + format + ",\n  \"components\": {\n");
    int i = 0;
    for (var entry : entries.entrySet()) {
      out.append("    \"").append(entry.getKey()).append("\": {\n");
      List<String[]> versions = entry.getValue();
      for (int v = 0; v < versions.size(); v++) {
        String jar = versions.get(v)[1];
        String size =
            jar.equals("bedrock") && entry.getKey().equals("fixture.bedrock")
                ? bedrockSize
                : String.valueOf(JARS.get(jar).length);
        out.append("      \"")
            .append(versions.get(v)[0])
            .append("\": {\"fingerprint\": \"")
            .append(fp(jar))
            .append("\", \"size\": ")
            .append(size)
            .append("}");
        out.append(v + 1 < versions.size() ? ",\n" : "\n");
      }
      out.append("    }").append(++i < entries.size() ? ",\n" : "\n");
    }
    return out.append("  }\n}\n").toString();
  }

  private static String distribution(String index, String... keys) {
    var list = new StringBuilder();
    for (int i = 0; i < keys.length; i++) {
      list.append(i == 0 ? "" : ", ").append('"').append(keys[i]).append('"');
    }
    return "{\"index\": \"" + index + "\", \"keys\": [" + list + "]}\n";
  }

  private static String lockText(Map<String, String> components, Map<String, String> libraries) {
    return "{\n  \"components\": "
        + members(components, 2)
        + ",\n  \"libraries\": "
        + members(libraries, 2)
        + "\n}\n";
  }

  private static String members(Map<String, String> map, int indent) {
    if (map.isEmpty()) {
      return "{}";
    }
    var sorted = new TreeMap<>(Comparator.<String>naturalOrder());
    sorted.putAll(map);
    String pad = " ".repeat(indent + 2);
    var out = new StringBuilder("{\n");
    int i = 0;
    for (var entry : sorted.entrySet()) {
      out.append(pad)
          .append('"')
          .append(entry.getKey())
          .append("\": \"")
          .append(entry.getValue())
          .append('"')
          .append(++i < sorted.size() ? ",\n" : "\n");
    }
    return out.append(" ".repeat(indent)).append("}").toString();
  }

  private static String lockOf(Object... pairs) {
    var components = new TreeMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) {
      components.put((String) pairs[i], (String) pairs[i + 1]);
    }
    return lockText(components, Map.of());
  }

  private static String started(String id) {
    return "{\"command\":\"component add\",\"event\":\"started\",\"id\":\"" + id + "\"}\n";
  }

  private static String startedFiles(String... files) {
    var list = new StringBuilder();
    for (int i = 0; i < files.length; i++) {
      list.append(i == 0 ? "" : ",").append('"').append(files[i]).append('"');
    }
    return "{\"command\":\"component add\",\"event\":\"started\",\"files\":[" + list + "]}\n";
  }

  private static String finished(String added, String unchanged) {
    return "{\"added\":[" + added + "],\"event\":\"finished\",\"unchanged\":[" + unchanged + "]}\n";
  }

  private static String addedJson(String id, String jar) {
    return "{\"fingerprint\":\"" + fp(jar) + "\",\"id\":\"" + id + "\"}";
  }

  private static String addedLine(String id, String jar) {
    return "added: " + id + " " + fp(jar) + "\n";
  }

  // The jars give no release, so the line has only their fingerprints.
  private static String changedLine(String id, String from, String to) {
    return "replaced: " + id + " " + fp(from) + " -> " + fp(to) + "\n";
  }

  private static void baseFiles(byte[] index) throws Exception {
    for (var jar : JARS.entrySet()) {
      FILES.put("base/served/" + servedPath(jar.getKey()), jar.getValue());
    }
    FILES.put("base/served/index.json", index);
    FILES.put(
        "base/served/index.json.sig",
        (sign(primary, index) + "\n").getBytes(StandardCharsets.UTF_8));
    FILES.put("base/site/ae.lock", lockText(Map.of(), Map.of()).getBytes(StandardCharsets.UTF_8));
    FILES.put(
        "base/config/distribution.json",
        distribution(HOST, publicKey(primary)).getBytes(StandardCharsets.UTF_8));
    FILES.put(
        ".gitattributes",
        "# Fixture files are exact bytes: a checkout never converts their line endings.\n* -text\n"
            .getBytes(StandardCharsets.UTF_8));
  }

  // A signed index served in place of the base one.
  private static Case indexed(Case c, byte[] index) throws Exception {
    c.served("index.json", index);
    c.served("index.json.sig", sign(primary, index) + "\n");
    return c;
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static void cases(byte[] baseIndex) throws Exception {
    String bedrock = "fixture.bedrock";
    String dist = "{config}/distribution.json";
    String bedrockOnly = lockOf(bedrock, fp("bedrock"));

    // The generated README lists cases in registration order.
    optionSyntaxCases(bedrock, dist);
    argumentCombinationCases(bedrock, dist);
    usagePrecedenceCases(bedrock, dist);
    helpCases();
    configCases(bedrock);
    componentSelectionCases(bedrock, dist, bedrockOnly);
    dependencyTraversalCases(dist);
    lockWritingCases(bedrock, dist, bedrockOnly);
    acceptedDistributionCases(bedrock, dist, baseIndex, bedrockOnly);
    reuseLockedComponentCases(bedrock, dist, bedrockOnly);
    lockedJarCases(bedrock, dist, bedrockOnly);
    missingIndexEntryCases(bedrock, dist);
    httpStatusCases(bedrock, dist);
    connectionRefusedCases(bedrock, dist);
    indexReadAndSignatureCases(bedrock, dist, baseIndex);
    indexValidationCases(bedrock, dist);
    downloadedJarCases(bedrock, dist);
    dependencySelectionCases(dist);
    registryConflictCases(dist);
    localFileRefusalCases();
    localFileLockCases(bedrock);
    indexEncodingCases(bedrock, dist, baseIndex);
    unfinishedResponseCases(bedrock, dist);
    connectionRetryCases(bedrock, dist);
    lockCases(bedrock, dist);
    installLocalDependencies();
    fileCases(bedrock);
    jsonCases(bedrock, dist);
    carriedLibraryCases(dist);
    sharedLibraryCases(dist);
    keptLibraryCases(dist);
    completedLibraryCases(dist);
    replacedLibraryCases(dist);
    refusedLibraryCases(dist);
    refusedReplacementCases(dist);
    removalCases(bedrock);
  }

  private static void componentSelectionCases(String bedrock, String dist, String bedrockOnly) {
    new Case(
            "add-one",
            "A component with no requirement is requested, checked and stored by its digest, and"
                + " ae.lock names it. The requests are the index, its signature and the jar, in"
                + " that order.",
            "R-DIST-15",
            "R-DIST-31",
            "R-DIST-32",
            "R-DIST-37",
            "R-DIST-38")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
    new Case(
            "add-json",
            "The same run as a JSON event stream: started with the id, then finished with the"
                + " component added and nothing unchanged.",
            "R-DIST-36")
        .run("--json", "component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(started(bedrock) + finished(addedJson(bedrock, "bedrock"), ""))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");

    new Case(
            "add-highest-version",
            "Without --version the highest version is added, compared as numbers."
                + " fixture.earthworks lists 1.9.0, then 1.10.0, then 1.2.0, so the highest is"
                + " neither the first nor the last listed and not the highest as text.",
            "R-DIST-20")
        .run("component", "add", "fixture.earthworks", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("earthworks110"))
        .prints(addedLine("fixture.earthworks", "earthworks110"))
        .wrote(
            lockOf("fixture.earthworks", fp("earthworks110")), jarPath("earthworks110"), "ae.lock");
    new Case(
            "add-version",
            "--version names a lower version than the highest. Its jar requires fixture.bedrock,"
                + " which is added after it at its only version.",
            "R-DIST-20",
            "R-DIST-22")
        .run("component", "add", "fixture.earthworks", "--version", "1.2.0", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("earthworks12"), request("bedrock"))
        .prints(addedLine("fixture.earthworks", "earthworks12") + addedLine(bedrock, "bedrock"))
        .wrote(
            lockOf("fixture.earthworks", fp("earthworks12"), bedrock, fp("bedrock")),
            jarPath("earthworks12"),
            jarPath("bedrock"),
            "ae.lock");
  }

  private static void dependencyTraversalCases(String dist) {
    new Case(
            "add-chain",
            "A component that requires one that requires another adds all three, each jar fetched"
                + " after the one that names it, and each required component at its highest"
                + " version.",
            "R-DIST-22",
            "R-DIST-31")
        .run("component", "add", "fixture.transport", "--distribution", dist)
        .requests(
            INDEX,
            SIGNATURE,
            request("transport"),
            request("infrastructure"),
            request("earthworks110"))
        .prints(
            addedLine("fixture.transport", "transport")
                + addedLine("fixture.infrastructure", "infrastructure")
                + addedLine("fixture.earthworks", "earthworks110"))
        .wrote(
            lockOf(
                "fixture.transport",
                fp("transport"),
                "fixture.infrastructure",
                fp("infrastructure"),
                "fixture.earthworks",
                fp("earthworks110")),
            jarPath("transport"),
            jarPath("infrastructure"),
            jarPath("earthworks110"),
            "ae.lock");
    new Case(
            "add-diamond",
            "fixture.apex requires fixture.left and fixture.right, which both require fixture.base."
                + " The walk is breadth first, so fixture.base comes after both, and it is fetched"
                + " once.",
            "R-DIST-22")
        .run("component", "add", "fixture.apex", "--distribution", dist)
        .requests(
            INDEX, SIGNATURE, request("apex"), request("left"), request("right"), request("base"))
        .prints(
            addedLine("fixture.apex", "apex")
                + addedLine("fixture.left", "left")
                + addedLine("fixture.right", "right")
                + addedLine("fixture.base", "base"))
        .wrote(
            lockOf(
                "fixture.apex",
                fp("apex"),
                "fixture.left",
                fp("left"),
                "fixture.right",
                fp("right"),
                "fixture.base",
                fp("base")),
            jarPath("apex"),
            jarPath("left"),
            jarPath("right"),
            jarPath("base"),
            "ae.lock");
    new Case(
            "add-cycle",
            "fixture.north and fixture.south require each other. Each is added once, and the walk"
                + " ends when it meets a component it has.",
            "R-DIST-22")
        .run("component", "add", "fixture.north", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("north"), request("south"))
        .prints(addedLine("fixture.north", "north") + addedLine("fixture.south", "south"))
        .wrote(
            lockOf("fixture.north", fp("north"), "fixture.south", fp("south")),
            jarPath("north"),
            jarPath("south"),
            "ae.lock");
  }

  private static void lockWritingCases(String bedrock, String dist, String bedrockOnly) {
    new Case(
            "add-keeps-lock",
            "The lock the run reads is kept: every component and library it names stays, a"
                + " component sorting before the new one and one sorting after it, and the file is"
                + " written in canonical layout whatever layout it had.",
            "R-DIST-32")
        .site(
            "ae.lock",
            "{\"libraries\": {\"example.library\": \"sha256:"
                + "5".repeat(64)
                + "\"},\n \"components\": {\"zeta.last\": \"sha256:"
                + "6".repeat(64)
                + "\", \"acme.first\": \"sha256:"
                + "7".repeat(64)
                + "\"}}\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(
            "{\n  \"components\": {\n    \"acme.first\": \"sha256:"
                + "7".repeat(64)
                + "\",\n    \"fixture.bedrock\": \""
                + fp("bedrock")
                + "\",\n    \"zeta.last\": \"sha256:"
                + "6".repeat(64)
                + "\"\n  },\n  \"libraries\": {\n    \"example.library\": \"sha256:"
                + "5".repeat(64)
                + "\"\n  }\n}\n",
            jarPath("bedrock"),
            "ae.lock");
    new Case(
            "add-no-lock",
            "A site with no ae.lock gets one that names the added component alone, with no"
                + " library.",
            "R-DIST-32")
        .withoutSiteFile("ae.lock")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
  }

  private static void acceptedDistributionCases(
      String bedrock, String dist, byte[] baseIndex, String bedrockOnly) throws Exception {
    new Case(
            "add-prefix",
            "The address of the distribution file has a path, and every request is that path"
                + " followed by the name.",
            "R-DIST-15")
        .config(
            "distribution.json",
            distribution("http://127.0.0.1:{port}/central/v1/", publicKey(primary)))
        .served("central/v1/index.json", baseIndex)
        .served("central/v1/index.json.sig", sign(primary, baseIndex) + "\n")
        .served("central/v1/" + servedPath("bedrock"), JARS.get("bedrock"))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(
            "GET /central/v1/index.json",
            "GET /central/v1/index.json.sig",
            "GET /central/v1/" + servedPath("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
    new Case(
            "add-second-key",
            "The distribution file lists two keys and the second one signed the index.",
            "R-DIST-6")
        .config("distribution.json", distribution(HOST, publicKey(stranger), publicKey(primary)))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
    indexed(
        new Case("add-index-at-limit", "An index of exactly 1,048,576 bytes is read.", "R-DIST-18")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("bedrock"))
            .prints(addedLine(bedrock, "bedrock"))
            .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock"),
        padded(baseIndex, 1_048_576));
  }

  private static void reuseLockedComponentCases(String bedrock, String dist, String bedrockOnly) {
    String lockedFingerprint = "sha256:" + "4".repeat(64);
    new Case(
            "dependency-locked",
            "fixture.transport requires fixture.infrastructure, which the lock names already, at a"
                + " fingerprint the index does not list. It is not fetched, replaced or refused,"
                + " and its own requirement, fixture.earthworks, is not walked into.",
            "R-DIST-23")
        .site(
            "ae.lock",
            "{\n  \"components\": {\n    \"fixture.infrastructure\": \""
                + lockedFingerprint
                + "\"\n  },\n  \"libraries\": {}\n}\n")
        .run("component", "add", "fixture.transport", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("transport"))
        .prints(addedLine("fixture.transport", "transport"))
        .wrote(
            lockOf(
                "fixture.transport", fp("transport"), "fixture.infrastructure", lockedFingerprint),
            jarPath("transport"),
            "ae.lock");
    new Case(
            "unchanged",
            "The lock names the component with the fingerprint of the chosen version and the site"
                + " holds the jar. No jar is fetched, nothing is written, and the run finishes with"
                + " the id unchanged.",
            "R-DIST-24",
            "R-DIST-38")
        .site("ae.lock", bedrockOnly)
        .storedJar("bedrock")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .prints("unchanged: " + bedrock + "\n");
    new Case(
            "unchanged-json",
            "The same run as a JSON stream: nothing added and the id unchanged.",
            "R-DIST-36",
            "R-DIST-24")
        .site("ae.lock", bedrockOnly)
        .storedJar("bedrock")
        .run("--json", "component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .prints(started(bedrock) + finished("", "\"" + bedrock + "\""));
    new Case(
            "unchanged-version",
            "--version names a lower version than the highest and the lock names that version, with"
                + " its jar in the site: unchanged, where the highest version would be a different"
                + " fingerprint.",
            "R-DIST-24",
            "R-DIST-20")
        .site("ae.lock", lockOf("fixture.earthworks", fp("earthworks12")))
        .storedJar("earthworks12")
        .run("component", "add", "fixture.earthworks", "--version", "1.2.0", "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .prints("unchanged: fixture.earthworks\n");
  }

  private static void lockedJarCases(String bedrock, String dist, String bedrockOnly) {
    new Case(
            "restore-missing-jar",
            "The lock names the component as chosen, but the site lost its jar: the jar is fetched,"
                + " checked and stored again, and the component is met as added.",
            "R-DIST-24",
            "R-DIST-31")
        .site("ae.lock", bedrockOnly)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
    new Case(
            "restore-mismatched-jar",
            "The file at the jar's path has other bytes than the lock's fingerprint: the jar is"
                + " fetched and replaces it.",
            "R-DIST-24",
            "R-DIST-31")
        .site("ae.lock", bedrockOnly)
        .site(jarPath("bedrock"), "damaged\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(bedrockOnly, jarPath("bedrock"), "ae.lock");
    new Case(
            "locked-other",
            "The lock names the component with another fingerprint. The run is refused and the lock"
                + " is never changed for a component it names.",
            "R-DIST-25",
            "R-DIST-30")
        .site("ae.lock", lockOf(bedrock, fp("earthworks19")))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(component("locked", bedrock));
  }

  private static void missingIndexEntryCases(String bedrock, String dist) throws Exception {
    new Case("unknown-component", "An id the index does not list.", "R-DIST-21", "R-DIST-30")
        .run("component", "add", "fixture.nothing", "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(component("unknown_component", "fixture.nothing"));
    new Case(
            "unknown-version", "A version the index does not list for an id it lists.", "R-DIST-21")
        .run("component", "add", bedrock, "--version", "9.9.9", "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(component("unknown_version", bedrock));
    var dangling = new LinkedHashMap<String, List<String[]>>();
    dangling.put("fixture.earthworks", versions("1.0.0", "ghost"));
    indexed(
        new Case(
                "unknown-dependency",
                "The jar requires fixture.ghost, which the index does not list. The first jar was"
                    + " fetched, nothing is stored, and the finding names the required id.",
                "R-DIST-22",
                "R-DIST-30",
                "R-DIST-39")
            .run("component", "add", "fixture.earthworks", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("ghost"))
            .refused(component("unknown_component", "fixture.ghost")),
        bytes(indexOf(dangling, "0", "1")));
  }

  // The findings in the order of the registry's: code, cause, place, then named part.
  private static Found[] ordered(Found... found) {
    Found[] copy = found.clone();
    Arrays.sort(
        copy,
        Comparator.comparing(Found::code)
            .thenComparing(Found::cause)
            .thenComparing(f -> f.place() == null ? "" : f.place())
            .thenComparing(Found::message));
    return copy;
  }

  private static void dependencySelectionCases(String dist) throws Exception {
    var apexOnly = new LinkedHashMap<String, List<String[]>>();
    apexOnly.put("fixture.apex", versions("1.0.0", "apex"));
    apexOnly.put("fixture.left", versions("1.0.0", "left"));
    indexed(
        new Case(
                "unknown-dependency-after-listed",
                "fixture.apex requires fixture.left, which the index lists, and then fixture.right, which it does not. The unlisted one is refused as soon as the jar of fixture.apex is checked, before any request for fixture.left, whose jar the host does not serve.",
                "R-DIST-13",
                "R-DIST-15",
                "R-DIST-22")
            .removed(servedPath("left"))
            .run("component", "add", "fixture.apex", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("apex"))
            .refused(component("unknown_component", "fixture.right")),
        bytes(indexOf(apexOnly, "0", "1")));

    var patch = new LinkedHashMap<String, List<String[]>>();
    patch.put("fixture.earthworks", versions("1.10.2", "earthworks19", "1.10.10", "earthworks110"));
    indexed(
        new Case(
                "add-highest-patch",
                "Two versions that differ only in the patch number: 1.10.10 is higher than 1.10.2, though not as text.",
                "R-DIST-20")
            .run("component", "add", "fixture.earthworks", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("earthworks110"))
            .prints(addedLine("fixture.earthworks", "earthworks110"))
            .wrote(
                lockOf("fixture.earthworks", fp("earthworks110")),
                jarPath("earthworks110"),
                "ae.lock"),
        bytes(indexOf(patch, "0", "1")));
    var major = new LinkedHashMap<String, List<String[]>>();
    major.put("fixture.earthworks", versions("2.0.0", "earthworks110", "1.9.0", "earthworks19"));
    indexed(
        new Case(
                "add-highest-major",
                "Two versions that differ in the major number: 2.0.0 is higher than 1.9.0, whatever their minor numbers are.",
                "R-DIST-20")
            .run("component", "add", "fixture.earthworks", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("earthworks110"))
            .prints(addedLine("fixture.earthworks", "earthworks110"))
            .wrote(
                lockOf("fixture.earthworks", fp("earthworks110")),
                jarPath("earthworks110"),
                "ae.lock"),
        bytes(indexOf(major, "0", "1")));
  }

  private static void registryConflictCases(String dist) throws Exception {
    new Case(
            "pack-shared-family",
            "A signed block pack declares minecraft:chest, which a locked pack declares too. The registry would refuse both packs, so the run is refused with a finding at each jar and nothing is written.",
            "R-DIST-29",
            "R-DIST-30")
        .site("ae.lock", lockOf("fixture.storage", fp("storage")))
        .storedJar("storage")
        .run("component", "add", "fixture.chests", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("chests"))
        .refused(ordered(family("chests"), family("storage")));

    new Case(
            "pack-shared-family-after-finding",
            "The lock already has a finding of the registry (fixture.mislabeled names a jar of another id). The block pack checks run only once the lock and its components have none, so the colliding pack adds no finding and the run goes on.",
            "R-DIST-29")
        .site(
            "ae.lock",
            lockOf("fixture.storage", fp("storage"), "fixture.mislabeled", fp("bedrock")))
        .storedJar("storage")
        .storedJar("bedrock")
        .run("component", "add", "fixture.chests", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("chests"))
        .prints(addedLine("fixture.chests", "chests"))
        .wrote(
            lockOf(
                "fixture.storage",
                fp("storage"),
                "fixture.mislabeled",
                fp("bedrock"),
                "fixture.chests",
                fp("chests")),
            jarPath("chests"),
            "ae.lock");

    var twice = new LinkedHashMap<String, List<String[]>>();
    twice.put("fixture.apex", versions("1.0.0", "apex"));
    twice.put("fixture.left", versions("1.0.0", "bedrock"));
    twice.put("fixture.right", versions("1.0.0", "bedrock"));
    indexed(
        new Case(
                "jar-id-differs-twice",
                "Two ids that the index lists with one jar, both reached by the walk: the registry's wrong_id is given for each, at the one place, and both are shown.",
                "R-DIST-29")
            .run("component", "add", "fixture.apex", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("apex"), request("bedrock"), request("bedrock"))
            .refused(
                ordered(
                    loaded("wrong_id", "fixture.left", "bedrock"),
                    loaded("wrong_id", "fixture.right", "bedrock"))),
        bytes(indexOf(twice, "0", "1")));
  }

  private static void localFileRefusalCases() {
    new Case(
            "file-locked-other",
            "A jar given with --file whose id the lock names with another fingerprint is refused as"
                + " locked: the lock is never changed for a component it names.",
            "R-DIST-25",
            "R-DIST-34")
        .site("ae.lock", lockOf("fixture.earthworks", fp("earthworks19")))
        .storedJar("earthworks19")
        .site("new.jar", JARS.get("earthworks110"))
        .run("component", "add", "--file", "new.jar")
        .refused(component("locked", "fixture.earthworks"));
    new Case(
            "file-two-refused",
            "Two jars that each require a component the lock lacks: both findings are given, in the"
                + " order of the registry, placed at their jars.",
            "R-DIST-29")
        .site("transport.jar", JARS.get("transport"))
        .site("left.jar", JARS.get("left"))
        .run("component", "add", "--file", "transport.jar", "--file", "left.jar")
        .refused(
            ordered(
                unmet("fixture.infrastructure", "fixture.transport", "transport"),
                unmet("fixture.base", "fixture.left", "left")));
  }

  private static void localFileLockCases(String bedrock) {
    String existingLock = lockOf(bedrock, fp("bedrock"), "fixture.base", fp("base"));
    String lockWithLeft =
        lockOf(bedrock, fp("bedrock"), "fixture.base", fp("base"), "fixture.left", fp("left"));
    new Case(
            "file-mixed",
            "Three jars from disk: the first and the last are in the lock already and met as"
                + " unchanged, the one between them is added. The lines come in the order of the"
                + " command line.",
            "R-DIST-34",
            "R-DIST-37")
        .site("ae.lock", existingLock)
        .storedJar("bedrock")
        .storedJar("base")
        .site("bedrock.jar", JARS.get("bedrock"))
        .site("left.jar", JARS.get("left"))
        .site("base.jar", JARS.get("base"))
        .run(
            "component", "add", "--file", "bedrock.jar", "--file", "left.jar", "--file", "base.jar")
        .prints(
            "unchanged: "
                + bedrock
                + "\n"
                + addedLine("fixture.left", "left")
                + "unchanged: fixture.base\n")
        .wrote(lockWithLeft, jarPath("left"), "ae.lock");
    new Case(
            "file-mixed-json",
            "The same run as a JSON stream: started lists the files in the order given, finished"
                + " lists the unchanged ids in the order met.",
            "R-DIST-34",
            "R-DIST-36")
        .site("ae.lock", existingLock)
        .storedJar("bedrock")
        .storedJar("base")
        .site("bedrock.jar", JARS.get("bedrock"))
        .site("left.jar", JARS.get("left"))
        .site("base.jar", JARS.get("base"))
        .run(
            "--json",
            "component",
            "add",
            "--file",
            "bedrock.jar",
            "--file",
            "left.jar",
            "--file",
            "base.jar")
        .prints(
            startedFiles("bedrock.jar", "left.jar", "base.jar")
                + finished(
                    addedJson("fixture.left", "left"), "\"" + bedrock + "\",\"fixture.base\""))
        .wrote(lockWithLeft, jarPath("left"), "ae.lock");
    new Case(
            "file-restored",
            "A jar given with --file that the lock names, but whose file the site lost: it is"
                + " stored again and met as added.",
            "R-DIST-34",
            "R-DIST-31")
        .site("ae.lock", lockOf(bedrock, fp("bedrock")))
        .site("bedrock.jar", JARS.get("bedrock"))
        .run("component", "add", "--file", "bedrock.jar")
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(lockOf(bedrock, fp("bedrock")), jarPath("bedrock"), "ae.lock");
  }

  private static void indexEncodingCases(String bedrock, String dist, byte[] baseIndex)
      throws Exception {
    new Case(
            "signature-crlf",
            "The signature followed by a carriage return and a line feed.",
            "R-DIST-5")
        .served("index.json.sig", sign(primary, baseIndex) + "\r\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    byte[] notUtf8 = new byte[] {'{', '}', '\n', (byte) 0xff};
    indexed(
        new Case(
                "index-not-utf8",
                "A signed index with a byte that is not UTF-8 is not a value. The signature is"
                    + " checked over the bytes served, not over text decoded from them.",
                "R-DIST-3")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(index("not_a_value", HOST)),
        notUtf8);
  }

  private static void unfinishedResponseCases(String bedrock, String dist) {
    new Case(
            "signature-endless",
            "The host answers index.json.sig with its bytes and then goes on without end: the run"
                + " reads 130 bytes at most and refuses the signature.",
            "R-DIST-5")
        .endless("index.json.sig")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    new Case(
            "index-endless",
            "The host answers index.json without end: the run stops at 1,048,577 bytes and refuses"
                + " it as too large.",
            "R-DIST-18")
        .endless("index.json")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX)
        .refused(index("too_large", HOST));
    new Case(
            "index-hangs",
            "The host accepts the request for index.json and never answers: the run ends as an I/O"
                + " failure with a time-out.",
            "R-DIST-40")
        .hangs("index.json")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX)
        .ioFailure(
            "http://127.0.0.1:{port}/index.json", "requesting the server failed: TimeoutException");
    new Case(
            "jar-hangs",
            "The host never answers the request for a jar: the same time-out, with nothing"
                + " written.",
            "R-DIST-40")
        .hangs(servedPath("bedrock"))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .ioFailure(
            "http://127.0.0.1:{port}/" + servedPath("bedrock"),
            "requesting the server failed: TimeoutException");
  }

  private static void connectionRetryCases(String bedrock, String dist) {
    new Case(
            "connection-closed-twice",
            "The host reads the request for index.json and closes the connection with no status"
                + " line, both times: the same GET is sent once more and not a third time, and the"
                + " run ends as an I/O failure.",
            "R-DIST-15",
            "R-DIST-17")
        .closes("index.json", 2)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, INDEX)
        .ioFailure(
            "http://127.0.0.1:{port}/index.json", "requesting the server failed: SocketException");
    new Case(
            "connection-closed-once",
            "The host closes the connection of the first request for index.json with no status line"
                + " and answers the second: the run goes on, with the requests of a run that was"
                + " never interrupted after the repeated one.",
            "R-DIST-15",
            "R-DIST-17")
        .closes("index.json", 1)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, INDEX, SIGNATURE, request("bedrock"))
        .prints(addedLine(bedrock, "bedrock"))
        .wrote(lockOf(bedrock, fp("bedrock")), jarPath("bedrock"), "ae.lock");
  }

  // The index with spaces after the line feed that ends it, up to a length.
  private static byte[] padded(byte[] index, int length) {
    byte[] out = Arrays.copyOf(index, length);
    Arrays.fill(out, index.length, length, (byte) ' ');
    return out;
  }

  private static void optionSyntaxCases(String bedrock, String dist) {
    new Case("usage-second-id", "A repeated id is an unexpected argument.", "R-DIST-7", "R-DIST-10")
        .run("component", "add", bedrock, bedrock, "--distribution", dist)
        .usage("unexpected_argument")
        .reads("`" + bedrock + "` is given twice.", "Give it once.");
    new Case(
            "usage-distribution-twice",
            "--distribution twice is an unexpected argument.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--distribution", dist)
        .usage("unexpected_argument")
        .givenTwice("--distribution");
    new Case(
            "usage-version-twice",
            "--version twice is an unexpected argument.",
            "R-DIST-7",
            "R-DIST-10")
        .run(
            "component",
            "add",
            bedrock,
            "--distribution",
            dist,
            "--version",
            "1.0.0",
            "--version",
            "1.0.0")
        .usage("unexpected_argument")
        .givenTwice("--version");
    new Case(
            "usage-version-twice-without-value",
            "A second --version with no word after it is an unexpected argument, not a missing option.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--version", "1.0.0", "--version")
        .usage("unexpected_argument")
        .givenTwice("--version");
    new Case(
            "usage-distribution-without-value",
            "--distribution with no word after it is a missing option.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", bedrock, "--distribution")
        .missing("add <file> after --distribution")
        .needsValue("--distribution", "<file>");
    new Case(
            "usage-version-without-value",
            "--version with no word after it is a missing option.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--version")
        .missing("add <version> after --version")
        .needsValue("--version", "<version>");
    new Case(
            "usage-file-without-value",
            "--file with no word after it is a missing option.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", "--file")
        .missing("add <jar> after --file")
        .needsValue("--file", "<jar>");
    new Case(
            "usage-unknown-option", "An option the command does not take.", "R-DIST-7", "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--force")
        .usage("unknown_option")
        .noOption("--force");
  }

  private static void argumentCombinationCases(String bedrock, String dist) {
    new Case(
            "usage-id-and-file",
            "An id and --file together are an unexpected argument.",
            "R-DIST-8",
            "R-DIST-10")
        .run("component", "add", bedrock, "--file", "bedrock.jar")
        .usage("unexpected_argument")
        .bothForms("`" + bedrock + "` does not go with `--file`.");
    new Case(
            "usage-file-and-distribution",
            "--file with --distribution is an unexpected argument.",
            "R-DIST-8",
            "R-DIST-10")
        .run("component", "add", "--file", "bedrock.jar", "--distribution", dist)
        .usage("unexpected_argument")
        .bothForms("`--distribution` does not go with `--file`.");
    new Case(
            "usage-file-and-version",
            "--file with --version is an unexpected argument.",
            "R-DIST-8",
            "R-DIST-10")
        .run("component", "add", "--file", "bedrock.jar", "--version", "1.0.0")
        .usage("unexpected_argument")
        .bothForms("`--version` does not go with `--file`.");
    new Case(
            "usage-nothing-to-add",
            "Neither an id nor --file is a missing option.",
            "R-DIST-8",
            "R-DIST-10")
        .run("component", "add")
        .missing("add a component id or --file <jar>")
        .nothingToAdd();
    new Case(
            "usage-id-without-distribution",
            "An id with no --distribution is a missing option.",
            "R-DIST-8",
            "R-DIST-10")
        .run("component", "add", bedrock)
        .missing("add --distribution <file>")
        .reads(
            "`ae component add` needs `--distribution <file>`.",
            "Write `ae component add " + bedrock + " --distribution <file>`.");
    new Case("usage-invalid-id", "A word that is not a component id.", "R-DIST-9", "R-DIST-10")
        .run("component", "add", "Fixture.Bedrock", "--distribution", dist)
        .usage("invalid_value")
        .badId("Fixture.Bedrock");
    new Case("usage-invalid-version", "A version with two numbers.", "R-DIST-9", "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--version", "1.0")
        .usage("invalid_value")
        .badVersion("1.0");
    new Case(
            "usage-version-leading-zero", "A version with a leading zero.", "R-DIST-9", "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--version", "01.0.0")
        .usage("invalid_value")
        .badVersion("01.0.0");
    new Case(
            "usage-option-as-value",
            "--version takes the next word as its value, whatever it is, so --distribution here is a bad version and not an option.",
            "R-DIST-7",
            "R-DIST-9",
            "R-DIST-10")
        .run("component", "add", bedrock, "--version", "--distribution", dist)
        .usage("invalid_value")
        .needsValue("--version", "<version>");
    new Case(
            "usage-help-as-value",
            "--version takes --help as its value, so the line is a bad version and not a request for help.",
            "R-DIST-9",
            "R-DIST-10")
        .run("component", "add", bedrock, "--distribution", dist, "--version", "--help")
        .usage("invalid_value")
        .badVersion("--help");
  }

  private static void usagePrecedenceCases(String bedrock, String dist) {
    new Case(
            "usage-earliest-word-id",
            "A bad id before an unknown option: the earliest word decides.",
            "R-DIST-7",
            "R-DIST-9",
            "R-DIST-10")
        .run("component", "add", "Bad.Id", "--force")
        .usage("invalid_value")
        .badId("Bad.Id");
    new Case(
            "usage-earliest-word-option",
            "An unknown option before a bad id: the earliest word decides.",
            "R-DIST-7",
            "R-DIST-9",
            "R-DIST-10")
        .run("component", "add", "--force", "Bad.Id")
        .usage("unknown_option")
        .noOption("--force");
    new Case(
            "usage-second-id-invalid",
            "A second id outside the component id form is an invalid value.",
            "R-DIST-7",
            "R-DIST-10")
        .run("component", "add", bedrock, "Bad.Id", "--distribution", dist)
        .usage("invalid_value")
        .badId("Bad.Id");
    new Case(
            "usage-json",
            "A usage error with --json prints the line on standard error and no event.",
            "R-DIST-10")
        .run("--json", "component", "add")
        .missing("add a component id or --file <jar>");
    new Case(
            "usage-before-lock",
            "A usage error with a lock the registry refuses: the usage error comes first.",
            "R-DIST-10",
            "R-DIST-13")
        .site("ae.lock", "[\n")
        .run("component", "add")
        .missing("add a component id or --file <jar>")
        .nothingToAdd();
    new Case("usage-component-alone", "ae component with no word after it.", "R-DIST-11")
        .run("component")
        .usage("missing_command")
        .reads(
            "`ae component` needs a command after it.",
            "Write `ae component` and then `add` or `remove`.");
    new Case(
            "usage-component-unknown",
            "ae component followed by a word that is none of its commands.",
            "R-DIST-11")
        .run("component", "take", bedrock)
        .usage("unknown_command")
        .reads(
            "`ae component` has no command `take`.", "Run `ae component --help` for the commands.");
  }

  private static void helpCases() {
    new Case(
            "help-add",
            "The help of ae component add: both usage lines, then the options.",
            "R-DIST-12")
        .run("component", "add", "--help")
        .prints(
            "Usage: ae component add <id> [<id> ...] --distribution <file>\n"
                + "                        [--version <version>] [--replace] [--help]\n"
                + "       ae component add --file <jar> [--file <jar> ...] [--replace] [--help]\n"
                + "Adds components and their requirements to the world's lock.\n"
                + "      --distribution <file>   The distribution file: where the index is hosted\n"
                + "                                and the public keys that sign it.\n"
                + "      --version <version>     Pin one id to MAJOR.MINOR.PATCH. Otherwise prefer\n"
                + "                                the highest compatible releases.\n"
                + "      --file <jar>            Add this jar from disk, with no index and no\n"
                + "                                signature. Given once for each jar.\n"
                + "      --replace               Allow new pins for the named ids or supplied\n"
                + "                                jars. Include all components that must move\n"
                + "                                together.\n"
                + "      --help                  Print this help, and run nothing. Not with --json.\n"
                + "\n"
                + "Example:\n"
                + "  ae component add sample.chime --distribution distribution.json\n");
    new Case("help-component", "The help of ae component lists its commands.", "R-DIST-12")
        .run("component", "--help")
        .prints(
            "Usage: ae component COMMAND [--help]\n"
                + "Adds components to the world's lock or removes them from it.\n"
                + "      --help   Print this help, and run nothing. Not with --json.\n"
                + "Commands:\n"
                + "  add     Adds components and their requirements to the world's lock.\n"
                + "  remove  Removes components from the world's lock and deletes no files.\n"
                + "\n"
                + "Example:\n"
                + "  ae component add sample.chime --distribution distribution.json\n");
  }

  private static void removalCases(String bedrock) {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    new Case(
            "remove-one",
            "ae component remove takes one component out of the lock. The jar stays, nothing"
                + " else is written and no host is asked.",
            "R-DIST-53")
        .site("ae.lock", lockOf(bedrock, fp("bedrock"), kit, fp("kit-bare")))
        .storedJar("bedrock")
        .storedJar("kit-bare")
        .run("component", "remove", bedrock)
        .prints("removed: " + bedrock + " " + fp("bedrock") + "\n")
        .wrote(lockOf(kit, fp("kit-bare")), "ae.lock");
    new Case(
            "remove-together",
            "fixture.twin requires fixture.kit, and both go in one run, each with its library.",
            "R-DIST-53")
        .site("ae.lock", lockWithTwin(bedrock))
        .storedJar("bedrock")
        .storedJar("kit")
        .storedJar("twin")
        .library(carried("kit"), CARRIED.get("kit"))
        .run("component", "remove", twin, kit)
        .prints(
            "removed: "
                + kit
                + " "
                + fp("kit")
                + "\nremoved: "
                + twin
                + " "
                + fp("twin")
                + "\n"
                + removedLine(kit, "kit")
                + removedLine(twin, "twin"))
        .wrote(lockOf(bedrock, fp("bedrock")), "ae.lock");
    new Case(
            "remove-json",
            "The removal of one component with its library as a JSON stream.",
            "R-DIST-53")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .library(carried("kit"), CARRIED.get("kit"))
        .run("--json", "component", "remove", kit)
        .prints(
            startedRemoval(kit)
                + "{\"event\":\"finished\",\"left\":[],\"libraries\":[{\"from\":\""
                + libraryEntry("kit")
                + "\",\"id\":\""
                + kit
                + "\"}],\"removed\":["
                + addedJson(kit, "kit")
                + "]}\n")
        .wrote(lockOf(), "ae.lock");
    refusedRemovalCases(bedrock);
    removalSyntaxCases();
  }

  /// A lock of both components that carry a library, and of one that carries none.
  private static String lockWithTwin(String bedrock) {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    return lockText(
        Map.of(kit, fp("kit"), twin, fp("twin"), bedrock, fp("bedrock")),
        Map.of(kit, libraryEntry("kit"), twin, libraryEntry("twin")));
  }

  private static void refusedRemovalCases(String bedrock) {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    new Case(
            "remove-refused",
            "One id the lock does not name beside one that a component that stays requires and its"
                + " library uses: every reason is reported and the lock stays.",
            "R-DIST-54")
        .site("ae.lock", lockWithTwin(bedrock))
        .storedJar("bedrock")
        .storedJar("kit")
        .storedJar("twin")
        .library(carried("kit"), CARRIED.get("kit"))
        .run("component", "remove", kit, "fixture.absent")
        .refused(
            kept("unknown_component", "fixture.absent", null, null),
            usedBy(twin, "twin", kit),
            requiredBy(twin, kit));
    new Case(
            "remove-refused-json",
            "A component that a staying one requires, refused as a JSON stream.",
            "R-DIST-54")
        .site("ae.lock", lockOf(kit, fp("kit-bare"), twin, fp("twin")))
        .storedJar("kit-bare")
        .storedJar("twin")
        .run("--json", "component", "remove", kit)
        .refusedJson(startedRemoval(kit), requiredBy(twin, kit));
  }

  private static void removalSyntaxCases() {
    String kit = "fixture.kit";
    new Case("usage-remove-nothing", "ae component remove with no id.", "R-DIST-10")
        .run("component", "remove")
        .missing("add a component id")
        .reads("`ae component remove` needs `<id>`.", "Write `ae component remove <id>`.");
    new Case("usage-remove-twice", "One id given twice to ae component remove.", "R-DIST-10")
        .run("component", "remove", kit, kit)
        .usage("unexpected_argument")
        .givenTwice(kit);
    new Case(
            "usage-remove-option",
            "An option of ae component add that ae component remove does not take.",
            "R-DIST-10")
        .run("component", "remove", kit, "--replace")
        .usage("unknown_option")
        .reads(
            "`ae component remove` has no option `--replace`.",
            "Run `ae component remove --help` for its options.");
    new Case("help-remove", "The help of ae component remove.", "R-DIST-12")
        .run("component", "remove", "--help")
        .prints(
            "Usage: ae component remove <id> [<id> ...] [--help]\n"
                + "Removes components from the world's lock and deletes no files.\n"
                + "      --help   Print this help, and run nothing. Not with --json.\n"
                + "\n"
                + "Example:\n"
                + "  ae component remove sample.chime\n");
  }

  private static String startedRemoval(String id) {
    return "{\"command\":\"component remove\",\"event\":\"started\",\"ids\":[\"" + id + "\"]}\n";
  }

  /// A component that stays in the lock, with the reason in place of the cause when there is one.
  private static Found kept(String cause, String id, String place, String reason) {
    return new Found(
        "AE8030",
        cause,
        place,
        "The component "
            + id
            + " cannot be removed"
            + (reason == null ? ": " + cause + "." : ". " + reason),
        id);
  }

  /// The refusal for the library of a component that stays, which came with this jar.
  private static Found usedBy(String other, String jar, String id) {
    return kept(
        "used",
        id,
        LIBRARIES + carried(jar) + "/library.json",
        "The locked library "
            + other
            + " uses "
            + id
            + ". Remove "
            + other
            + " in the same command, or keep "
            + id
            + ".");
  }

  private static Found requiredBy(String other, String id) {
    return kept(
        "required",
        id,
        null,
        "The locked component "
            + other
            + " requires "
            + id
            + ". Remove both in one command, or keep "
            + id
            + ".");
  }

  private static void configCases(String bedrock) {
    new Case(
            "config-not-a-value",
            "A distribution file that is not a JSON text: refused, named and placed by the file as written, and no request is sent.",
            "R-DIST-1",
            "R-DIST-39")
        .config("bad.json", "{\"index\": \n")
        .run("component", "add", bedrock, "--distribution", "{config}/bad.json")
        .refused(config("config_not_a_value", "{config}/bad.json"));
    new Case(
            "config-invalid-members",
            "A distribution file with no key does not match its schema.",
            "R-DIST-2")
        .config("bad.json", "{\"index\": \"http://127.0.0.1:{port}/\", \"keys\": []}\n")
        .run("component", "add", bedrock, "--distribution", "{config}/bad.json")
        .refused(config("config_invalid_members", "{config}/bad.json"));
    new Case(
            "config-small-order-key",
            "A distribution file that lists the all-zero key, an encoding of a point of small order, does not match its schema: refused before any request, since a signature under that key needs no private key.",
            "R-DIST-2")
        .config("bad.json", distribution("http://127.0.0.1:{port}/", "0".repeat(64)))
        .run("component", "add", bedrock, "--distribution", "{config}/bad.json")
        .refused(config("config_invalid_members", "{config}/bad.json"));
    new Case(
            "config-index-without-slash",
            "An address that does not end in a slash does not match the schema.",
            "R-DIST-2")
        .config("bad.json", distribution("http://127.0.0.1:{port}", "a".repeat(64)))
        .run("component", "add", bedrock, "--distribution", "{config}/bad.json")
        .refused(config("config_invalid_members", "{config}/bad.json"));
    new Case(
            "config-missing",
            "A distribution file that cannot be read is an I/O failure at its path, with exit status 4.",
            "R-DIST-35",
            "R-DIST-38")
        .run("component", "add", bedrock, "--distribution", "{config}/missing.json")
        .ioFailure("{config}/missing.json", "reading the file failed: NoSuchFileException");
    new Case(
            "config-refused-json",
            "A distribution file refused, as a JSON stream: the finding carries its place.",
            "R-DIST-36",
            "R-DIST-39")
        .config("bad.json", "{\"index\": \n")
        .run("--json", "component", "add", bedrock, "--distribution", "{config}/bad.json")
        .refusedJson(started(bedrock), config("config_not_a_value", "{config}/bad.json"));
  }

  private static void httpStatusCases(String bedrock, String dist) {
    new Case(
            "index-unavailable",
            "The host answers index.json with 404. The finding is named by the address, and no"
                + " other request is sent.",
            "R-DIST-16",
            "R-DIST-39")
        .removed("index.json")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX)
        .refused(index("unavailable", HOST));
    new Case(
            "index-status",
            "The host answers index.json with 500: any status but 200 is unavailable.",
            "R-DIST-16")
        .status("index.json", 500)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX)
        .refused(index("unavailable", HOST));
    new Case(
            "index-redirect",
            "A redirect to a path the host serves is not followed: the host receives one request.",
            "R-DIST-16")
        .redirect("index.json", 302, "/index.json.sig")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX)
        .refused(index("unavailable", HOST));
    new Case(
            "signature-status",
            "The host answers index.json.sig with 500: the index is unsigned, whatever the status.",
            "R-DIST-16")
        .status("index.json.sig", 500)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("unsigned", HOST));
    new Case(
            "jar-status",
            "The host answers a jar with 503: unavailable, whatever the status.",
            "R-DIST-16")
        .status(servedPath("bedrock"), 503)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(component("unavailable", bedrock));
    new Case(
            "signature-unavailable",
            "The host answers index.json.sig with 404: the index is unsigned.",
            "R-DIST-16")
        .removed("index.json.sig")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("unsigned", HOST));
    new Case(
            "jar-unavailable",
            "The host does not serve a jar the index lists, with an AE8020 finding named by the"
                + " component.",
            "R-DIST-16",
            "R-DIST-30")
        .removed(servedPath("bedrock"))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(component("unavailable", bedrock));
  }

  private static void connectionRefusedCases(String bedrock, String dist) {
    new Case(
            "connection-refused",
            "Nothing listens at the address: an I/O failure at the address requested, with exit"
                + " status 4.",
            "R-DIST-17",
            "R-DIST-38")
        .config("distribution.json", distribution("http://127.0.0.1:{closed}/", "a".repeat(64)))
        .run("component", "add", bedrock, "--distribution", dist)
        .ioFailure(
            "http://127.0.0.1:{closed}/index.json",
            "requesting the server failed: ConnectException");
    Case json =
        new Case(
                "connection-refused-json",
                "The same I/O failure as a JSON stream.",
                "R-DIST-36",
                "R-DIST-17")
            .config("distribution.json", distribution("http://127.0.0.1:{closed}/", "a".repeat(64)))
            .run("--json", "component", "add", bedrock, "--distribution", dist)
            .prints(
                started(bedrock)
                    + "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\"requesting"
                    + " the server failed:"
                    + " ConnectException\",\"path\":\"http://127.0.0.1:{closed}/index.json\"}}\n");
    json.exit = 4;
  }

  private static void indexReadAndSignatureCases(String bedrock, String dist, byte[] baseIndex)
      throws Exception {
    byte[] over = padded(baseIndex, 1_048_577);
    indexed(
        new Case(
                "index-over-limit",
                "An index of 1,048,577 bytes is refused as too large before it is verified or read,"
                    + " and the signature is not requested.",
                "R-DIST-18")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX)
            .refused(index("too_large", HOST)),
        over);

    new Case(
            "signature-wrong-key",
            "The index is signed, but by a key the distribution file does not list.",
            "R-DIST-6",
            "R-DIST-39")
        .config("distribution.json", distribution(HOST, publicKey(stranger)))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    byte[] tampered =
        new String(baseIndex, StandardCharsets.UTF_8)
            .replace("\"1.2.0\"", "\"1.2.1\"")
            .getBytes(StandardCharsets.UTF_8);
    new Case(
            "signature-tampered",
            "The host serves an index that differs from the one the signature covers by one"
                + " character.",
            "R-DIST-6")
        .served("index.json", tampered)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    String good = sign(primary, baseIndex);
    new Case("signature-uppercase", "The signature in uppercase hexadecimal digits.", "R-DIST-5")
        .served("index.json.sig", good.toUpperCase() + "\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    new Case("signature-no-line-feed", "The signature with no line feed after it.", "R-DIST-5")
        .served("index.json.sig", good)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    new Case(
            "signature-extra-bytes",
            "The signature followed by a second line feed, however well it would verify.",
            "R-DIST-5")
        .served("index.json.sig", good + "\n\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
  }

  private static void indexValidationCases(String bedrock, String dist) throws Exception {
    byte[] notJson = bytes("this is not json\n");
    new Case(
            "signature-before-parse",
            "An index that is not JSON and that no listed key signed: the signature is refused"
                + " first.",
            "R-DIST-19",
            "R-DIST-13")
        .served("index.json", notJson)
        .served("index.json.sig", sign(stranger, notJson) + "\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refused(index("bad_signature", HOST));
    indexed(
        new Case(
                "index-not-json",
                "An index that is not JSON, signed by a listed key.",
                "R-DIST-3",
                "R-DIST-19")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(index("not_a_value", HOST)),
        notJson);
    indexed(
        new Case(
                "index-duplicate-key",
                "A signed index that is a JSON text but not a value, because it repeats a key.",
                "R-DIST-3")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(index("not_a_value", HOST)),
        bytes("{\"format\": 1, \"components\": {}, \"components\": {}}\n"));
    indexed(
        new Case(
                "index-other-format",
                "A signed index of another format number does not match the schema.",
                "R-DIST-4")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(index("invalid_members", HOST)),
        bytes(indexText(String.valueOf(JARS.get("bedrock").length), "2")));
    indexed(
        new Case(
                "index-size-out-of-range",
                "A signed index that gives a jar a length above 134,217,728.",
                "R-DIST-4")
            .run("component", "add", bedrock, "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(index("invalid_members", HOST)),
        bytes(indexText("134217729", "1")));
  }

  private static void downloadedJarCases(String bedrock, String dist) {
    byte[] truncated = Arrays.copyOf(JARS.get("bedrock"), 100);
    new Case(
            "jar-wrong-size",
            "A jar shorter than the index says. Its fingerprint is wrong too, but the length is"
                + " checked first.",
            "R-DIST-26",
            "R-DIST-30")
        .served(servedPath("bedrock"), truncated)
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(component("wrong_size", bedrock));
    new Case(
            "jar-longer-than-listed",
            "A jar one byte longer than the index says is refused on its length too.",
            "R-DIST-26")
        .served(
            servedPath("bedrock"),
            Arrays.copyOf(JARS.get("bedrock"), JARS.get("bedrock").length + 1))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(component("wrong_size", bedrock));
    new Case(
            "jar-fingerprint-mismatch",
            "A jar of the right length with one byte changed.",
            "R-DIST-27")
        .served(servedPath("bedrock"), flipped(JARS.get("bedrock")))
        .run("component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(component("fingerprint_mismatch", bedrock));
    new Case(
            "jar-not-a-zip",
            "The index lists bytes that are not a zip file, with the right length and fingerprint.",
            "R-DIST-28")
        .run("component", "add", "fixture.broken", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("broken"))
        .refused(component("not_a_component", "fixture.broken"));
    new Case(
            "jar-id-differs",
            "The index lists the jar of fixture.bedrock as fixture.mislabeled. The registry's check"
                + " of the new lock refuses it as wrong_id, placed at the jar, and nothing is"
                + " written.",
            "R-DIST-29",
            "R-DIST-30")
        .run("component", "add", "fixture.mislabeled", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("bedrock"))
        .refused(loaded("wrong_id", "fixture.mislabeled", "bedrock"));
    new Case(
            "later-jar-fails",
            "The second jar of a walk does not match its fingerprint. The first was fetched, and"
                + " nothing is stored and no lock is written.",
            "R-DIST-27",
            "R-DIST-30")
        .served(servedPath("infrastructure"), flipped(JARS.get("infrastructure")))
        .run("component", "add", "fixture.transport", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("transport"), request("infrastructure"))
        .refused(component("fingerprint_mismatch", "fixture.infrastructure"));
  }

  private static byte[] flipped(byte[] jar) {
    byte[] out = jar.clone();
    out[10] ^= 1;
    return out;
  }

  private static void lockCases(String bedrock, String dist) {
    new Case(
            "lock-changed-during",
            "A person edits ae.lock while the second of two jars is downloading. Just before the"
                + " lock is moved into place its bytes differ from those read at the start, so the"
                + " run writes no ae.lock and is refused, named by the first component it met.",
            "R-DIST-41")
        .during(servedPath("bedrock"), "ae.lock", lockOf("acme.first", "sha256:" + "7".repeat(64)))
        .run("component", "add", "fixture.earthworks", "--version", "1.2.0", "--distribution", dist)
        .requests(INDEX, SIGNATURE, request("earthworks12"), request("bedrock"))
        .refused(component("lock_changed", "fixture.earthworks"));
    new Case(
            "lock-not-a-value",
            "A lock that is not a JSON text is refused with the registry's finding before the"
                + " distribution file is read.",
            "R-DIST-14")
        .site("ae.lock", "[\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .refused(lockFile("not_a_value"));
    new Case(
            "lock-invalid-members",
            "A lock with no libraries member does not match its schema.",
            "R-DIST-14")
        .site("ae.lock", "{\"components\": {}}\n")
        .run("component", "add", bedrock, "--distribution", dist)
        .refused(lockFile("invalid_members"));
    new Case(
            "lock-before-config",
            "A refused lock and a distribution file that cannot be read: the lock is refused"
                + " first.",
            "R-DIST-13",
            "R-DIST-14")
        .site("ae.lock", "[\n")
        .run("component", "add", bedrock, "--distribution", "{config}/missing.json")
        .refused(lockFile("not_a_value"));
  }

  private static void installLocalDependencies() {
    new Case(
            "file-add",
            "Three jars from disk, in an order that is not the lock's: no request, no distribution file, ids from the component.json of each jar, jars stored in the order given, and the lock in code point order.",
            "R-DIST-31",
            "R-DIST-32",
            "R-DIST-33",
            "R-DIST-34")
        .site("transport.jar", JARS.get("transport"))
        .site("earthworks.jar", JARS.get("earthworks19"))
        .site("infrastructure.jar", JARS.get("infrastructure"))
        .run(
            "component",
            "add",
            "--file",
            "transport.jar",
            "--file",
            "earthworks.jar",
            "--file",
            "infrastructure.jar")
        .prints(
            addedLine("fixture.transport", "transport")
                + addedLine("fixture.earthworks", "earthworks19")
                + addedLine("fixture.infrastructure", "infrastructure"))
        .wrote(
            lockOf(
                "fixture.transport",
                fp("transport"),
                "fixture.earthworks",
                fp("earthworks19"),
                "fixture.infrastructure",
                fp("infrastructure")),
            jarPath("transport"),
            jarPath("earthworks19"),
            jarPath("infrastructure"),
            "ae.lock");
  }

  private static void fileCases(String bedrock) {
    new Case(
            "file-unknown-requirement",
            "A jar that requires a component the lock does not name: the registry's check of the new lock refuses it, and the second form does not look for the requirement.",
            "R-DIST-29",
            "R-DIST-33")
        .site("transport.jar", JARS.get("transport"))
        .run("component", "add", "--file", "transport.jar")
        .refused(unmet("fixture.infrastructure", "fixture.transport", "transport"));
    new Case(
            "file-not-a-jar",
            "A file that is not a zip file is refused, named by its path as written.",
            "R-DIST-28",
            "R-DIST-39")
        .site("notes.txt", "this is not a jar\n")
        .run("component", "add", "--file", "notes.txt")
        .refused(component("not_a_component", "notes.txt"));
    new Case(
            "file-missing", "A jar that cannot be read is an I/O failure at its path.", "R-DIST-35")
        .run("component", "add", "--file", "missing.jar")
        .ioFailure("missing.jar", "reading the file failed: NoSuchFileException");
    new Case(
            "file-same-component-twice",
            "Two files of the same bytes: the second adds nothing and is unchanged.",
            "R-DIST-34")
        .site("one.jar", JARS.get("bedrock"))
        .site("two.jar", JARS.get("bedrock"))
        .run("component", "add", "--file", "one.jar", "--file", "two.jar")
        .prints(addedLine(bedrock, "bedrock") + "unchanged: " + bedrock + "\n")
        .wrote(lockOf(bedrock, fp("bedrock")), jarPath("bedrock"), "ae.lock");
    new Case(
            "file-unchanged",
            "A jar the lock names already, with its fingerprint, and the site holds it: nothing is written.",
            "R-DIST-34")
        .site("ae.lock", lockOf(bedrock, fp("bedrock")))
        .storedJar("bedrock")
        .site("bedrock.jar", JARS.get("bedrock"))
        .run("component", "add", "--file", "bedrock.jar")
        .prints("unchanged: " + bedrock + "\n");
    new Case(
            "file-conflict",
            "Two jars of one component with different bytes: the second is refused as locked.",
            "R-DIST-25",
            "R-DIST-34")
        .site("old.jar", JARS.get("earthworks19"))
        .site("new.jar", JARS.get("earthworks110"))
        .run("component", "add", "--file", "old.jar", "--file", "new.jar")
        .refused(component("locked", "fixture.earthworks"));
    new Case(
            "file-json",
            "A jar from disk as a JSON stream: started lists the files as written.",
            "R-DIST-36")
        .site("bedrock.jar", JARS.get("bedrock"))
        .run("--json", "component", "add", "--file", "bedrock.jar")
        .prints(startedFiles("bedrock.jar") + finished(addedJson(bedrock, "bedrock"), ""))
        .wrote(lockOf(bedrock, fp("bedrock")), jarPath("bedrock"), "ae.lock");
  }

  private static void jsonCases(String bedrock, String dist) {
    new Case(
            "refused-json",
            "A refusal as a JSON stream: started with the id, then refused with the finding, which has no place.",
            "R-DIST-36",
            "R-DIST-38")
        .config("distribution.json", distribution(HOST, publicKey(stranger)))
        .run("--json", "component", "add", bedrock, "--distribution", dist)
        .requests(INDEX, SIGNATURE)
        .refusedJson(started(bedrock), index("bad_signature", HOST));
  }

  private static Found library(String cause, String jar, String id) {
    return new Found(
        "AE8007",
        cause,
        LIBRARIES + carried(jar),
        "The library " + id + " cannot be used: " + cause + ".",
        id);
  }

  private static Found undeclaredPart(String jar, String id) {
    return new Found(
        "AE8021",
        "undeclared_part",
        jarPath(jar),
        "The parts of the component "
            + id
            + " are not as its component.json declares them: undeclared_part.",
        id);
  }

  // The index of the cases of carried libraries: fixture.kit at a version with no library and two
  // whose libraries differ, and fixture.twin, which requires it and carries the files of 1.0.0.
  private static byte[] libraryIndex(String... kitVersions) {
    var entries = new TreeMap<String, List<String[]>>();
    entries.put("fixture.kit", versions(kitVersions));
    entries.put("fixture.twin", versions("1.0.0", "twin"));
    return bytes(indexOf(entries, "0", "1"));
  }

  private static byte[] kitIndex() {
    return libraryIndex("0.1.0", "kit-bare", "1.0.0", "kit", "2.0.0", "kit2");
  }

  // A lock of one component, with its library under its id.
  private static String lockedWithLibrary(String id, String jar) {
    return lockText(Map.of(id, fp(jar)), Map.of(id, "sha256:" + carried(jar)));
  }

  // A library an author wrote and locked by hand.
  private static Map<String, byte[]> handLibrary() {
    return Map.of(
        "library.json", bytes("{\"uses\": []}\n"),
        "own.ae", bytes("# The author's own library.\n"));
  }

  // The library of a jar with one of its files edited.
  private static Map<String, byte[]> edited(String jar) {
    var files = new TreeMap<>(CARRIED.get(jar));
    files.put("posts.ae", bytes("# The posts, moved by the author.\n"));
    return files;
  }

  private static void carriedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String kitLock = lockedWithLibrary(kit, "kit");
    indexed(
        new Case(
                "add-library",
                "The jar of fixture.kit 1.0.0 carries a library of a library.json, a design file"
                    + " and a data file. The lock names it under the component's id and its files"
                    + " are stored in the directory of its fingerprint.",
                "R-DIST-42",
                "R-DIST-43",
                "R-DIST-44",
                "R-DIST-49")
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit"))
            .prints(addedLine(kit, "kit"))
            .wrote(kitLock, written(jarPath("kit"), libraryPaths("kit"), "ae.lock")),
        kitIndex());
    indexed(
        new Case(
                "add-library-json",
                "The same run as a JSON stream: the component that brought a library is one member"
                    + " of added, with the fingerprint of its jar.",
                "R-DIST-44",
                "R-DIST-50")
            .run("--json", "component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit"))
            .prints(started(kit) + finished(addedJson(kit, "kit"), ""))
            .wrote(kitLock, written(jarPath("kit"), libraryPaths("kit"), "ae.lock")),
        kitIndex());
    indexed(
        new Case(
                "add-library-new-version",
                "The author removed both entries of fixture.kit 1.0.0 and adds 2.0.0, whose library"
                    + " differs. The new library is locked and stored beside the old directory,"
                    + " which stays as it is.",
                "R-DIST-44",
                "R-DIST-46")
            .storedJar("kit")
            .library(carried("kit"), CARRIED.get("kit"))
            .run("component", "add", kit, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .prints(addedLine(kit, "kit2"))
            .wrote(
                lockedWithLibrary(kit, "kit2"),
                written(jarPath("kit2"), libraryPaths("kit2"), "ae.lock")),
        kitIndex());
  }

  private static void sharedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    indexed(
        new Case(
                "add-library-required",
                "fixture.twin carries a library and requires fixture.kit, whose highest version"
                    + " carries another. Both are locked and stored, each under its component's"
                    + " id, in the order the components were met.",
                "R-DIST-44",
                "R-DIST-49")
            .run("component", "add", twin, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("twin"), request("kit2"))
            .prints(addedLine(twin, "twin") + addedLine(kit, "kit2"))
            .wrote(
                lockText(
                    Map.of(twin, fp("twin"), kit, fp("kit2")),
                    Map.of(twin, "sha256:" + carried("twin"), kit, "sha256:" + carried("kit2"))),
                written(
                    jarPath("twin"),
                    jarPath("kit2"),
                    libraryPaths("twin"),
                    libraryPaths("kit2"),
                    "ae.lock")),
        kitIndex());
    String sharedLock =
        lockText(
            Map.of(twin, fp("twin"), kit, fp("kit")),
            Map.of(twin, "sha256:" + carried("twin"), kit, "sha256:" + carried("kit")));
    indexed(
        new Case(
                "add-library-shared",
                "fixture.twin and the fixture.kit it requires carry the same files, so both entries"
                    + " of libraries name one fingerprint and one directory, stored once.",
                "R-DIST-44",
                "R-DIST-49")
            .run("component", "add", twin, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("twin"), request("kit"))
            .prints(addedLine(twin, "twin") + addedLine(kit, "kit"))
            .wrote(
                sharedLock,
                written(jarPath("twin"), jarPath("kit"), libraryPaths("kit"), "ae.lock")),
        libraryIndex("1.0.0", "kit"));
    new Case(
            "file-library",
            "A jar given with --file brings its library as one from the index does.",
            "R-DIST-44",
            "R-DIST-49")
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "kit.jar")
        .prints(addedLine(kit, "kit"))
        .wrote(
            lockedWithLibrary(kit, "kit"), written(jarPath("kit"), libraryPaths("kit"), "ae.lock"));
    new Case(
            "file-library-shared",
            "Two jars from disk that carry the same files: one directory, named by both entries.",
            "R-DIST-44",
            "R-DIST-49")
        .site("twin.jar", JARS.get("twin"))
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "twin.jar", "--file", "kit.jar")
        .prints(addedLine(twin, "twin") + addedLine(kit, "kit"))
        .wrote(
            sharedLock, written(jarPath("twin"), jarPath("kit"), libraryPaths("kit"), "ae.lock"));
  }

  private static void keptLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String kitLock = lockedWithLibrary(kit, "kit");
    indexed(
        new Case(
                "library-unchanged",
                "The lock names the component and its library, and the site holds the jar and the"
                    + " directory: unchanged, with no request for the jar and nothing written.",
                "R-DIST-48")
            .site("ae.lock", kitLock)
            .storedJar("kit")
            .library(carried("kit"), CARRIED.get("kit"))
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .prints("unchanged: " + kit + "\n"),
        kitIndex());
    indexed(
        new Case(
                "library-restore",
                "The site lost the library's directory: it is stored again from the jar the site"
                    + " holds, and the component is met as added.",
                "R-DIST-47",
                "R-DIST-48")
            .site("ae.lock", kitLock)
            .storedJar("kit")
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .prints(addedLine(kit, "kit"))
            .wrote(kitLock, written(libraryPaths("kit"), "ae.lock")),
        kitIndex());
  }

  private static void completedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String kitLock = lockedWithLibrary(kit, "kit");
    String withoutLibrary = lockOf(kit, fp("kit"));
    indexed(
        new Case(
                "library-completed",
                "The lock names the component and no library, as an engine that stored none left"
                    + " it. The library comes from the jar the site holds, with no request for it.",
                "R-DIST-48")
            .site("ae.lock", withoutLibrary)
            .storedJar("kit")
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .prints(addedLine(kit, "kit"))
            .wrote(kitLock, written(libraryPaths("kit"), "ae.lock")),
        kitIndex());
    new Case(
            "file-library-completed",
            "The same completion with the jar given with --file.",
            "R-DIST-48")
        .site("ae.lock", withoutLibrary)
        .storedJar("kit")
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "kit.jar")
        .prints(addedLine(kit, "kit"))
        .wrote(kitLock, written(libraryPaths("kit"), "ae.lock"));
    indexed(
        new Case(
                "library-completed-directory",
                "The lock names the component and no library, and the site holds the library's"
                    + " directory. The component is not unchanged: the library is locked, and the"
                    + " directory is kept.",
                "R-DIST-47",
                "R-DIST-48")
            .site("ae.lock", withoutLibrary)
            .storedJar("kit")
            .library(carried("kit"), CARRIED.get("kit"))
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .prints(addedLine(kit, "kit"))
            .wrote(kitLock, "ae.lock"),
        kitIndex());
    indexed(
        new Case(
                "library-bare-unchanged",
                "The named version carries no library and the lock, which names it, has a library"
                    + " the author locked under its id: unchanged, and the library is left alone.",
                "R-DIST-46",
                "R-DIST-48")
            .site(
                "ae.lock",
                lockText(
                    Map.of(kit, fp("kit-bare")),
                    Map.of(kit, "sha256:" + libraryDigest(handLibrary()))))
            .storedJar("kit-bare")
            .library(libraryDigest(handLibrary()), handLibrary())
            .run("component", "add", kit, "--version", "0.1.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .prints("unchanged: " + kit + "\n"),
        kitIndex());
    indexed(
        new Case(
                "library-lock-changed",
                "A person edits ae.lock while the jar is downloading. The jar and the library are"
                    + " stored, and may stay, but no ae.lock is written.",
                "R-DIST-41",
                "R-DIST-49")
            .during(servedPath("kit"), "ae.lock", lockOf("acme.first", "sha256:" + "7".repeat(64)))
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit"))
            .refused(component("lock_changed", kit)),
        kitIndex());
  }

  private static String libraryEntry(String jar) {
    return "sha256:" + carried(jar);
  }

  private static String replacedLine(String id, String from, String to) {
    return "library replaced: "
        + id
        + " sha256:"
        + carried(from)
        + " -> sha256:"
        + carried(to)
        + "\n";
  }

  private static String removedLine(String id, String from) {
    return "library removed: " + id + " sha256:" + carried(from) + "\n";
  }

  private static String finishedWithLibraries(String added, String libraries) {
    return "{\"added\":["
        + added
        + "],\"event\":\"finished\",\"libraries\":["
        + libraries
        + "],\"unchanged\":[]}\n";
  }

  private static void replacedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    new Case(
            "library-replaced-file",
            "The jar given with --file and --replace carries another library than the locked"
                + " one, which came with the locked jar. The lock names the new one, and the"
                + " result says so. fixture.twin locks the old library under its own id, and that"
                + " entry and the directory stay.",
            "R-DIST-50",
            "R-DIST-51")
        .site(
            "ae.lock",
            lockText(
                Map.of(kit, fp("kit"), twin, fp("twin")),
                Map.of(kit, libraryEntry("kit"), twin, libraryEntry("twin"))))
        .storedJar("kit")
        .storedJar("twin")
        .library(carried("kit"), CARRIED.get("kit"))
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .prints(changedLine(kit, "kit", "kit2") + replacedLine(kit, "kit", "kit2"))
        .wrote(
            lockText(
                Map.of(kit, fp("kit2"), twin, fp("twin")),
                Map.of(kit, libraryEntry("kit2"), twin, libraryEntry("twin"))),
            written(jarPath("kit2"), libraryPaths("kit2"), "ae.lock"));
    indexed(
        new Case(
                "library-replaced-index-json",
                "The same replacement chosen from the index, as a JSON stream: the finished event"
                    + " gains the member libraries.",
                "R-DIST-50",
                "R-DIST-51")
            .site("ae.lock", lockedWithLibrary(kit, "kit"))
            .storedJar("kit")
            .library(carried("kit"), CARRIED.get("kit"))
            .run("--json", "component", "add", kit, "--replace", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .prints(
                started(kit)
                    + finishedWithLibraries(
                        addedJson(kit, "kit2"),
                        "{\"from\":\"sha256:"
                            + carried("kit")
                            + "\",\"id\":\""
                            + kit
                            + "\",\"to\":\"sha256:"
                            + carried("kit2")
                            + "\"}"))
            .wrote(
                lockedWithLibrary(kit, "kit2"),
                written(jarPath("kit2"), libraryPaths("kit2"), "ae.lock")),
        kitIndex());
    removedLibraryCases();
  }

  private static void removedLibraryCases() {
    String kit = "fixture.kit";
    new Case(
            "library-removed",
            "The new jar carries no library, and the locked library came with the locked jar: the"
                + " lock stops naming it and its directory stays.",
            "R-DIST-50",
            "R-DIST-51")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .library(carried("kit"), CARRIED.get("kit"))
        .site("kit.jar", JARS.get("kit-bare"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .prints(changedLine(kit, "kit", "kit-bare") + removedLine(kit, "kit"))
        .wrote(lockOf(kit, fp("kit-bare")), written(jarPath("kit-bare"), "ae.lock"));
    new Case(
            "library-removed-json",
            "The same removal as a JSON stream: the member of libraries has no to.",
            "R-DIST-50",
            "R-DIST-51")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .library(carried("kit"), CARRIED.get("kit"))
        .site("kit.jar", JARS.get("kit-bare"))
        .run("--json", "component", "add", "--file", "kit.jar", "--replace")
        .prints(
            startedFiles("kit.jar")
                + finishedWithLibraries(
                    addedJson(kit, "kit-bare"),
                    "{\"from\":\"sha256:" + carried("kit") + "\",\"id\":\"" + kit + "\"}"))
        .wrote(lockOf(kit, fp("kit-bare")), written(jarPath("kit-bare"), "ae.lock"));
    new Case(
            "library-replaced-directory-gone",
            "The directory of the locked library is absent, so it holds no edit to lose: the"
                + " library is replaced.",
            "R-DIST-51")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .prints(changedLine(kit, "kit", "kit2") + replacedLine(kit, "kit", "kit2"))
        .wrote(
            lockedWithLibrary(kit, "kit2"),
            written(jarPath("kit2"), libraryPaths("kit2"), "ae.lock"));
  }

  // The finding with the reason that --replace adds to it. A component's message gives the reason
  // in place of the cause, and a library's gives both.
  private static Found because(Found found, String reason) {
    String message = found.message();
    return new Found(
        found.code(),
        found.cause(),
        found.place(),
        found.code().equals("AE8020")
            ? message.replace(": " + found.cause() + ".", ". ") + reason
            : message.substring(0, message.length() - 1) + ": " + reason,
        found.name());
  }

  private static Found notItsOwn(String id) {
    return because(
        component("library_locked", id),
        "The world locks a library under "
            + id
            + " that did not come with the locked "
            + id
            + ". To use the component's own library, remove "
            + id
            + " under libraries in world.lock and repeat this command. To keep the other library"
            + " too, lock it under another ID and give its elements other names.");
  }

  private static Found editedFiles(String jar, String id) {
    return because(
        library("fingerprint_mismatch", jar, id),
        "The files of the library "
            + id
            + " in "
            + LIBRARIES
            + carried(jar)
            + " were edited, and this update would stop using them. Copy your changes to a library"
            + " of your own under another ID, give its elements other names, then delete that"
            + " directory and repeat this command.");
  }

  private static Found notADirectory(String jar, String id) {
    return because(
        library("missing", jar, id),
        "Something that is not a directory is at "
            + LIBRARIES
            + carried(jar)
            + ", where the library "
            + id
            + " is stored. Move it away, then repeat this command.");
  }

  /// The refusal that ends an index search, which also names the release it stopped at.
  private static Found stopped(Found refusal, String id, String version) {
    return new Found(
        refusal.code(),
        refusal.cause(),
        refusal.place(),
        refusal.message()
            + " The search stopped at "
            + id
            + " "
            + version
            + ". To choose another release, name it with --version.",
        refusal.name());
  }

  private static void refusedReplacementCases(String dist) throws Exception {
    String kit = "fixture.kit";
    new Case(
            "library-replaced-edited",
            "A file of the locked library was edited, and the new jar carries another library. The"
                + " run is refused at the directory and the edit stays.",
            "R-DIST-52")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .library(carried("kit"), edited("kit"))
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .refused(editedFiles("kit", kit));
    new Case(
            "library-removed-edited",
            "The same edit, and the new jar carries no library: refused, since the lock would stop"
                + " naming the directory.",
            "R-DIST-52")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .storedJar("kit")
        .library(carried("kit"), edited("kit"))
        .site("kit.jar", JARS.get("kit-bare"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .refused(editedFiles("kit", kit));
    new Case(
            "library-replaced-batch-refused",
            "Two jars, of which fixture.twin could be added and the library of fixture.kit cannot"
                + " be replaced: nothing of either is stored or locked.",
            "R-DIST-52")
        .site("ae.lock", lockedByHand(kit))
        .storedJar("kit")
        .library(libraryDigest(handLibrary()), handLibrary())
        .site("twin.jar", JARS.get("twin"))
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "twin.jar", "--file", "kit.jar", "--replace")
        .refused(notItsOwn(kit));
    keptUnderReplaceCases();
    displacedLibraryCases();
    searchedReplacementCases(dist);
  }

  /// A lock whose library under the component's id is one the author made.
  private static String lockedByHand(String id) {
    return lockText(Map.of(id, fp("kit")), Map.of(id, "sha256:" + libraryDigest(handLibrary())));
  }

  private static void keptUnderReplaceCases() {
    String kit = "fixture.kit";
    String handDigest = libraryDigest(handLibrary());
    String handLocked = lockedByHand(kit);
    new Case(
            "library-replaced-hand-locked",
            "The author locked a library of their own under the id, and it did not come with the"
                + " locked jar: --replace leaves it and says why.",
            "R-DIST-51")
        .site("ae.lock", handLocked)
        .storedJar("kit")
        .library(handDigest, handLibrary())
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .refused(notItsOwn(kit));
    new Case(
            "library-replaced-same-jar",
            "The same lock, and the jar given is the locked one: there is no other jar to take a"
                + " library from, so --replace changes nothing.",
            "R-DIST-51")
        .site("ae.lock", handLocked)
        .storedJar("kit")
        .library(handDigest, handLibrary())
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .refused(notItsOwn(kit));
    new Case(
            "library-replaced-jar-missing",
            "The site does not hold the locked jar, so nothing shows where the locked library came"
                + " from: refused.",
            "R-DIST-51")
        .site("ae.lock", lockedWithLibrary(kit, "kit"))
        .library(carried("kit"), CARRIED.get("kit"))
        .site("kit.jar", JARS.get("kit2"))
        .run("component", "add", "--file", "kit.jar", "--replace")
        .refused(
            because(
                component("library_locked", kit),
                "The world does not hold the locked jar of "
                    + kit
                    + ", so its library cannot be checked. Add the locked release of "
                    + kit
                    + " again with --replace, then repeat this command."));
  }

  // Something the author put where the locked library's directory belongs.
  private static void displacedLibraryCases() {
    String kit = "fixture.kit";
    for (String[] update : new String[][] {{"replaced", "kit2"}, {"removed", "kit-bare"}}) {
      new Case(
              "library-" + update[0] + "-not-a-directory",
              "A plain file is at the place of the locked library's directory, which is not absent:"
                  + " the library is not "
                  + update[0]
                  + " and the file stays.",
              "R-DIST-52")
          .site("ae.lock", lockedWithLibrary(kit, "kit"))
          .storedJar("kit")
          .site(LIBRARIES + carried("kit"), "not a directory\n")
          .site("kit.jar", JARS.get(update[1]))
          .run("component", "add", "--file", "kit.jar", "--replace")
          .refused(notADirectory("kit", kit));
    }
  }

  // The refusals a replacement chosen from the index gets. Only a library that did not come with
  // the component names the release the search stopped at.
  private static void searchedReplacementCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String handDigest = libraryDigest(handLibrary());
    indexed(
        new Case(
                "library-replaced-index-edited",
                "An index search with --replace meets an edited library. It goes back to no older"
                    + " release, and the refusal names none, since no release would replace it.",
                "R-DIST-51",
                "R-DIST-52")
            .site("ae.lock", lockedWithLibrary(kit, "kit"))
            .storedJar("kit")
            .library(carried("kit"), edited("kit"))
            .run("component", "add", kit, "--replace", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .refused(editedFiles("kit", kit)),
        kitIndex());
    indexed(
        new Case(
                "library-replaced-edited-during",
                "The author edits the library after the run judged it, while the jar of another"
                    + " component is downloading. It is judged again, and nothing is stored.",
                "R-DIST-52")
            .site("ae.lock", lockedWithLibrary(kit, "kit"))
            .storedJar("kit")
            .library(carried("kit"), CARRIED.get("kit"))
            .during(
                servedPath("twin"),
                ".ae/libraries/" + carried("kit") + "/posts.ae",
                new String(edited("kit").get("posts.ae"), StandardCharsets.UTF_8))
            .run("component", "add", kit, "fixture.twin", "--replace", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"), request("twin"))
            .refused(editedFiles("kit", kit)),
        kitIndex());
    indexed(
        new Case(
                "library-replaced-index-hand-locked",
                "The same search meets a library the author locked by hand, and names the release"
                    + " it stopped at. It goes back to no older release.",
                "R-DIST-51")
            .site("ae.lock", lockedByHand(kit))
            .storedJar("kit")
            .library(handDigest, handLibrary())
            .run("component", "add", kit, "--replace", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .refused(stopped(notItsOwn(kit), kit, "2.0.0")),
        kitIndex());
    indexed(
        new Case(
                "library-replaced-index-pinned",
                "The library locked by hand again, with the release pinned by --version: there is no"
                    + " search, so the refusal names no release.",
                "R-DIST-51")
            .site("ae.lock", lockedByHand(kit))
            .storedJar("kit")
            .library(handDigest, handLibrary())
            .run("component", "add", kit, "--version", "2.0.0", "--replace", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .refused(notItsOwn(kit)),
        kitIndex());
  }

  private static void refusedLibraryCases(String dist) throws Exception {
    lockedLibraryCases(dist);
    editedLibraryCases(dist);
    brokenLibraryCases(dist);
    refusedJarCases();
  }

  // The lock names the component with the jar already and no library, so a load of the site refuses
  // the jar before the run, and the run would add only the library.
  private static void refusedJarCases() {
    String kit = "fixture.kit";
    new Case(
            "library-part-refused",
            "The lock names the component and no library, and the site holds its jar, which has a"
                + " library and an entry with an uppercase letter beside it. A load refuses the"
                + " jar already, and the run is refused all the same: no library is stored or"
                + " locked.",
            "R-DIST-43",
            "R-DIST-45")
        .site("ae.lock", lockOf(kit, fp("kit-uppercase")))
        .storedJar("kit-uppercase")
        .site("kit.jar", JARS.get("kit-uppercase"))
        .run("component", "add", "--file", "kit.jar")
        .refused(undeclaredPart("kit-uppercase", kit));
    new Case(
            "library-bytes-refused",
            "The same with a jar in which one byte of the carried posts.ae is changed: the damaged"
                + " bytes are neither stored nor locked.",
            "R-DIST-45")
        .site("ae.lock", lockOf(kit, fp("kit-damaged")))
        .storedJar("kit-damaged")
        .site("kit.jar", JARS.get("kit-damaged"))
        .run("component", "add", "--file", "kit.jar")
        .refused(loaded("crc_mismatch", kit, "kit-damaged"));
    new Case(
            "library-families-refused",
            "The same with a jar that has a sound library and a families.json that is not JSON."
                + " The registry names the block pack it cannot read, and the library is neither"
                + " stored nor locked.",
            "R-DIST-45")
        .site("ae.lock", lockOf(kit, fp("kit-families")))
        .storedJar("kit-families")
        .site("kit.jar", JARS.get("kit-families"))
        .run("component", "add", "--file", "kit.jar")
        .refused(unreadPack("not_a_value", kit, "kit-families"));
  }

  private static void lockedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    String twin = "fixture.twin";
    String leftOver = lockText(Map.of(), Map.of(kit, "sha256:" + carried("kit")));
    String handDigest = libraryDigest(handLibrary());
    indexed(
        new Case(
                "library-entry-left",
                "The component's entry is gone but its library's is not, and the version added"
                    + " carries another library: refused, since a run without --replace never"
                    + " changes a library the lock names.",
                "R-DIST-46")
            .site("ae.lock", leftOver)
            .library(carried("kit"), CARRIED.get("kit"))
            .run("component", "add", kit, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit2"))
            .refused(component("library_locked", kit)),
        kitIndex());
    indexed(
        new Case(
                "library-entry-left-no-library",
                "The same lock, and the version added carries no library: refused, since the"
                    + " library would stay locked as the component's.",
                "R-DIST-46")
            .site("ae.lock", leftOver)
            .library(carried("kit"), CARRIED.get("kit"))
            .run("component", "add", kit, "--version", "0.1.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit-bare"))
            .refused(component("library_locked", kit)),
        kitIndex());
    new Case(
            "library-hand-locked",
            "The author locked a library of their own under the component's id: refused.",
            "R-DIST-46")
        .site("ae.lock", lockText(Map.of(), Map.of(kit, "sha256:" + handDigest)))
        .library(handDigest, handLibrary())
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "kit.jar")
        .refused(component("library_locked", kit));
    indexed(
        new Case(
                "library-locked-component-other",
                "The lock names the component and, under its id, a library that is not the one its"
                    + " jar carries: refused, with no request for the jar the site holds.",
                "R-DIST-46",
                "R-DIST-48")
            .site("ae.lock", lockText(Map.of(kit, fp("kit")), Map.of(kit, "sha256:" + handDigest)))
            .storedJar("kit")
            .library(handDigest, handLibrary())
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(component("library_locked", kit)),
        kitIndex());
    var twinOnly = new TreeMap<String, List<String[]>>();
    twinOnly.put(twin, versions("1.0.0", "twin"));
    indexed(
        new Case(
                "library-locked-before-requirements",
                "fixture.twin requires fixture.kit, which this index does not list. The lock has"
                    + " another library under the id of fixture.twin, and that is refused first.",
                "R-DIST-46")
            .site("ae.lock", lockText(Map.of(), Map.of(twin, "sha256:" + handDigest)))
            .library(handDigest, handLibrary())
            .run("component", "add", twin, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("twin"))
            .refused(component("library_locked", twin)),
        bytes(indexOf(twinOnly, "0", "1")));
  }

  private static void editedLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    indexed(
        new Case(
                "library-edited",
                "The author edited a file of the locked library. The run is refused with the"
                    + " finding a load gives, although the load before the run gave it too, and"
                    + " the edit stays.",
                "R-DIST-47")
            .site("ae.lock", lockedWithLibrary(kit, "kit"))
            .storedJar("kit")
            .library(carried("kit"), edited("kit"))
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE)
            .refused(library("fingerprint_mismatch", "kit", kit)),
        kitIndex());
    indexed(
        new Case(
                "library-edited-unlocked",
                "The directory of the library is there, edited, and the lock names neither the"
                    + " component nor its library. The run is refused and the directory is left as"
                    + " it is.",
                "R-DIST-45",
                "R-DIST-47")
            .library(carried("kit"), edited("kit"))
            .run("component", "add", kit, "--version", "1.0.0", "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit"))
            .refused(library("fingerprint_mismatch", "kit", kit)),
        kitIndex());
    new Case(
            "library-place-is-file",
            "A file is at the place of the library's directory. The run is refused with the finding"
                + " a load gives a locked library there, and neither the jar nor the library is"
                + " stored.",
            "R-DIST-47")
        .site(LIBRARIES + carried("kit"), "not a directory\n")
        .site("kit.jar", JARS.get("kit"))
        .run("component", "add", "--file", "kit.jar")
        .refused(library("missing", "kit", kit));
  }

  private static void brokenLibraryCases(String dist) throws Exception {
    String kit = "fixture.kit";
    new Case(
            "library-no-library-file",
            "A carried library with no library.json is refused, at the directory it would have.",
            "R-DIST-45")
        .site("kit.jar", JARS.get("kit-no-file"))
        .run("component", "add", "--file", "kit.jar")
        .refused(library("no_library_file", "kit-no-file", kit));
    new Case(
            "library-invalid",
            "A carried library whose library.json does not match its schema is refused.",
            "R-DIST-45")
        .site("kit.jar", JARS.get("kit-invalid"))
        .run("component", "add", "--file", "kit.jar")
        .refused(library("invalid_members", "kit-invalid", kit));
    indexed(
        new Case(
                "library-not-locked",
                "A carried library that uses a component the new lock does not lock is refused, and"
                    + " nothing is stored.",
                "R-DIST-45")
            .run("component", "add", kit, "--distribution", dist)
            .requests(INDEX, SIGNATURE, request("kit-unlocked"))
            .refused(library("not_locked", "kit-unlocked", kit)),
        libraryIndex("1.0.0", "kit-unlocked"));
    new Case(
            "library-uppercase-path",
            "An entry under META-INF/assembly/library/ with an uppercase letter in its path is no"
                + " library file, so the jar holds a part no member declares.",
            "R-DIST-43")
        .site("kit.jar", JARS.get("kit-uppercase"))
        .run("component", "add", "--file", "kit.jar")
        .refused(undeclaredPart("kit-uppercase", kit));
    new Case(
            "library-nested-path",
            "A library entry whose path is a directory of another one's is no library file.",
            "R-DIST-43")
        .site("kit.jar", JARS.get("kit-nested"))
        .run("component", "add", "--file", "kit.jar")
        .refused(undeclaredPart("kit-nested", kit));
  }

  private static void caseFiles(Case c) {
    String base = c.name + "/";
    FILES.put(
        base + "case.txt",
        bytes(c.shows + " Verifies " + String.join(", ", c.requirements) + ".\n"));
    FILES.put(base + "command.txt", bytes(String.join("\n", c.command) + "\n"));
    for (var file : c.site.entrySet()) {
      FILES.put(base + "site/" + file.getKey(), file.getValue());
    }
    for (var file : c.served.entrySet()) {
      FILES.put(base + "served/" + file.getKey(), file.getValue());
    }
    for (var file : c.config.entrySet()) {
      FILES.put(base + "config/" + file.getKey(), file.getValue());
    }
    for (var file : c.duringFiles.entrySet()) {
      FILES.put(base + "during/" + file.getKey(), file.getValue());
    }
    list(base + "removed.txt", c.removed);
    list(base + "site-removed.txt", c.removedSite);
    list(base + "statuses.txt", c.statuses);
    list(base + "hangs.txt", c.hangs);
    list(base + "endless.txt", c.endless);
    list(base + "closes.txt", c.closes);
    list(base + "during.txt", c.during);
    list(base + "requests.txt", c.requests);
    text(base + "stdout.txt", c.stdout);
    text(base + "stderr.txt", c.stderr);
    text(base + "findings.txt", c.findings);
    FILES.put(base + "exit.txt", bytes(c.exit + "\n"));
    list(base + "written.txt", c.written);
    if (c.lock != null) {
      FILES.put(base + "lock.txt", bytes(c.lock));
    }
    for (String path : c.written) {
      if (path.startsWith(LIBRARIES)) {
        FILES.put(base + path.substring(".ae/".length()), LIBRARY_FILES.get(path));
      }
    }
  }

  private static void list(String path, List<String> lines) {
    if (!lines.isEmpty()) {
      FILES.put(path, bytes(String.join("\n", lines) + "\n"));
    }
  }

  private static void text(String path, String text) {
    if (!text.isEmpty()) {
      FILES.put(path, bytes(text));
    }
  }

  private static void readme() throws IOException {
    var out = new StringBuilder(README_HEAD);
    out.append("| Case | Requirements | What it shows |\n|---|---|---|\n");
    for (Case c : CASES) {
      var ids = new ArrayList<String>();
      c.requirements.forEach(id -> ids.add("`" + id + "`"));
      out.append("| `")
          .append(c.name)
          .append("` | ")
          .append(String.join(", ", ids))
          .append(" | ")
          .append(c.shows)
          .append(" |\n");
    }
    FILES.put("README.md", bytes(out.toString()));
  }

  private static boolean compare(Path generated) throws IOException {
    boolean same = true;
    for (var file : FILES.entrySet()) {
      Path path = (file.getKey().endsWith(".jar") ? generated : OUT).resolve(file.getKey());
      if (!Files.isRegularFile(path) || !Arrays.equals(Files.readAllBytes(path), file.getValue())) {
        System.out.println("differs: " + path);
        same = false;
      }
    }
    try (Stream<Path> existing = Files.walk(OUT)) {
      for (Path path : existing.filter(Files::isRegularFile).toList()) {
        if (!FILES.containsKey(OUT.relativize(path).toString())) {
          System.out.println("stale: " + path);
          same = false;
        }
      }
    }
    return same;
  }

  private static void write() throws IOException {
    if (Files.isDirectory(OUT)) {
      try (Stream<Path> existing = Files.walk(OUT)) {
        for (Path path : existing.sorted(Comparator.reverseOrder()).toList()) {
          Files.delete(path);
        }
      }
    }
    for (var file : FILES.entrySet()) {
      if (file.getKey().endsWith(".jar")) {
        continue;
      }
      Path path = OUT.resolve(file.getKey());
      Files.createDirectories(path.getParent());
      Files.write(path, file.getValue());
    }
  }

  private static final String README_HEAD =
      """
      # Distribution fixtures

      These conformance fixtures cover `ae component add` and `ae component remove`. A case gives the command line, the site it runs in, the files a fake host serves, its requests, standard output, standard error, exit status, finding lines and the files it writes. Every file here is exact bytes, so `.gitattributes` turns off line-ending conversion for the directory.

      `engine/tools/DistributionFixtures.java` specifies the case files and signatures. The test build materializes the jars from the component jars of `transitive-requires` and the two block packs of `block-packs/shared-family`. Each sound copy has the zip file comment `assembly engine distribution fixture`. The jars of `fixture.kit` and `fixture.twin`, which carry libraries, are built from the files of `engine/conformance/jar-inputs/distribution/libraries/` by the recipes of `engine/conformance/jars.json`, each with that comment followed by its own name. The corruption cases keep the changes their rows specify, including wrong lengths, flipped bytes and bytes that are not a zip file. The index, signatures, locks and expected outputs retain their literal byte assertions.

      ## Keys

      The signatures are made by three Ed25519 keys for the fixtures only. Each private key is the SHA-256 digest of a phrase in the tool, so anyone can sign as them and no machine trusts them unless its distribution file lists them. The base site's `distribution.json` lists the first key. The second key and the third, a key no case lists as a signer of the base index, are listed by the cases that need a different set of keys. They are not keys of the project, and no key of the project exists yet.

      ## Layout

      `base/site/` is a site directory with an empty `ae.lock`. `base/config/` is a directory outside the site that holds a `distribution.json` whose address holds `{port}`, and a command names it as `{config}/distribution.json`. `base/served/` is the directory the fake host serves: `index.json`, `index.json.sig` and `components/<digest>.jar` for each jar. The base index lists, among others, `fixture.earthworks` with the versions 1.9.0, 1.10.0 and 1.2.0 in that order, `fixture.mislabeled`, which lists the jar of `fixture.bedrock`, `fixture.chests`, a block pack that declares a block another pack of the fixtures declares, and `fixture.broken`, whose bytes are not a zip file.

      Every directory but `base` is a case. A case is a directory holding:

      | Entry | Holds |
      |---|---|
      | `case.txt` | What the case shows, citing the requirements it verifies |
      | `command.txt` | The arguments after `ae`, one per line |
      | `site/` | Files laid over `base/site/` before the run; absent when the base is enough |
      | `served/` | Files laid over `base/served/`, at the paths the fake host serves them; absent when the base is enough |
      | `config/` | Files laid over `base/config/`; absent when the base is enough |
      | `site-removed.txt` | Paths of `base/site/` the site does not have, one per line; absent when the base is enough |
      | `removed.txt` | Paths of `base/served/` the fake host does not serve, one per line; it answers 404 |
      | `statuses.txt` | Paths the fake host answers with a status and an empty body, each as the path, a space and the status, and for a redirect a space and a `Location` that points at a path the host serves |
      | `hangs.txt` | Paths the fake host accepts a request for and never answers |
      | `endless.txt` | Paths the fake host answers with the bytes of its file and then goes on sending without end |
      | `closes.txt` | Lines of a path and a count: the fake host reads each of its first requests for the path, as many as the count, and closes the connection with no status line; it answers the later ones as it answers any path |
      | `during.txt` and `during/` | Lines of a path and a site file: when the fake host receives a request for the path, the test replaces that file of the site with the one under `during/`, and the replaced file is what the run's site was from then on |
      | `requests.txt` | The requests the fake host must receive, in order, each as `GET` and the path; absent when the command must send none |
      | `stdout.txt` | Standard output, byte for byte; absent when empty |
      | `stderr.txt` | Standard error, byte for byte; absent when empty |
      | `exit.txt` | The exit status |
      | `findings.txt` | For a case that prints finding lines or a usage error, the findings in order: code, cause, path or `-`, line:column or `-` |
      | `written.txt` | The files the run creates or replaces, in the order it writes them; absent when the run writes nothing |
      | `lock.txt` | The bytes of `ae.lock` after the run; present exactly when `ae.lock` is in `written.txt` |
      | `libraries/` | The bytes of each file of a library in `written.txt`, at its path below `.ae/`; absent when the run stores none |

      A conformance test starts a fake host on a free port of 127.0.0.1 for each case, serving `base/served/` with the case's changes, runs the command in a copy of `base/site/` with the case's `site/` laid over it, and compares everything above. Where a file holds `{port}`, the test writes the fake host's port, `{closed}` is a port nothing listens on, and `{config}` is the absolute path of a directory outside the copy that holds `base/config/` with the case's `config/` laid over it. A case that writes a jar has the bytes of the jar among the files it was served or given, found by the digest in `written.txt`.

      The test compares the whole site before and after the run. A file `written.txt` names counts as named, and so does each directory that holds one, such as `.ae/` and `.ae/components/`. A file or directory the run leaves behind that is not named fails the case, a refused or failed run included, with one exception: `.ae/components.lock`, the lock file of a run, may stay, and so may the `.ae/` directory that holds it. A refused or failed run leaves the site as it began, except that a jar whose bytes have the fingerprint of its path may remain, and so may a library's directory whose files have the fingerprint of its path.

      Only the requests are compared, not the order in which the host's answers arrive. The fake host answers 404 for a path it does not serve. The two cases of `hangs.txt` need the run to give up on a read that brings no byte, with a limit of 120 seconds, so a test of an implementation may shorten that limit through a hook of its own for them. The connect limit of 30 seconds has no case, since a fake host on the loopback cannot refuse to complete a connection.

      Durability of the jars, of the libraries and of `ae.lock` before the rename is held by the implementation's own test, since a finished run leaves no trace of it. So are a library's directory that holds something that is not a file and a link at the place of a library's directory, which the fixtures cannot hold.

      ## Carried libraries

      A component can carry one library: the kits, defaults and other design files that go with its kinds. These rules say how a jar holds it and what a run does with it. "The run is refused" means what it means everywhere here: the findings are printed, the exit status is 1 and nothing is stored or locked.

      `R-DIST-42`. The library of a jar is its entries under `META-INF/assembly/library/` that are not directories, each at the rest of its name as its path. A jar with no such entry carries no library. `component.json` has no member for it. A component that carries a library declares extension API 0.5.24 or later, so that an older engine names the level it needs instead of a part it does not know.

      `R-DIST-43`. The path of a carried file is one or more segments joined by `/`, each one or more groups of lowercase letters, digits, `_` and `-` joined by single dots, and no path is a directory of another. An entry that breaks this rule is no library file, so the registry refuses the jar with `AE8021 undeclared_part`, in a load as in a run. A path is at most 200 characters. The paths of a library then name different files on a file system that ignores case, and none leaves the library's directory.

      `R-DIST-44`. A run that adds a component whose jar carries a library locks the library in `libraries` under the component's id, by the fingerprint the registry gives a directory with those files, and stores the files in `.ae/libraries/<digest>/`. This holds for each component a run adds, a required one included, and for both forms of the command.

      `R-DIST-45`. The registry's check of the new lock covers the carried libraries with the rules of a locked library, over the bytes in the jars, before anything is stored. A library with no `library.json`, one whose `library.json` is not valid and one that uses a component the new lock does not lock are refused as `AE8007` with the library's directory as the place, although that directory is not there yet. A finding of a component whose jar carries a library, named by the component or placed at its jar, refuses the run even when a load of the site as it was gives the same finding. The exceptions are the findings of the component's id, of the lock or of another component: `missing`, `reserved_segment`, `shared_segment`, `shadows_component` and `unknown_requirement` of `AE8006`, and `asymmetric_transition` and `shared_family` of `AE8011`. The registry gives a component one finding, reads no `families.json` while a component or a library has a finding, and checks no family while a `families.json` cannot be read or two packs declare one block. So a finding the site already had can stand in the place of one that would refuse the run, and then the run is not refused for it.

      `R-DIST-46`. A run without `--replace` never changes an entry of `libraries` that the lock has, and a run with it changes one only as `R-DIST-51` says. In every other case, when the lock locks another library under the id of a component whose jar carries one, the run is refused as `AE8020 library_locked`, named by the component. So is a run that adds a component the lock does not name, whose jar carries no library, while the lock locks a library under its id. The check comes as soon as the jar is checked and before the components it requires are looked up.

      `R-DIST-47`. A library's directory that is already in the site is kept as it is. When its files do not have the library's fingerprint, or it holds something that is not a file, the run is refused with the `AE8007` finding a load gives that directory, even when a load of the site as it was gives the same finding. The edits in it are the author's to keep or to remove. Anything else at the directory's place is the author's too: the run is refused with the `AE8007` finding a load gives there, and nothing is stored. A directory with nothing at its place is stored again.

      `R-DIST-48`. A component is unchanged when the lock names it with the fingerprint chosen, the site holds its jar, and, when the jar carries a library, the lock names that library under the component's id and the site holds its directory. Otherwise the run stores what is missing and meets the component as added. So a component that an earlier engine added with no library gets it from a second run, with no jar fetched when the site holds the jar.

      `R-DIST-49`. A run writes the jars first, then each library in the order its component was met, its files in code point order of their paths, and `ae.lock` last. A library's directory is made whole and durable under a temporary name and then moved into place, so a stop never leaves part of one. Two components that carry the same files share one directory, which is stored once. A refused or failed run may leave a library's directory whose files have the fingerprint of its path, as it may leave a jar.

      `R-DIST-50`. A component that brought a library is one `added` line or one member of `added`, with the fingerprint of its jar. A component whose locked jar changed is a line `replaced: <id> <old> -> <new>` instead, each side the release its jar gives, if any, and the fingerprint, and with `--json` it is a member of `added` with its new fingerprint. A run that replaced or removed a locked library also names each such library after the components, in code point order of their ids: a line `library replaced: <id> <old> -> <new>` or `library removed: <id> <old>`, or, with `--json`, a member `libraries` of the finished event holding objects with `id`, `from` and, unless removed, `to`. No other result of the command has the member.

      `R-DIST-51`. With `--replace`, a run may change the library locked under an id when the run may replace that component and chooses another jar for it, the site holds the jar the lock names with the locked fingerprint, that jar carries the library the lock names, and either nothing is at the place of the library's directory, not even a link, or the files of the directory there still have that fingerprint. The lock then names the library of the new jar, or none under the id when the new jar carries none, and the old directory stays. The other refusals of `R-DIST-46` give a reason with `--replace` that says which condition failed and what to do. An index search judges each release it considers against the lock it started from, and the first release whose library it may not change ends the search with that refusal alone. With `--replace`, when that release was not pinned with `--version`, the reason ends by naming it if the library did not come with the component. The other reasons say how to clear the way for the same command.

      `R-DIST-52`. When only the last of those conditions fails, because the directory's files were edited or because something that is not a directory is at its place, such as a plain file or a link whose target is not there, the run is refused with the `AE8007` finding a load gives there, with a reason, and what is there stays. A run in which any component is refused stores and locks nothing of the others. When the place cannot be looked at, the run ends as an I/O failure, since nothing shows that it is empty. The place is looked at again after the jars and libraries are stored, just before the lock is moved into place, and a change there by then is refused the same. What the run stored may stay, and no `ae.lock` is written.

      ## Removing

      The rules are in [component versions](../../../../contracts/component-versions.md#removing). The engine's own tests hold the refusals that need a built world or an edited library.

      `R-DIST-53`. `ae component remove <id>...` takes the components out of `ae.lock`, each with the library that came with it, writes no other file and sends no request. The result has a line `removed: <id> <jar>` for each component, with the release its jar gives, if any, and the fingerprint, then a line `library removed: <id> <library>` for each library, both in code point order of the ids. With `--json`, the started event has the ids as `ids`, and the finished event has `removed`, `left` and, when a library was removed, `libraries`.

      `R-DIST-54`. All ids of a run are judged together against the lock that would remain. Every refusal is reported in code point order of the ids, and a refused run leaves `ae.lock` as it is.

      ## Cases

      """;
}
