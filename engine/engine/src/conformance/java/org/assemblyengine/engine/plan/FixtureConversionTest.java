package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.language.syntax.Parser;
import org.assemblyengine.engine.language.syntax.Syntax;
import org.assemblyengine.engine.language.syntax.Utf8;
import org.assemblyengine.engine.registry.ComponentRegistry;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.MemberPresentationFixtures;
import org.assemblyengine.engine.schema.Tree;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Every design file of the fixtures is a fixed point of the fixing of a site: running the core of
/// `ae fix` on the files of each site, bound against the kinds its case describes or the components
/// its lock names, changes nothing. A file a case expects a command to write is in canonical form;
/// every other file is only fixed, never reflowed, since a case may read it for its layout or for
/// the positions of its tokens.
///
/// A site is bound against the kinds that declare everything its designs write, such as the `on`
/// and `slot` of a part. A site that no lock, scenario, catalog or kinds file describes is bound by
/// the kernel alone, which is right only for a site that uses no component, and the test fails for
/// any other.
class FixtureConversionTest {
  private static final Path BUILT = Path.of(System.getProperty("assembly.fixtureRoot"));
  // Areas whose files are the contracts' own examples of both syntaxes.
  private static final Set<String> SKIPPED = Set.of("fix", "tuned-syntax");
  // The contracts index, whose rows give each area's conformance run. An area whose run is off
  // holds a contract the engine does not implement yet, such as a member type `Kinds.Type` has no
  // constant for, so its designs are bound from the change that switches the run on.
  private static final Path INDEX = Path.of("src", "conformance", "resources", "fixture-runs.txt");
  private static final Pattern RUN =
      Pattern.compile("^([^/\\s]+)(?:/\\S+)?[ \\t]+(\\S+)(?:[ \\t]+\\S+)?$", Pattern.MULTILINE);
  // The design files of a case that a test binds one at a time, each with the case's site file.
  private static final Set<String> NOT_SITE = Set.of("site.ae");

  private final Map<Path, byte[]> changes = new TreeMap<>();
  private final List<String> unbound = new ArrayList<>();

  @Test
  void everyFixtureFileIsAFixedPointOfTheCore() throws IOException {
    for (Path root : roots(BUILT, Files.readString(INDEX, StandardCharsets.UTF_8))) {
      convert(root);
    }

    assertEquals(List.of(), unbound);
    assertEquals(List.of(), changes.keySet().stream().map(BUILT::relativize).toList());
  }

  @Test
  void anAreaIsSkippedExactlyWhileItsRunIsOff() {
    String index =
        """
        waiting off
        waiting/more off
        running engine
        running off
        running/nested off
        outer off
        outer/inner engine
        """;

    assertEquals(Set.of("waiting"), offAreas(index));
    assertEquals(Set.of(), offAreas(index.replace(" off", " engine")));
  }

  @Test
  void findingNoSiteIsAFailure(@TempDir Path built) throws IOException {
    Files.writeString(
        Files.createDirectories(built.resolve("waiting/case")).resolve("site.ae"), "");
    Path empty = Files.createDirectories(built.resolve("empty"));

    assertThrows(IllegalStateException.class, () -> roots(built, "waiting off\n"));
    assertThrows(IllegalStateException.class, () -> roots(empty, ""));
    assertEquals(List.of(built.resolve("waiting/case")), roots(built, ""));
  }

  // The sites ---------------------------------------------------------------------------------

  /// The directories that directly hold a design file and sit under no directory that does, apart
  /// from the directories whose names start with a dot and the areas the index skips. Finding none
  /// is a failure, since a test that converts nothing would pass whatever the fixtures hold.
  private static List<Path> roots(Path built, String index) throws IOException {
    Set<String> off = offAreas(index);
    var found = new ArrayList<Path>();
    try (Stream<Path> walk = Files.walk(built)) {
      walk.filter(Files::isDirectory)
          .filter(directory -> !directory.equals(built))
          .filter(directory -> !hidden(built, directory))
          .filter(directory -> !SKIPPED.contains(area(built, directory)))
          .filter(directory -> !off.contains(area(built, directory)))
          .filter(FixtureConversionTest::holdsDesign)
          .sorted()
          .forEach(found::add);
    }
    var roots = new ArrayList<Path>();
    for (Path candidate : found) {
      if (roots.stream().noneMatch(candidate::startsWith)) {
        roots.add(candidate);
      }
    }
    if (roots.isEmpty()) {
      throw new IllegalStateException("no fixture site under " + built);
    }
    return roots;
  }

  /// The areas whose every row in the index, the rows of a directory inside the area among them,
  /// has its run off. An area that a run that is on also governs stays bound.
  private static Set<String> offAreas(String index) {
    var off = new TreeSet<String>();
    var on = new TreeSet<String>();
    Matcher row = RUN.matcher(index);
    while (row.find()) {
      (row.group(2).equals("off") ? off : on).add(row.group(1));
    }
    off.removeAll(on);
    return off;
  }

  private static boolean hidden(Path built, Path directory) {
    for (Path name : built.relativize(directory)) {
      if (name.toString().startsWith(".")) return true;
    }
    return false;
  }

  private static boolean holdsDesign(Path directory) {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.anyMatch(
          entry -> Files.isRegularFile(entry) && entry.getFileName().toString().endsWith(".ae"));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String area(Path directory) {
    return area(BUILT, directory);
  }

  private static String area(Path built, Path directory) {
    return built.relativize(directory).getName(0).toString();
  }

  /// The directory of the case that holds a site, which holds `kinds.txt` and the other files that
  /// describe the case.
  private static Path caseOf(Path root) {
    Path relative = BUILT.relativize(root);
    return BUILT.resolve(relative.subpath(0, Math.min(2, relative.getNameCount())));
  }

  private void convert(Path root) throws IOException {
    Path caseDirectory = caseOf(root);
    if (Files.exists(root.resolve("ae.lock")) && loaded(root, root)) {
      return;
    }

    if (catalog(root)) {
      return;
    }

    Path kindsFile = caseDirectory.resolve("kinds.txt");
    if (!Files.exists(kindsFile)) {
      kindsFile = BUILT.resolve(area(root)).resolve("base/kinds.txt");
    }
    Path home = caseDirectory;
    List<Path> bases = bases(caseDirectory);
    for (Path base : bases) {
      if (!Files.exists(kindsFile) && Files.exists(base.resolveSibling("kinds.txt"))) {
        kindsFile = base.resolveSibling("kinds.txt");
        home = base.getParent();
      }
    }
    if (!Files.exists(kindsFile)) {
      for (Path base : bases) {
        if (Files.exists(base.resolve("ae.lock")) && loaded(root, base)) {
          return;
        }
      }
      kernelOnly(root, bases);
      return;
    }

    String kindsArea = BUILT.relativize(kindsFile).getName(0).toString();
    boolean oneLine = kindsArea.equals("language") || kindsArea.equals("lowering");
    Kinds kinds = inferred(kinds(home, kindsFile, oneLine), root);
    site(root, kinds, Files.exists(root.resolve("design.ae")));
  }

  /// Fixes the files of `root` against the components the lock of `lockRoot` names, and says
  /// whether they loaded. A lock may name a component that cannot load, such as a jar built for a
  /// class level this JVM lacks, because the site uses none of it.
  private boolean loaded(Path root, Path lockRoot) throws IOException {
    try {
      if (ComponentRegistry.load(lockRoot) instanceof Outcome.Done<Loaded> done) {
        site(root, done.value().kinds(), false);
        return true;
      }
    } catch (UnsupportedClassVersionError notLoadable) {
      return false;
    }
    return false;
  }

  /// Fixes a site that names no component against the kernel alone. A site is kernel-only when none
  /// of its design files has a `uses` entry, a rule the test states and does not infer from a
  /// failure to bind, so no site passes by default. A site that uses a component no lock, scenario
  /// or kinds file describes is a failure, since nothing binds it.
  private void kernelOnly(Path root, List<Path> bases) throws IOException {
    var files = new ArrayList<byte[]>();
    for (String path : SiteDirectory.list(root, List.of())) {
      files.add(SiteDirectory.read(root, path));
    }
    Path baseSite = BUILT.resolve(area(root)).resolve("base/site/site.ae");
    if (Files.exists(baseSite)) {
      files.add(Files.readAllBytes(baseSite));
    }
    for (Path base : bases) {
      for (String path : SiteDirectory.list(base, List.of())) {
        files.add(SiteDirectory.read(base, path));
      }
    }

    if (files.stream().anyMatch(FixtureConversionTest::usesComponents)) {
      unbound.add(BUILT.relativize(root).toString());
    } else {
      site(root, Kinds.NONE, false);
    }
  }

  /// Whether a design file has a block with a nonempty `uses` list. A file that does not parse uses
  /// nothing, since a case about the failure is read as written.
  private static boolean usesComponents(byte[] file) {
    if (!(Utf8.decode("site.ae", file) instanceof Utf8.Decoded.Valid valid)
        || !(Parser.parse(valid.source()) instanceof Parser.Result.Matched matched)) {
      return false;
    }
    for (Syntax.FileItem item : matched.tree().items()) {
      if (!(item instanceof Syntax.Block block)) continue;
      for (Syntax.Entry entry : block.body().entries()) {
        if (entry instanceof Syntax.Member member
            && member.name().text().equals("uses")
            && member.value() instanceof Syntax.ListValue list
            && list.entries().stream().anyMatch(listed -> listed instanceof Syntax.Value)) {
          return true;
        }
      }
    }
    return false;
  }

  /// The sites a case starts from, which its own site is laid over: the `base` of its scenario or
  /// the one site its `base.txt` names.
  private static List<Path> bases(Path caseDirectory) throws IOException {
    var bases = new ArrayList<Path>();
    Path scenario = caseDirectory.resolve("scenario.json");
    if (Files.exists(scenario)) {
      for (Tree base : MemberPresentationFixtures.read(scenario).member("base").array()) {
        bases.add(BUILT.resolve(base.string()));
      }
    }
    Path named = caseDirectory.resolve("base.txt");
    if (Files.exists(named)) {
      bases.add(BUILT.resolve(Files.readString(named, StandardCharsets.UTF_8).strip()));
    }
    return bases;
  }

  /// Fixes the files of a site, or, for a case of loose design files, each file with the case's
  /// site file or one that uses every component.
  private void site(Path root, Kinds kinds, boolean loose) throws IOException {
    List<String> libraries = List.copyOf(kinds.libraries().keySet());
    var files = new LinkedHashMap<String, byte[]>();
    for (String path : SiteDirectory.list(root, libraries)) {
      files.put(path, SiteDirectory.read(root, path));
    }
    // A case that is laid over its area's base site binds with the base's site file.
    Path baseSite = BUILT.resolve(area(root)).resolve("base/site/site.ae");
    if (!files.containsKey("site.ae") && Files.exists(baseSite)) {
      files.put("site.ae", Files.readAllBytes(baseSite));
    }
    if (!loose) {
      fixFiles(root, files, kinds);
      return;
    }

    byte[] siteFile = files.get("site.ae");
    if (siteFile == null) {
      var uses = new ArrayList<String>();
      kinds.components().keySet().forEach(component -> uses.add("\"" + component + "\""));
      siteFile =
          String.format(
                  "site s { language = 1 dimension = \"minecraft:overworld\" "
                      + "bounds = { min = [0, 0, 0] max = [9, 9, 9] } uses = [%s] }\n",
                  String.join(", ", uses))
              .getBytes(StandardCharsets.UTF_8);
    }
    for (Map.Entry<String, byte[]> design : files.entrySet()) {
      if (NOT_SITE.contains(design.getKey()) || design.getKey().contains("/")) continue;
      var alone = new LinkedHashMap<String, byte[]>();
      alone.put("site.ae", siteFile);
      alone.put(design.getKey(), design.getValue());
      fixFiles(root, alone, kinds, design.getKey());
    }
  }

  private void fixFiles(Path root, Map<String, byte[]> files, Kinds kinds, String... only) {
    Outcome<SiteFixes.Result> fixed =
        SiteFixes.passes(files, kinds, bound -> SiteCheck.inspect(bound, kinds, _ -> false));
    if (fixed instanceof Outcome.Refused<SiteFixes.Result>) {
      // A file that fails to parse is a case about the failure and is read as written.
      return;
    }

    var result = ((Outcome.Done<SiteFixes.Result>) fixed).value();
    // A library's files are the author's, so the fixes leave them, but a case that expects the
    // canonical form of a site expects its libraries' files in it too.
    files.forEach((path, original) -> {
      if (!result.files().containsKey(path)
          && expectsCanonical(root.resolve(path))
          && Formatter.format(path, original) instanceof Outcome.Done<CanonicalText> done
          && !Arrays.equals(original, done.value().bytes())) {
        changes.put(root.resolve(path), done.value().bytes());
      }
    });
    List<String> wanted = Arrays.asList(only);
    result
        .files()
        .forEach((path, bytes) -> {
          if (!wanted.isEmpty() && !wanted.contains(path)) return;
          if (path.equals("site.ae") && !Files.exists(root.resolve(path))) return;
          byte[] original = files.get(path);
          byte[] wantedBytes =
              expectsCanonical(root.resolve(path)) ? canonical(path, bytes) : bytes;
          if (!Arrays.equals(original, wantedBytes)) {
            changes.put(root.resolve(path), wantedBytes);
          }
        });
  }

  /// Whether a file is what a case expects a command to write, which is canonical form, rather than
  /// a design a test reads as it is laid out.
  private static boolean expectsCanonical(Path file) {
    Path relative = BUILT.relativize(file);
    for (Path name : relative.getParent() == null ? List.<Path>of() : relative.getParent()) {
      if (Set.of("canonical", "after", "expected").contains(name.toString())) return true;
    }
    // A settings case without a `canonical.ae` holds its files in canonical form.
    if (relative.getName(0).toString().equals("settings")) {
      return !Files.exists(file.resolveSibling("canonical.ae"))
          || relative.getFileName().toString().equals("canonical.ae");
    }
    return relative.getFileName().toString().equals("canonical.ae");
  }

  private static byte[] canonical(String path, byte[] bytes) {
    return ((Outcome.Done<CanonicalText>) Formatter.format(path, bytes)).value().bytes();
  }

  // The kinds of a case ------------------------------------------------------------------------

  /// Fixes the sites of the areas whose kinds are the JSON catalog of their base directory, and
  /// says whether the root was one of them.
  private boolean catalog(Path root) throws IOException {
    String area = area(root);
    Path base = BUILT.resolve(area).resolve("base");
    if (area.equals("site-setting-presentation") && root.getFileName().toString().equals("site")) {
      site(root, catalogKinds(base.resolve("components.json")), false);
      return true;
    }
    if (!area.equals("member-presentation")) {
      return false;
    }

    Kinds kinds = catalogKinds(base.resolve("components.json"));
    String name = root.getFileName().toString();
    if (name.equals("base")) {
      pair(root, "site.ae", "profiles.ae", kinds);
      pair(root, "terrain-site.ae", "terrain.ae", kinds);
      return true;
    }
    if (name.equals("condition-neutrality")) {
      pair(base, "terrain-site.ae", "missing.ae", kinds, root);
      return true;
    }
    if (Files.exists(root.resolve("design.ae"))) {
      pair(base, "site.ae", "design.ae", kinds, root);
    } else {
      site(root, kinds, false);
    }
    return true;
  }

  private void pair(Path root, String site, String design, Kinds kinds) throws IOException {
    pair(root, site, design, kinds, root);
  }

  /// Fixes one design bound with a site file, each in its own directory.
  private void pair(Path siteRoot, String site, String design, Kinds kinds, Path designRoot)
      throws IOException {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("site.ae", Files.readAllBytes(siteRoot.resolve(site)));
    files.put(design, Files.readAllBytes(designRoot.resolve(design)));
    fixFiles(designRoot, files, kinds, design);
  }

  /// The kinds and groups of settings a catalog of components declares, with the types, words and
  /// fields its members give.
  private static Kinds catalogKinds(Path catalog) throws IOException {
    var components = new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>();
    var groups = new TreeMap<String, Kinds.Group>();
    Tree tree = MemberPresentationFixtures.read(catalog);
    tree.entries()
        .forEach((component, declaration) -> {
          var kinds = new TreeMap<String, Map<String, Kinds.Declared>>();
          declaration
              .entries()
              .forEach((name, kind) -> {
                Map<String, Kinds.Declared> members = catalogMembers(kind);
                if (kind.optional("part").map(Tree::bool).orElse(false)) {
                  members.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
                  members.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
                }
                if (name.equals("settings")) {
                  groups.put(component, new Kinds.Group(kind.member("group").string(), members));
                } else {
                  kinds.put(name, members);
                }
              });
          components.put(component, kinds);
        });
    return new Kinds(components, Map.of(), Map.of(), groups);
  }

  private static Map<String, Kinds.Declared> catalogMembers(Tree kind) {
    var members = new LinkedHashMap<String, Kinds.Declared>();
    for (Tree member : kind.member("members").array()) {
      Kinds.Type type = Kinds.Type.valueOf(member.member("type").string());
      var fields = new ArrayList<Kinds.Field>();
      member
          .optional("fields")
          .ifPresent(entries -> {
            for (Tree field : entries.array()) {
              fields.add(
                  new Kinds.Field(
                      field.member("name").string(),
                      Kinds.Type.valueOf(field.member("type").string()),
                      field.optional("optional").map(Tree::bool).orElse(false),
                      words(field)));
            }
          });
      members.put(
          member.member("name").string(),
          new Kinds.Declared(
              type,
              member.optional("optional").map(Tree::bool).orElse(false),
              words(member),
              fields,
              false));
    }
    return members;
  }

  private static List<String> words(Tree member) {
    return member.optional("words").map(MemberPresentationFixtures::words).orElse(List.of());
  }

  /// The kinds with the fields of each records member that declares none taken from the records the
  /// case's design gives it: an integer, a box, a number, or a choice of the strings and words the
  /// records hold.
  private static Kinds inferred(Kinds kinds, Path root) throws IOException {
    Path design = root.resolve("design.ae");
    if (!Files.exists(design)) return kinds;

    var decoded = Utf8.decode("design.ae", Files.readAllBytes(design));
    if (!(decoded instanceof Utf8.Decoded.Valid valid)
        || !(Parser.parse(valid.source()) instanceof Parser.Result.Matched matched)) {
      return kinds;
    }

    var components = new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>();
    kinds
        .components()
        .forEach((component, byKind) -> {
          var kindsOf = new TreeMap<String, Map<String, Kinds.Declared>>();
          byKind.forEach((kind, members) -> {
            var declared = new LinkedHashMap<String, Kinds.Declared>();
            members.forEach((name, member) ->
                declared.put(
                    name,
                    member.type() == Kinds.Type.RECORDS && member.fields().isEmpty()
                        ? new Kinds.Declared(
                            member.type(),
                            member.optional(),
                            List.of(),
                            fieldsOf(matched.tree(), name),
                            false)
                        : member));
            kindsOf.put(kind, declared);
          });
          components.put(component, kindsOf);
        });
    return new Kinds(
        components, kinds.roles(), kinds.libraries(), kinds.groups(), kinds.libraryIds());
  }

  private static List<Kinds.Field> fieldsOf(Syntax.FileTree tree, String member) {
    var fields = new LinkedHashMap<String, Kinds.Type>();
    var words = new LinkedHashMap<String, Set<String>>();
    for (Syntax.FileItem item : tree.items()) {
      if (!(item instanceof Syntax.Block block)) continue;
      for (Syntax.Entry entry : block.body().entries()) {
        if (entry instanceof Syntax.Member found
            && found.name().text().equals(member)
            && found.value() instanceof Syntax.ListValue list) {
          for (Syntax.Value record : list.items()) {
            if (record instanceof Syntax.RecordValue fieldsOfRecord) {
              fieldsOfRecord.entries().forEach(field -> addField(field, fields, words));
            }
          }
        }
      }
    }

    var declared = new ArrayList<Kinds.Field>();
    fields.forEach((name, type) ->
        declared.add(new Kinds.Field(name, type, List.copyOf(words.getOrDefault(name, Set.of())))));
    return declared;
  }

  private static void addField(
      Syntax.Entry entry, Map<String, Kinds.Type> fields, Map<String, Set<String>> words) {
    if (!(entry instanceof Syntax.Member field)) return;

    String name = field.name().text();
    switch (field.value()) {
      case Syntax.IntegerValue _ -> fields.putIfAbsent(name, Kinds.Type.INTEGER);
      case Syntax.StringValue string -> choice(name, string.text(), fields, words);
      case Syntax.WordValue word -> choice(name, word.text(), fields, words);
      case Syntax.Placeholder _ -> throw new AssertionError("expected an ordinary design");
      case Syntax.NumberValue _ -> fields.putIfAbsent(name, Kinds.Type.NUMBER);
      case Syntax.ListValue _, Syntax.RecordValue _ -> fields.putIfAbsent(name, Kinds.Type.BOX);
    }
  }

  private static void choice(
      String name, String text, Map<String, Kinds.Type> fields, Map<String, Set<String>> words) {
    fields.putIfAbsent(name, Kinds.Type.CHOICE);
    words.computeIfAbsent(name, _ -> new java.util.LinkedHashSet<>()).add(text);
  }

  private static Kinds kinds(Path caseDirectory, Path file, boolean oneLine) throws IOException {
    var components = new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>();
    var groups = new TreeMap<String, Kinds.Group>();
    List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
    if (oneLine) {
      oneLineKinds(lines, components);
    } else {
      sectionKinds(lines, components, groups);
    }

    var libraries = new TreeMap<String, List<String>>();
    var libraryIds = new TreeMap<String, String>();
    Path libraryFile = caseDirectory.resolve("libraries.txt");
    if (Files.isRegularFile(libraryFile)) {
      for (String line : Files.readAllLines(libraryFile, StandardCharsets.UTF_8)) {
        List<String> fields = List.of(line.split(" "));
        libraries.put(".ae/libraries/" + fields.get(1), fields.subList(2, fields.size()));
        libraryIds.put(fields.getFirst(), ".ae/libraries/" + fields.get(1));
      }
    }
    var roles = new TreeMap<String, Set<String>>();
    Path roleFile = caseDirectory.resolve("roles.txt");
    if (Files.isRegularFile(roleFile)) {
      for (String line : Files.readAllLines(roleFile, StandardCharsets.UTF_8)) {
        int space = line.indexOf(' ');
        roles
            .computeIfAbsent(line.substring(0, space), _ -> new TreeSet<>())
            .add(line.substring(space + 1));
      }
    }
    return new Kinds(components, roles, libraries, groups, libraryIds);
  }

  /// `component kind [part] member:type ...`, one kind to a line.
  private static void oneLineKinds(
      List<String> lines, Map<String, Map<String, Map<String, Kinds.Declared>>> components) {
    for (String line : lines) {
      List<String> fields = List.of(line.split(" "));
      Map<String, Map<String, Kinds.Declared>> kinds =
          components.computeIfAbsent(fields.getFirst(), _ -> new TreeMap<>());
      if (fields.size() == 1) continue;

      var members = new LinkedHashMap<String, Kinds.Declared>();
      int from = 2;
      if (fields.size() > 2 && fields.get(2).equals("part")) {
        members.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
        members.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
        from = 3;
      }
      for (String member : fields.subList(from, fields.size())) {
        int colon = member.indexOf(':');
        String type = member.substring(colon + 1).toUpperCase(Locale.ROOT);
        members.put(member.substring(0, colon), Kinds.Declared.required(Kinds.Type.valueOf(type)));
      }
      kinds.put(fields.get(1), members);
    }
  }

  /// The sections of `component`, `kind`, `group`, `member` and `field` lines.
  private static void sectionKinds(
      List<String> lines,
      Map<String, Map<String, Map<String, Kinds.Declared>>> components,
      Map<String, Kinds.Group> groups) {
    String component = "fixture";
    Map<String, Kinds.Declared> current = null;
    String lastRecords = null;
    var groupMembers = new LinkedHashMap<String, Map<String, Kinds.Declared>>();
    var groupNames = new LinkedHashMap<String, String>();
    components.computeIfAbsent(component, _ -> new TreeMap<>());

    for (String line : lines) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "component" -> {
          component = fields.get(1);
          components.computeIfAbsent(component, _ -> new TreeMap<>());
          current = null;
        }
        case "kind", "kernel", "part" -> {
          current = new LinkedHashMap<>();
          if (!fields.getFirst().equals("kernel")) {
            components.get(component).put(fields.get(1), current);
            if (fields.getFirst().equals("part")
                || (fields.size() > 2 && fields.get(2).equals("part"))) {
              current.put("on", Kinds.Declared.required(Kinds.Type.ELEMENT));
              current.put("slot", Kinds.Declared.required(Kinds.Type.SLOT));
            }
          }
        }
        case "group" -> {
          groupNames.put(component, fields.get(1));
          current = new LinkedHashMap<>();
          groupMembers.put(component, current);
        }
        case "member", "setting" -> {
          if (current == null) break;
          lastRecords = fields.get(2).equals("RECORDS") ? fields.get(1) : lastRecords;
          current.put(fields.get(1), member(fields.subList(2, fields.size())));
        }
        case "field" -> {
          if (current == null || lastRecords == null) break;
          boolean longForm = fields.size() >= 4 && isType(fields.get(3)) && !isType(fields.get(2));
          Kinds.Declared owner = current.get(longForm ? fields.get(1) : lastRecords);
          List<String> spec = fields.subList(longForm ? 2 : 1, fields.size());
          var held = new ArrayList<>(owner.fields());
          held.add(field(spec));
          current.put(
              longForm ? fields.get(1) : lastRecords,
              new Kinds.Declared(owner.type(), owner.optional(), owner.choices(), held, false));
        }
        default -> {}
      }
    }
    groupMembers.forEach(
        (owner, members) -> groups.put(owner, new Kinds.Group(groupNames.get(owner), members)));
  }

  private static boolean isType(String word) {
    return Arrays.stream(Kinds.Type.values()).anyMatch(type -> type.name().equals(word))
        || word.equals("SOLVED");
  }

  /// `type presence [words]`.
  private static Kinds.Declared member(List<String> spec) {
    boolean solved = spec.get(0).equals("SOLVED");
    Kinds.Type type = solved ? Kinds.Type.DATA_FILE : Kinds.Type.valueOf(spec.get(0));
    boolean optional = spec.size() > 1 && spec.get(1).equals("optional");
    int from = spec.size() > 1 && (optional || spec.get(1).equals("required")) ? 2 : 1;
    List<String> words = type == Kinds.Type.CHOICE ? spec.subList(from, spec.size()) : List.of();
    return new Kinds.Declared(type, optional, words, List.of(), solved);
  }

  /// `name type [presence] [words]`.
  private static Kinds.Field field(List<String> spec) {
    Kinds.Type type = Kinds.Type.valueOf(spec.get(1));
    boolean optional = spec.size() > 2 && spec.get(2).equals("optional");
    int from = spec.size() > 2 && (optional || spec.get(2).equals("required")) ? 3 : 2;
    List<String> words = type == Kinds.Type.CHOICE ? spec.subList(from, spec.size()) : List.of();
    return new Kinds.Field(spec.get(0), type, optional, words);
  }
}
