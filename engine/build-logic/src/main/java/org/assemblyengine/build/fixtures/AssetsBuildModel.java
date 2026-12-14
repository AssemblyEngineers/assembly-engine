package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.LongSummaryStatistics;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import org.assemblyengine.build.reference.ReferenceJson;

/// A run of `ae assets build` as the assets build contract has it, worked out from the sources
/// alone: which sources a line gives, which entries each supplies, which finding each earns, the
/// entries of the archive and the fingerprint of its bytes, and what the run prints. It shares no
/// code with the tool, and it never writes a file: a working directory is a [Tree] of the files of
/// a case, and a folder whose name ends in `.jar` or `.zip` stands for the zip file of its files.
final class AssetsBuildModel {
  static final String MANIFEST = "assembly-assets.json";
  static final String CODE = "AE7020";

  private static final int LAST_LEVEL = 8;
  private static final int ZIP64_ENTRIES = 65_535;
  private static final String ZEROS = "~zeros";
  private static final String SYMLINK = "~symlink";
  private static final String UNREADABLE = "~unreadable";
  private static final String UNLISTABLE = "~unlistable";
  private static final Pattern DUPLICATE = Pattern.compile("(.*)#[0-9]+");
  private static final Pattern ASSET =
      Pattern.compile(
          "assets/([a-z0-9_.-]+)/(?:(?:blockstates|models)/(.+)\\.json|textures/(.+)\\.png)");
  private static final Pattern PART = Pattern.compile("[a-z0-9_.-]+");
  private static final Pattern NESTED = Pattern.compile("META-INF/(jars|jarjar)/([^/]*\\.jar)");
  private static final Comparator<String> CODE_POINTS = ReferenceJson::compareCodePoints;
  private static final long ZEROS_BLOCK = 1 << 20;
  private static final HexFormat HEX = HexFormat.of();

  private final long entryBound;
  private final long totalBound;
  private final long nestedBound;
  private final String template;

  /// The model for the bounds and the message template the contract and the catalog give.
  AssetsBuildModel(long entryBound, long totalBound, long nestedBound, String template) {
    this.entryBound = entryBound;
    this.totalBound = totalBound;
    this.nestedBound = nestedBound;
    this.template = template;
  }

  /// What an entry of a zip file, or a path of a working directory, holds.
  sealed interface Payload permits Content, Zip, Folder {}

  /// The bytes of an entry or a file, or a run of zero bytes that is too long to write out.
  sealed interface Content extends Payload permits Literal, Zeros {
    long length();

    static Content zeros(long length) {
      return length == 0 ? new Literal(new byte[0]) : new Zeros(length);
    }
  }

  /// Bytes written out.
  record Literal(byte[] bytes) implements Content {
    @Override
    public long length() {
      return bytes.length;
    }

    @Override
    public boolean equals(Object other) {
      return other instanceof Literal literal && Arrays.equals(bytes, literal.bytes);
    }

    @Override
    public int hashCode() {
      return Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
      return "Literal[" + bytes.length + " bytes]";
    }
  }

  /// A run of zero bytes.
  record Zeros(long length) implements Content {}

  /// A zip file: its entries, as a conformance test would write them.
  record Zip(List<Raw> entries) implements Payload {}

  /// A folder that is not a zip file.
  record Folder() implements Payload {}

  /// An entry of a zip file.
  record Raw(String name, Payload payload) {}

  /// The files of a working directory by path, with `/` between the names of a path.
  record Tree(
      NavigableMap<String, Content> files,
      NavigableMap<String, String> links,
      Set<String> unreadable) {
    /// Reads the files below a directory. A file whose name ends in `~zeros` stands for as many
    /// zero bytes as its content says, under the name without the suffix. One that ends in
    /// `~symlink` stands for a symbolic link of that name to the path its content gives, relative
    /// to the folder of the link, one that ends in `~unreadable` for a file the system refuses to
    /// read, and one that ends in `~unlistable` for a folder it refuses to list.
    static Tree read(Path root) throws IOException {
      var files = new TreeMap<String, Content>(CODE_POINTS);
      var links = new TreeMap<String, String>(CODE_POINTS);
      var unreadable = new TreeSet<String>(CODE_POINTS);
      if (!Files.isDirectory(root)) {
        return new Tree(files, links, unreadable);
      }

      try (Stream<Path> walk = Files.walk(root)) {
        for (Path path : walk.filter(Files::isRegularFile).toList()) {
          String name = dotted(root.relativize(path).toString().replace('\\', '/'));
          byte[] bytes = Files.readAllBytes(path);
          if (name.endsWith(ZEROS)) {
            files.put(
                name.substring(0, name.length() - ZEROS.length()),
                Content.zeros(Long.parseLong(new String(bytes, StandardCharsets.UTF_8).strip())));
          } else if (name.endsWith(SYMLINK)) {
            links.put(
                name.substring(0, name.length() - SYMLINK.length()),
                new String(bytes, StandardCharsets.UTF_8).strip());
          } else if (name.endsWith(UNLISTABLE)) {
            unreadable.add(name.substring(0, name.length() - UNLISTABLE.length()));
          } else if (name.endsWith(UNREADABLE)) {
            unreadable.add(name.substring(0, name.length() - UNREADABLE.length()));
            files.put(name.substring(0, name.length() - UNREADABLE.length()), new Literal(bytes));
          } else {
            files.put(name, new Literal(bytes));
          }
        }
      }
      return new Tree(files, links, unreadable);
    }

    // A folder cannot be named `.` or `..`, so a name of a path that is `~dot` or `~dotdot` stands
    // for one.
    private static String dotted(String name) {
      var parts = new ArrayList<String>();
      for (String part : name.split("/")) {
        parts.add(part.equals("~dot") ? "." : part.equals("~dotdot") ? ".." : part);
      }
      return String.join("/", parts);
    }

    /// The files of this tree with those of another laid over them, each replacing the file of its
    /// name.
    Tree overlay(Tree over) {
      var files = new TreeMap<String, Content>(CODE_POINTS);
      files.putAll(this.files);
      files.putAll(over.files);
      var links = new TreeMap<String, String>(CODE_POINTS);
      links.putAll(this.links);
      links.putAll(over.links);
      var unreadable = new TreeSet<String>(CODE_POINTS);
      unreadable.addAll(this.unreadable);
      unreadable.addAll(over.unreadable);
      return new Tree(files, links, unreadable);
    }

    boolean isFile(String path) {
      return files.containsKey(path);
    }

    boolean isFolder(String path) {
      return files.keySet().stream().anyMatch(name -> name.startsWith(path + "/"));
    }

    // The first names below a folder, in code point order.
    List<String> children(String folder) {
      var names = new TreeSet<String>(CODE_POINTS);
      for (String name : files.keySet()) {
        if (name.startsWith(folder + "/")) {
          String rest = name.substring(folder.length() + 1);
          names.add(rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest);
        }
      }
      return List.copyOf(names);
    }
  }

  /// A finding of `AE7020`: its cause and the part its message names.
  record Item(String cause, String name) {}

  /// The archive a run writes: its entries in order and the fingerprint of its bytes.
  record Archive(NavigableMap<String, Content> entries, String fingerprint) {}

  /// What a run prints and how it ends. A run that fails to write has the lines before the failure
  /// in `stdout` and `failed` set.
  ///
  /// @param findings the findings of a refusal
  /// @param archive the archive of a run that finishes
  /// @param failed whether the run ends in an I/O failure of the archive's write
  /// @param facts the situations the run is, which the check holds the fixtures to
  /// @param faultPath the path the I/O failure of a run that fails names
  record Outcome(
      int exit,
      String stdout,
      List<Item> findings,
      Optional<Archive> archive,
      boolean failed,
      String faultPath,
      Set<String> facts) {}

  /// One source of a run, lowest first.
  private record Source(
      String kind, String name, String label, NavigableMap<String, Content> entries) {}

  /// A source path is used in findings, while a shorter label goes into the manifest.
  private record Input(Kind kind, String path, String label) {
    Input nested(String entry) {
      return new Input(Kind.MOD, path + "!/" + entry, label + "!/" + entry);
    }
  }

  private record EntrySizes(long total, long largest, long oversized) {
    static EntrySizes measure(Iterable<Content> entries, long entryBound) {
      var sizes = new LongSummaryStatistics();
      long oversized = 0;
      for (Content entry : entries) {
        long length = entry.length();
        sizes.accept(length);
        if (length > entryBound) {
          oversized++;
        }
      }
      return new EntrySizes(sizes.getSum(), sizes.getCount() == 0 ? 0 : sizes.getMax(), oversized);
    }
  }

  private enum Kind {
    CLIENT,
    MOD,
    PACK;

    String manifestName() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /// A duplicate matters only when the source kind reads that name.
  private record ArchiveEntries(
      Map<String, Raw> read, Set<String> duplicateRead, Set<String> duplicateUnread) {
    static ArchiveEntries scan(Kind kind, Zip zip) {
      var read = new TreeMap<String, Raw>(CODE_POINTS);
      var unread = new TreeSet<String>(CODE_POINTS);
      var duplicateRead = new TreeSet<String>(CODE_POINTS);
      var duplicateUnread = new TreeSet<String>(CODE_POINTS);
      for (Raw raw : zip.entries()) {
        if (reads(kind, raw.name())) {
          if (read.put(raw.name(), raw) != null) {
            duplicateRead.add(raw.name());
          }
        } else if (!unread.add(raw.name())) {
          duplicateUnread.add(raw.name());
        }
      }
      return new ArchiveEntries(read, duplicateRead, duplicateUnread);
    }

    private static boolean reads(Kind kind, String name) {
      return takes(name)
          || (kind == Kind.MOD && NESTED.matcher(name).matches())
          || (kind == Kind.CLIENT && name.equals("version.json"));
    }
  }

  /// Runs the build for an accepted line in a working directory.
  ///
  /// @param foldCase whether the file system the case needs ignores the case of names
  Outcome run(AssetsBuildLine.Build line, boolean json, Tree tree, boolean foldCase) {
    return new Run(line, json, tree, foldCase).run();
  }

  /// The message of a finding.
  String message(Item item) {
    return template.replace("{name}", item.name()).replace("{cause}", item.cause());
  }

  private final class Run {
    private final AssetsBuildLine.Build line;
    private final boolean json;
    private final Tree tree;
    private final TreePaths paths;
    private final List<Item> findings = new ArrayList<>();
    private final List<Source> sources = new ArrayList<>();
    private final Set<String> facts = new TreeSet<>();
    // The finding of a mods folder that is missing, which stands after the client jar's.
    private Item modsFolder;
    // The source a run cannot read, which ends the run.
    private String unreadableSource;

    Run(AssetsBuildLine.Build line, boolean json, Tree tree, boolean foldCase) {
      this.line = line;
      this.json = json;
      this.tree = tree;
      this.paths = new TreePaths(tree, foldCase);
    }

    Outcome run() {
      var lines = new ArrayList<String>();
      lines.add(
          event(
              "command",
              text("assets build"),
              "event",
              text("started"),
              "game",
              text(line.game()),
              "out",
              text(line.out())));
      if (outputIsInput()) {
        return refuseInputAsOutput(lines);
      }

      Optional<String> unlistable = line.mods().filter(this::isUnreadable);
      if (unlistable.isPresent()) {
        unreadableSource = unlistable.get();
        facts.add("unlistable-mods-folder");
        return unreadable(lines);
      }
      List<Input> inputs = topLevelInputs();
      int read = readInputs(inputs);
      for (int done = 1; done <= read; done++) {
        lines.add(
            event("done", number(done), "event", text("progress"), "total", number(inputs.size())));
      }
      if (unreadableSource != null) {
        return unreadable(lines);
      }
      if (!findings.isEmpty() && boundsBroken()) {
        facts.add("bound-hidden-by-a-refused-source");
      }
      return findings.isEmpty() ? merged(lines) : refused(lines);
    }

    private Outcome refuseInputAsOutput(List<String> lines) {
      hiddenByTheOutput();
      var named = new ArrayList<>(line.packs());
      named.add(line.client());
      line.mods().ifPresent(named::add);
      if (named.stream().anyMatch(this::isUnreadable)) {
        facts.add("output-is-input-before-an-unreadable-source");
      } else if (json) {
        facts.add("output-is-input-as-json");
      }
      findings.add(new Item("output_is_input", line.out()));
      return refused(lines);
    }

    // Source precedence and progress count top-level inputs in the same order.
    private List<Input> topLevelInputs() {
      var inputs = new ArrayList<Input>();
      inputs.add(new Input(Kind.CLIENT, line.client(), fileName(line.client())));
      for (String mod : mods()) {
        inputs.add(new Input(Kind.MOD, join(line.mods().orElseThrow(), mod), mod));
      }
      for (String pack : line.packs()) {
        inputs.add(new Input(Kind.PACK, pack, fileName(pack)));
      }
      return inputs;
    }

    // A missing mods folder belongs between the client and any packs, without a progress event.
    private int readInputs(List<Input> inputs) {
      int read = 0;
      for (Input input : inputs) {
        if (isUnreadable(input.path())) {
          unreadableSource = input.path();
          break;
        }
        source(input, resolve(input.path()), 1);
        read++;
        if (input.kind() == Kind.CLIENT && modsFolder != null) {
          findings.add(modsFolder);
          if (!line.packs().isEmpty()) {
            facts.add("missing-mods-folder-before-the-packs");
          }
        }
      }
      return read;
    }

    private boolean isUnreadable(String path) {
      return tree.unreadable().contains(strip(path));
    }

    // A source the system refuses to read ends the run before any refusal is judged.
    private Outcome unreadable(List<String> lines) {
      facts.add(
          findings.isEmpty()
              ? "unreadable-source-ends-the-run"
              : "unreadable-source-before-a-refusal");
      var out = new StringBuilder();
      if (json) {
        lines.forEach(l -> out.append(l).append('\n'));
      } else {
        facts.add("io-failure-as-text");
      }
      return new Outcome(
          4, out.toString(), List.of(), Optional.empty(), true, unreadableSource, facts);
    }

    // What the finding of the output hides: it is decided first and alone, so a finding of a source
    // or a bound that a run without it would give is not reported.
    private void hiddenByTheOutput() {
      var probe =
          new Run(
                  new AssetsBuildLine.Build(
                      line.game(),
                      line.client(),
                      "\u0000",
                      line.mods(),
                      line.packs(),
                      line.packBeforeMods()),
                  json,
                  tree,
                  paths.foldCase())
              .run();
      if (probe.exit() == 1) {
        boolean bound = probe.findings().stream().anyMatch(i -> i.cause().startsWith("entr"));
        facts.add(
            bound ? "output-is-input-hides-a-bound" : "output-is-input-hides-a-source-finding");
      }
    }

    // Whether the sources read so far would break a bound, which a refused source hides.
    private boolean boundsBroken() {
      var kept = new TreeMap<String, Content>(CODE_POINTS);
      sources.forEach(s -> kept.putAll(s.entries()));
      EntrySizes sizes = EntrySizes.measure(kept.values(), entryBound);
      return sizes.oversized() > 0 || sizes.total() > totalBound;
    }

    // The refusals stand in the order the sources were read, and the bounds are judged only when no
    // source was refused.
    private Outcome refused(List<String> lines) {
      facts.add(json ? "json-refused" : "text-refused");
      if (findings.size() > 1) {
        facts.add("several-findings");
      }
      if (!outFolderExists()) {
        facts.add("refused-before-a-failed-write");
        if (findings.stream().anyMatch(item -> item.cause().startsWith("entr"))) {
          facts.add("bound-refusal-before-a-failed-write");
        } else if (findings.stream().anyMatch(item -> !item.cause().equals("output_is_input"))) {
          facts.add("source-refusal-before-a-failed-write");
        }
      }

      var out = new StringBuilder();
      if (json) {
        lines.forEach(l -> out.append(l).append('\n'));
        var array = new ArrayList<ReferenceJson.Json>();
        for (Item item : findings) {
          array.add(
              object(
                  "cause",
                  text(item.cause()),
                  "code",
                  text(CODE),
                  "message",
                  text(message(item)),
                  "name",
                  text(item.name())));
        }
        out.append(
                event("event", text("refused"), "findings", new ReferenceJson.JsonArray(array, 0)))
            .append('\n');
      } else {
        for (Item item : findings) {
          out.append(CODE)
              .append(' ')
              .append(item.cause())
              .append(": ")
              .append(message(item))
              .append('\n');
        }
      }
      return new Outcome(
          1, out.toString(), List.copyOf(findings), Optional.empty(), false, "", facts);
    }

    private Outcome merged(List<String> lines) {
      var kept = new TreeMap<String, Content>(CODE_POINTS);
      var owner = new TreeMap<String, Integer>(CODE_POINTS);
      for (int i = 0; i < sources.size(); i++) {
        for (Map.Entry<String, Content> entry : sources.get(i).entries().entrySet()) {
          Integer lower = owner.put(entry.getKey(), i);
          if (lower != null) {
            replaced(sources.get(lower), sources.get(i));
            facts.add(
                entry.getKey().contains("/blockstates/")
                    ? "replaced-blockstate"
                    : entry.getKey().contains("/models/") ? "replaced-model" : "replaced-texture");
          }
          kept.put(entry.getKey(), entry.getValue());
        }
      }

      // The sources in the order of reading, and the entries of one by name.
      for (int i = 0; i < sources.size(); i++) {
        for (Map.Entry<String, Content> entry : kept.entrySet()) {
          if (owner.get(entry.getKey()) == i && entry.getValue().length() > entryBound) {
            findings.add(
                new Item("entry_too_large", sources.get(i).name() + "!/" + entry.getKey()));
          }
        }
      }
      var tooLarge =
          findings.stream()
              .map(item -> item.name().substring(item.name().indexOf("!/") + 2))
              .toList();
      if (tooLarge.size() > 1 && !tooLarge.equals(tooLarge.stream().sorted(CODE_POINTS).toList())) {
        facts.add("entry-findings-by-source-before-by-name");
      }
      EntrySizes sizes = EntrySizes.measure(kept.values(), entryBound);
      if (findings.isEmpty() && sizes.total() > totalBound) {
        findings.add(new Item("entries_too_large", line.out()));
      }
      entryBoundFacts(sizes);
      totalBoundFacts(sizes);
      return findings.isEmpty() ? written(lines, kept, owner) : refused(lines);
    }

    private void entryBoundFacts(EntrySizes sizes) {
      if (sizes.largest() == entryBound) {
        facts.add("entry-at-bound");
      }
      if (sizes.oversized() == 0) {
        if (sources.stream().anyMatch(this::hasOversizedEntry)) {
          facts.add("replaced-entry-past-bound");
        }
        return;
      }
      facts.add("entry-past-bound");
      if (sizes.oversized() == 1
          && sizes.total() <= totalBound
          && sources.stream().filter(this::hasOversizedEntry).count() == 1
          && outFolderExists()) {
        facts.add("entry-past-bound-only");
      }
      if (sizes.oversized() > 1) {
        facts.add("entries-past-bound-twice");
      }
    }

    private boolean hasOversizedEntry(Source source) {
      return source.entries().values().stream().anyMatch(content -> content.length() > entryBound);
    }

    private void totalBoundFacts(EntrySizes sizes) {
      if (sizes.total() > totalBound) {
        facts.add(sizes.oversized() > 0 ? "entry-bound-before-total" : "total-past-bound");
        return;
      }
      if (sizes.total() == totalBound && sizes.oversized() == 0) {
        facts.add("total-at-bound");
      }
      long beforeReplacement =
          sources.stream()
              .flatMap(s -> s.entries().values().stream())
              .mapToLong(Content::length)
              .sum();
      if (beforeReplacement > totalBound) {
        facts.add("replaced-entries-not-counted");
      }
    }

    private Outcome written(
        List<String> lines, NavigableMap<String, Content> kept, Map<String, Integer> owner) {
      var supplied = new int[sources.size()];
      owner.values().forEach(i -> supplied[i]++);
      var entries = new TreeMap<String, Content>(CODE_POINTS);
      entries.putAll(kept);
      entries.put(MANIFEST, new Literal(manifest(supplied)));
      for (int i = 0; i < sources.size(); i++) {
        if (supplied[i] == 0) {
          facts.add(
              sources.get(i).entries().isEmpty()
                  ? "supplies-nothing-takes-nothing"
                  : "supplies-nothing-all-replaced");
          String own = sources.get(i).name();
          if (sources.get(i).entries().isEmpty()
              && sources.get(i).kind().equals("mod")
              && sources.stream().noneMatch(s -> s.name().startsWith(own + "!/"))) {
            facts.add("mod-takes-nothing-listed");
          }
        }
      }
      orderFacts(kept);
      namingFacts(kept);

      var out = new StringBuilder();
      if (json) {
        lines.forEach(l -> out.append(l).append('\n'));
      }
      if (!outFolderExists()) {
        facts.add(json ? "io-failure" : "io-failure-as-text");
        return new Outcome(4, out.toString(), List.of(), Optional.empty(), true, line.out(), facts);
      }

      String fingerprint = fingerprint(entries);
      facts.add(json ? "json-finished" : "text-finished");
      if (tree.isFile(line.out())) {
        facts.add("out-replaces-a-file");
      }
      out.append(
          json
              ? event(
                      "entries",
                      number(entries.size()),
                      "event",
                      text("finished"),
                      "path",
                      text(line.out()),
                      "sha256",
                      text(fingerprint))
                  + "\n"
              : "built: " + line.out() + "\n");
      return new Outcome(
          0,
          out.toString(),
          List.of(),
          Optional.of(new Archive(entries, fingerprint)),
          false,
          "",
          facts);
    }

    private boolean outFolderExists() {
      String out = normalize(line.out());
      int slash = out.lastIndexOf('/');
      return slash < 0 || tree.isFolder(out.substring(0, slash));
    }

    // The manifest: the game and one object for each source, lowest first.
    private byte[] manifest(int[] supplied) {
      var array = new ArrayList<ReferenceJson.Json>();
      var kinds = new TreeSet<String>();
      for (int i = 0; i < sources.size(); i++) {
        Source source = sources.get(i);
        kinds.add(source.kind());
        array.add(
            object(
                "kind",
                text(source.kind()),
                "name",
                text(source.label()),
                "supplied",
                number(supplied[i])));
        if (source.label().contains("!/")) {
          facts.add("manifest-names-a-nested-jar");
        }
      }
      if (kinds.equals(Set.of("client", "mod", "pack"))) {
        facts.add("manifest-has-all-kinds");
      }
      return ReferenceJson.write(
          object("game", text(line.game()), "sources", new ReferenceJson.JsonArray(array, 0)));
    }

    private void replaced(Source lower, Source higher) {
      facts.add("replaced-" + lower.kind() + "-by-" + higher.kind());
      boolean lowerNested = lower.name().contains("!/");
      boolean higherNested = higher.name().contains("!/");
      if (higher.name().startsWith(lower.name() + "!/")) {
        facts.add("nested-replaces-its-parent");
      }
      if (lower.kind().equals("mod")
          && higher.kind().equals("mod")
          && !higher.name().startsWith(lower.name() + "!/")
          && lowerNested != higherNested) {
        facts.add(
            lowerNested
                ? "later-mod-replaces-nested-of-earlier"
                : "nested-of-later-replaces-earlier-mod");
      }
      if (lower.kind().equals("pack") && higher.kind().equals("pack")) {
        facts.add("later-pack-wins");
      }
      if (higher.kind().equals("pack") && line.packBeforeMods() && lower.kind().equals("mod")) {
        facts.add("pack-above-mods-whatever-the-line");
      }
    }

    // The order of the entries is the order of the whole names, which a walk of folders is not.
    private void orderFacts(Map<String, Content> kept) {
      var walked = new ArrayList<>(kept.keySet());
      walked.sort(
          Comparator.comparing(
              (String name) -> Arrays.asList(name.split("/")), AssetsBuildModel::compareWalk));
      if (!walked.equals(new ArrayList<>(kept.keySet()))) {
        facts.add("order-differs-from-a-folder-walk");
      }
    }

    private void namingFacts(Map<String, Content> kept) {
      for (String name : kept.keySet()) {
        Matcher matcher = ASSET.matcher(name);
        if (matcher.matches()) {
          facts.add(
              name.contains("/blockstates/")
                  ? "takes-blockstate"
                  : name.contains("/models/") ? "takes-model" : "takes-texture");
          String path = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
          if (matcher.group(3) != null && !path.startsWith("block/")) {
            facts.add("takes-a-texture-outside-block");
          }
          if (path.contains(".")) {
            facts.add("takes-a-dot-in-a-name");
          }
          if (!matcher.group(1).equals("minecraft")) {
            facts.add("takes-another-namespace");
          }
        }
      }
    }

    private boolean outputIsInput() {
      String out = paths.place(line.out());
      boolean client = out.equals(paths.place(line.client()));
      boolean pack = line.packs().stream().anyMatch(p -> out.equals(paths.place(p)));
      boolean mod = line.mods().isPresent() && outputIsModPlace(line.mods().get());
      if (client) {
        facts.add("out-is-the-client");
      }
      if (pack) {
        facts.add("out-is-a-pack");
      }
      if (mod) {
        facts.add("out-is-a-mod-place");
      }
      boolean same = client || pack || mod;
      if (same && !line.out().equals(normalize(line.out()))) {
        facts.add("out-is-input-by-another-spelling");
      }
      return same;
    }

    private boolean outputIsModPlace(String modsPath) {
      String folder = paths.place(modsPath);
      String outParent = parentOf(line.out());
      String parent = paths.place(outParent);
      String modsFolder = normalize(modsPath);
      boolean sameFolder = paths.folderExists(paths.real(modsFolder)) && parent.equals(folder);
      String named = paths.nameOfFile(line.out());
      boolean mod = sameFolder && isModJar(named);
      String written = fileName(line.out());
      if (mod && !named.equals(written)) {
        facts.add("out-names-a-mod-by-another-case");
      }
      if (sameFolder && !mod) {
        facts.add(
            written.startsWith(".") && line.out().endsWith(".jar")
                ? "out-is-a-dot-file-in-the-mods-folder"
                : "out-in-mods-folder-is-not-a-jar");
      }
      String writtenParent = normalize(outParent);
      if (mod && !writtenParent.equals(modsFolder)) {
        facts.add(
            writtenParent.equalsIgnoreCase(modsFolder)
                ? "out-is-a-mod-place-by-case"
                : "out-is-a-mod-place-by-link");
      }
      return mod;
    }

    private List<String> mods() {
      if (line.mods().isEmpty()) {
        return List.of();
      }
      String folder = strip(line.mods().get());
      if (!tree.isFolder(folder) || zipName(folder)) {
        modsFolder = new Item("missing", line.mods().get());
        facts.add(
            tree.isFile(folder) || zipName(folder)
                ? "missing-mods-is-a-file"
                : "missing-mods-folder");
        return List.of();
      }

      var mods = new ArrayList<String>();
      for (String child : tree.children(folder)) {
        if (isModJar(child)) {
          mods.add(child);
        } else {
          facts.add(ignoredModsChild(folder, child));
        }
      }
      facts.add(mods.isEmpty() ? "mods-folder-without-jars" : "mods-read");
      if (!mods.equals(mods.stream().sorted(String.CASE_INSENSITIVE_ORDER).toList())) {
        facts.add("mods-order-differs-from-case-insensitive");
      }
      if (line.mods().get().endsWith("/")) {
        facts.add("mods-folder-written-with-a-slash");
      }
      return mods;
    }

    private String ignoredModsChild(String folder, String child) {
      if (child.endsWith(".jar")) {
        return child.startsWith("._") ? "mods-ignore-dot-file" : "mods-ignore-plain-dot-file";
      }
      if (tree.isFile(folder + "/" + child)) {
        return child.toLowerCase(Locale.ROOT).endsWith(".jar")
            ? "mods-ignore-capital-extension"
            : "mods-ignore-other-file";
      }
      return child.endsWith(".zip") ? "mods-ignore-zip" : "mods-ignore-folder";
    }

    // What a path leads to. An absolute path leads out of the working directory, where a case has
    // no
    // file, so it leads to nothing.
    private Payload resolve(String path) {
      String stripped = strip(path);
      if (stripped.startsWith("/")) {
        facts.add("absolute-path-names-nothing-here");
        return null;
      }
      if (tree.isFile(stripped)) {
        return tree.files().get(stripped);
      }
      if (!tree.isFolder(stripped)) {
        return null;
      }
      return zipName(stripped) ? zipOf(tree, stripped) : new Folder();
    }

    // Reads one zip file: a source with a finding is left out, and so are the jars nested in it.
    private void source(Input input, Payload payload, int level) {
      String shown = level > 1 ? "nested" : input.kind().manifestName();
      switch (payload) {
        case null -> {
          findings.add(new Item("missing", input.path()));
          facts.add("missing-" + shown);
        }
        case Content _ -> {
          findings.add(new Item("not_a_zip", input.path()));
          facts.add("not-a-zip-" + shown);
          if (input.kind() == Kind.MOD && level == 1 && line.mods().orElse("").endsWith("/")) {
            facts.add("finding-names-mod-after-a-slash");
          }
        }
        case Folder _ -> {
          findings.add(new Item("not_a_zip", input.path()));
          facts.add("not-a-zip-" + shown + "-folder");
        }
        case Zip zip -> zip(input, zip, level);
      }
    }

    private void zip(Input input, Zip zip, int level) {
      Kind kind = input.kind();
      ArchiveEntries entries = ArchiveEntries.scan(kind, zip);
      if (refuseDuplicates(input, entries, level)) {
        return;
      }
      var taken = taken(zip);
      if (kind == Kind.CLIENT && !clientIsRight(input.path(), entries.read(), taken)) {
        return;
      }
      sources.add(new Source(kind.manifestName(), input.path(), input.label(), taken));
      if (taken.isEmpty() && kind != Kind.CLIENT) {
        facts.add("source-gives-nothing");
      }
      if (level == 4 && !taken.isEmpty()) {
        facts.add("level-4-jar-supplies");
      }
      if (level == LAST_LEVEL && !taken.isEmpty()) {
        facts.add("last-level-jar-supplies");
      }
      if (kind == Kind.MOD) {
        nested(input, zip, level);
      } else if (zip.entries().stream().anyMatch(raw -> NESTED.matcher(raw.name()).matches())) {
        facts.add("nested-in-a-" + kind.manifestName() + "-ignored");
      }
    }

    // Duplicates in entries the source reads take precedence over the client's version checks.
    private boolean refuseDuplicates(Input input, ArchiveEntries entries, int level) {
      Kind kind = input.kind();
      String kindName = kind.manifestName();
      for (String name : entries.duplicateUnread()) {
        facts.add("duplicate-of-an-unread-name-accepted");
        if (kind == Kind.CLIENT) {
          facts.add("duplicate-of-an-unread-name-in-the-client-accepted");
        }
        if (NESTED.matcher(name).matches()) {
          facts.add("duplicate-nested-name-in-a-" + kindName + "-accepted");
        }
        if (name.equals("version.json")) {
          facts.add("duplicate-version-in-a-" + kindName + "-accepted");
        }
      }
      if (entries.duplicateRead().isEmpty()) {
        return false;
      }
      String shown = level > 1 ? "nested" : kindName;
      for (String name : entries.duplicateRead()) {
        String what =
            name.equals("version.json")
                ? "version"
                : NESTED.matcher(name).matches() ? "nested-name" : "name";
        facts.add("duplicate-" + what + "-in-" + shown);
      }
      findings.add(new Item("duplicate_entry", input.path()));
      if (kind == Kind.CLIENT && !entries.read().containsKey("version.json")) {
        facts.add("duplicate-before-no-version");
      }
      return true;
    }

    // Visit each child's subtree before the next child in whole-name order.
    private void nested(Input parent, Zip zip, int level) {
      var nested = new TreeMap<String, Raw>(CODE_POINTS);
      for (Raw raw : zip.entries()) {
        if (NESTED.matcher(raw.name()).matches()) {
          nested.put(raw.name(), raw);
        }
      }
      if (nested.keySet().stream().anyMatch(n -> n.startsWith("META-INF/jars/"))
          && nested.keySet().stream().anyMatch(n -> n.startsWith("META-INF/jarjar/"))) {
        facts.add("nested-in-both-folders");
      }
      if (zip.entries().stream()
          .map(Raw::name)
          .anyMatch(n -> n.endsWith(".jar") && !NESTED.matcher(n).matches())) {
        facts.add("jar-in-another-place-ignored");
      }
      int index = 0;
      for (Raw raw : nested.values()) {
        index++;
        facts.add(
            raw.name().startsWith("META-INF/jars/")
                ? "nested-fabric-folder"
                : "nested-forge-folder");
        int before = sources.size();
        readNested(parent.nested(raw.name()), raw.payload(), level + 1);
        if (sources.size() - before > 1 && index < nested.size()) {
          facts.add("nested-jar-with-jars-of-its-own-before-a-sibling");
        }
      }
    }

    private void readNested(Input input, Payload payload, int level) {
      boolean oversized = payload instanceof Content bytes && bytes.length() > nestedBound;
      if (level > LAST_LEVEL) {
        findings.add(new Item("nested_too_deep", input.path()));
        facts.add(oversized ? "nested-too-deep-though-too-large" : "nested-too-deep");
        return;
      }
      if (oversized) {
        findings.add(new Item("nested_too_large", input.path()));
        facts.add("nested-too-large");
        return;
      }
      if (payload instanceof Content bytes && bytes.length() == nestedBound) {
        facts.add("nested-jar-at-the-bound");
      }
      if (json) {
        facts.add("progress-ignores-nested");
      }
      source(input, payload, level);
    }

    // The client jar's own checks, in the order of the contract.
    private boolean clientIsRight(String name, Map<String, Raw> read, Map<String, Content> taken) {
      String id = versionId(read.get("version.json"));
      if (id == null) {
        findings.add(new Item("no_version", name));
        return false;
      }
      if (!id.equals(line.game())) {
        findings.add(new Item("wrong_game", name));
        facts.add("wrong-game");
        if (id.startsWith(line.game())) {
          facts.add("wrong-game-prefix-of-id");
        }
        if (line.game().startsWith(id)) {
          facts.add("wrong-game-longer-than-id");
        }
        if (id.equalsIgnoreCase(line.game())) {
          facts.add("wrong-game-differs-by-case");
        }
        if (taken.isEmpty()) {
          facts.add("wrong-game-before-no-assets");
        }
        return false;
      }
      if (taken.isEmpty()) {
        findings.add(new Item("no_assets", name));
        facts.add("no-assets");
        return false;
      }
      return true;
    }

    // The `id` of a `version.json` that is a JSON object accepted as an asset file is, or nothing,
    // with the way it fell short as a fact.
    private String versionId(Raw raw) {
      if (raw == null || !(raw.payload() instanceof Literal literal)) {
        facts.add("no-version-entry-missing");
        return null;
      }
      try {
        ReferenceJson.Json parsed = ReferenceJson.parseAny(literal.bytes());
        if (!(parsed instanceof ReferenceJson.JsonObject object)) {
          facts.add("no-version-not-an-object");
          return null;
        }
        if (repeats(parsed)) {
          facts.add(
              object.members().stream().map(ReferenceJson.Member::key).distinct().count()
                      < object.members().size()
                  ? "no-version-member-twice"
                  : "no-version-nested-member-twice");
          return null;
        }
        Optional<ReferenceJson.Member> id =
            object.members().stream().filter(m -> m.key().equals("id")).findFirst();
        if (id.isEmpty()) {
          facts.add("no-version-no-id");
          return null;
        }
        if (!(id.get().value() instanceof ReferenceJson.Text text)) {
          facts.add("no-version-id-not-a-string");
          return null;
        }
        return text.chars();
      } catch (ReferenceJson.Refused e) {
        facts.add("no-version-not-json");
        return null;
      }
    }

    private boolean repeats(ReferenceJson.Json parsed) {
      if (parsed instanceof ReferenceJson.JsonObject object) {
        var keys = new TreeSet<String>();
        for (ReferenceJson.Member member : object.members()) {
          if (!keys.add(member.key()) || repeats(member.value())) {
            return true;
          }
        }
      }
      return parsed instanceof ReferenceJson.JsonArray array
          && array.elements().stream().anyMatch(this::repeats);
    }

    // The entries a zip file gives, with the facts of the names it does not.
    private NavigableMap<String, Content> taken(Zip zip) {
      var taken = new TreeMap<String, Content>(CODE_POINTS);
      for (Raw raw : zip.entries()) {
        if (takes(raw.name()) && raw.payload() instanceof Content content) {
          taken.put(raw.name(), content);
        } else if (!NESTED.matcher(raw.name()).matches() && !raw.name().equals("version.json")) {
          facts.add(whySkipped(raw.name()));
        }
      }
      return taken;
    }
  }

  /// Resolves input identity in the modeled file system, including names that do not yet exist.
  private record TreePaths(Tree tree, boolean foldCase) {
    String place(String path) {
      String resolved = real(normalize(path));
      return foldCase ? resolved.toLowerCase(Locale.ROOT) : resolved;
    }

    boolean folderExists(String path) {
      if (!foldCase) {
        return tree.isFolder(path);
      }
      String prefix = path.toLowerCase(Locale.ROOT) + "/";
      return tree.files().keySet().stream()
          .anyMatch(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix));
    }

    // A path may spell an existing file with a different case than its stored name.
    String nameOfFile(String path) {
      String written = fileName(path);
      if (!foldCase) {
        return written;
      }
      String prefix = real(normalize(parentOf(path))).toLowerCase(Locale.ROOT) + "/";
      for (String name : tree.files().keySet()) {
        if (name.toLowerCase(Locale.ROOT).startsWith(prefix)) {
          String rest = name.substring(prefix.length());
          String first = rest.contains("/") ? rest.substring(0, rest.indexOf('/')) : rest;
          if (first.equalsIgnoreCase(written)) {
            return first;
          }
        }
      }
      return written;
    }

    // A link target is relative to the folder of the link. An absolute path is a place of its own.
    String real(String path) {
      if (path.startsWith("/")) {
        return path;
      }
      String built = "";
      for (String part : path.split("/")) {
        if (part.isEmpty() || part.equals(".")) {
          continue;
        }
        built = built.isEmpty() ? part : built + "/" + part;
        for (int hops = 0; tree.links().containsKey(built) && hops < 16; hops++) {
          int slash = built.lastIndexOf('/');
          built =
              normalize(
                  (slash < 0 ? "" : built.substring(0, slash) + "/") + tree.links().get(built));
        }
      }
      return built;
    }
  }

  /// Whether the contract takes an entry of this name.
  static boolean takes(String name) {
    Matcher matcher = ASSET.matcher(name);
    if (!matcher.matches() || dotName(matcher.group(1))) {
      return false;
    }
    String path = matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
    for (String part : path.split("/", -1)) {
      if (!PART.matcher(part).matches() || dotName(part)) {
        return false;
      }
    }
    return true;
  }

  // The reason a name is not taken, as a situation the fixtures must show.
  private static String whySkipped(String name) {
    if (!name.startsWith("assets/")) {
      return name.contains("/assets/") ? "skips-assets-under-a-folder" : "skips-outside-assets";
    }
    if (name.endsWith(".png.mcmeta")) {
      return "skips-mcmeta";
    }

    String[] parts = name.split("/", -1);
    if (parts.length < 4 || !Set.of("blockstates", "models", "textures").contains(parts[2])) {
      return "skips-another-kind-of-asset";
    }
    String extension = parts[2].equals("textures") ? ".png" : ".json";
    if (!name.endsWith(extension)) {
      return name.toLowerCase(Locale.ROOT).endsWith(extension)
          ? "skips-capital-extension"
          : "skips-another-extension";
    }
    if (parts[parts.length - 1].equals(extension)) {
      return "skips-empty-name";
    }
    return Arrays.stream(parts).anyMatch(AssetsBuildModel::dotName)
        ? "skips-dot-name"
        : "skips-bad-character";
  }

  private static boolean dotName(String part) {
    return part.equals(".") || part.equals("..");
  }

  // The files of a folder as a conformance test would zip them: a nested folder named for a zip
  // file is a zip file of its own, and a name that ends in `#` and digits is another entry of the
  // name before it.
  private static Zip zipOf(Tree tree, String folder) {
    var raws = new ArrayList<Raw>();
    var nested = new TreeSet<String>(CODE_POINTS);
    for (Map.Entry<String, Content> file : tree.files().entrySet()) {
      if (!file.getKey().startsWith(folder + "/")) {
        continue;
      }
      String rest = file.getKey().substring(folder.length() + 1);
      String[] parts = rest.split("/");
      int zipAt = -1;
      for (int i = 0; i < parts.length - 1 && zipAt < 0; i++) {
        zipAt = zipName(parts[i]) ? i : -1;
      }
      if (zipAt >= 0) {
        nested.add(String.join("/", Arrays.copyOfRange(parts, 0, zipAt + 1)));
      } else {
        Matcher duplicate = DUPLICATE.matcher(rest);
        raws.add(new Raw(duplicate.matches() ? duplicate.group(1) : rest, file.getValue()));
      }
    }
    for (String name : nested) {
      raws.add(new Raw(name, zipOf(tree, folder + "/" + name)));
    }
    return new Zip(List.copyOf(raws));
  }

  // Folders compared name by name, shorter first, which is how a walk of a directory tree lists.
  private static int compareWalk(List<String> a, List<String> b) {
    for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
      int compared = ReferenceJson.compareCodePoints(a.get(i), b.get(i));
      if (compared != 0) {
        return compared;
      }
    }
    return Integer.compare(a.size(), b.size());
  }

  private static boolean zipName(String name) {
    return name.endsWith(".jar") || name.endsWith(".zip");
  }

  private static boolean isModJar(String name) {
    return name.endsWith(".jar") && !name.startsWith(".");
  }

  private static String strip(String path) {
    String stripped = path;
    while (stripped.length() > 1 && stripped.endsWith("/")) {
      stripped = stripped.substring(0, stripped.length() - 1);
    }
    return stripped;
  }

  private static String join(String folder, String name) {
    return folder.endsWith("/") ? folder + name : folder + "/" + name;
  }

  private static String fileName(String path) {
    String stripped = strip(path);
    return stripped.substring(stripped.lastIndexOf('/') + 1);
  }

  private static String parentOf(String path) {
    String normal = normalize(path);
    int slash = normal.lastIndexOf('/');
    return slash < 0 ? "." : slash == 0 ? "/" : normal.substring(0, slash);
  }

  // A path without `.`, `..` and empty names, which is how two paths are told to be one.
  private static String normalize(String path) {
    var parts = new ArrayList<String>();
    for (String part : path.split("/")) {
      if (part.equals("..") && !parts.isEmpty()) {
        parts.removeLast();
      } else if (!part.isEmpty() && !part.equals(".")) {
        parts.add(part);
      }
    }
    return (path.startsWith("/") ? "/" : "") + String.join("/", parts);
  }

  private static ReferenceJson.Json text(String chars) {
    return new ReferenceJson.Text(chars, 0);
  }

  private static ReferenceJson.Json number(long value) {
    return new ReferenceJson.Numeral(Long.toString(value), 0);
  }

  private static ReferenceJson.JsonObject object(Object... pairs) {
    var members = new ArrayList<ReferenceJson.Member>();
    for (int i = 0; i < pairs.length; i += 2) {
      members.add(new ReferenceJson.Member((String) pairs[i], (ReferenceJson.Json) pairs[i + 1]));
    }
    return new ReferenceJson.JsonObject(members, 0);
  }

  private static String event(Object... pairs) {
    return new String(ReferenceJson.write(object(pairs)), StandardCharsets.UTF_8);
  }

  /// The fingerprint of the zip file the contract's layout gives these entries, in the order given.
  static String fingerprint(NavigableMap<String, Content> entries) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      writeZip(
          entries,
          new OutputStream() {
            @Override
            public void write(int b) {
              digest.update((byte) b);
            }

            @Override
            public void write(byte[] bytes, int from, int length) {
              digest.update(bytes, from, length);
            }
          });
      return "sha256:" + HEX.formatHex(digest.digest());
    } catch (NoSuchAlgorithmException | IOException e) {
      throw new IllegalStateException("the digest of a zip file cannot fail", e);
    }
  }

  /// Writes the zip file of these entries, in the order given, with the layout of the contract.
  static void writeZip(NavigableMap<String, Content> entries, OutputStream out) throws IOException {
    long offset = 0;
    var offsets = new ArrayList<Long>();
    var crcs = new ArrayList<Integer>();
    for (Map.Entry<String, Content> entry : entries.entrySet()) {
      byte[] name = entry.getKey().getBytes(StandardCharsets.UTF_8);
      int crc = crc(entry.getValue());
      offsets.add(offset);
      crcs.add(crc);
      ByteBuffer header = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
      header
          .putInt(0x04034b50)
          .putShort((short) 10)
          .putShort((short) 0x0800)
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) 0x22);
      header
          .putInt(crc)
          .putInt((int) entry.getValue().length())
          .putInt((int) entry.getValue().length())
          .putShort((short) name.length)
          .putShort((short) 0);
      out.write(header.array());
      out.write(name);
      write(entry.getValue(), out);
      offset += 30 + name.length + entry.getValue().length();
    }

    long directory = offset;
    int index = 0;
    for (Map.Entry<String, Content> entry : entries.entrySet()) {
      byte[] name = entry.getKey().getBytes(StandardCharsets.UTF_8);
      ByteBuffer header = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN);
      header
          .putInt(0x02014b50)
          .putShort((short) 10)
          .putShort((short) 10)
          .putShort((short) 0x0800)
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) 0x22);
      header
          .putInt(crcs.get(index))
          .putInt((int) entry.getValue().length())
          .putInt((int) entry.getValue().length());
      header
          .putShort((short) name.length)
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) 0)
          .putShort((short) 0)
          .putInt(0)
          .putInt((int) (long) offsets.get(index));
      out.write(header.array());
      out.write(name);
      offset += 46 + name.length;
      index++;
    }
    writeDirectoryEnd(entries.size(), directory, offset, out);
  }

  // The ZIP64 locator points to the first byte after the central directory.
  private static void writeDirectoryEnd(int entries, long directory, long offset, OutputStream out)
      throws IOException {
    long size = offset - directory;
    boolean zip64 = entries >= ZIP64_ENTRIES;
    if (zip64) {
      ByteBuffer record = ByteBuffer.allocate(56 + 20).order(ByteOrder.LITTLE_ENDIAN);
      record
          .putInt(0x06064b50)
          .putLong(44)
          .putShort((short) 0x2d)
          .putShort((short) 0x2d)
          .putInt(0)
          .putInt(0);
      record.putLong(entries).putLong(entries).putLong(size).putLong(directory);
      record.putInt(0x07064b50).putInt(0).putLong(offset).putInt(1);
      out.write(record.array());
    }
    int count = zip64 ? 0xFFFF : entries;
    ByteBuffer end = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
    end.putInt(0x06054b50)
        .putShort((short) 0)
        .putShort((short) 0)
        .putShort((short) count)
        .putShort((short) count);
    end.putInt((int) size).putInt((int) directory).putShort((short) 0);
    out.write(end.array());
  }

  private static int crc(Content content) {
    var crc = new CRC32();
    switch (content) {
      case Literal literal -> crc.update(literal.bytes());
      case Zeros zeros -> {
        byte[] block = new byte[(int) Math.min(zeros.length(), ZEROS_BLOCK)];
        for (long left = zeros.length(); left > 0; left -= block.length) {
          crc.update(block, 0, (int) Math.min(left, block.length));
        }
      }
    }
    return (int) crc.getValue();
  }

  private static void write(Content content, OutputStream out) throws IOException {
    switch (content) {
      case Literal literal -> out.write(literal.bytes());
      case Zeros zeros -> {
        byte[] block = new byte[(int) Math.min(zeros.length(), ZEROS_BLOCK)];
        for (long left = zeros.length(); left > 0; left -= block.length) {
          out.write(block, 0, (int) Math.min(left, block.length));
        }
      }
    }
  }
}
