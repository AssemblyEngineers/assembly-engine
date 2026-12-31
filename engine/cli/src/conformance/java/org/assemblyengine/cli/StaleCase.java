package org.assemblyengine.cli;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// One case of the stale solve fixtures, and what it takes to realize it as a saved site: the
/// fixture component's jars, the design, the stored world and the state of the solver stores.
record StaleCase(
    String name,
    Path directory,
    String design,
    String kinds,
    Map<String, List<String>> solvers,
    List<String> accepted,
    List<String> locked,
    boolean incomplete,
    Map<String, String> outcomes,
    List<String> interrupts,
    Optional<String> modified,
    Optional<String> spelling,
    Optional<String> dimension,
    Optional<String> registry,
    boolean vanilla,
    List<String> misplaced,
    List<List<String>> owners,
    Map<String, List<String>> stages,
    List<String> progress,
    List<String> plan,
    List<String> run,
    List<String> findings,
    List<String> again,
    List<String> unlisted,
    Optional<String> world,
    List<String> planned) {
  static final Path ROOT = Path.of(System.getProperty("assembly.fixtureRoot"), "solve-stale");
  static final String LIBRARY = "test.halls";
  static final String CONTROL = ".ae/chain-control";
  private static final String CHAIN = "test.chain";
  private static final Path VANILLA = Path.of("..", "packs", "vanilla-1.20.1");
  private static final Pattern ELEMENT = Pattern.compile("\"element\":\"([^\"]+)\"");

  /// Reads the files of a case directory.
  static StaleCase read(Path directory) throws IOException {
    var solvers = new LinkedHashMap<String, List<String>>();
    var accepted = new ArrayList<String>();
    var locked = new ArrayList<String>();
    var outcomes = new TreeMap<String, String>();
    var interrupts = new ArrayList<String>();
    var misplaced = new ArrayList<String>();
    var owners = new ArrayList<List<String>>();
    var stages = new TreeMap<String, List<String>>();
    var unlisted = new ArrayList<String>();
    boolean incomplete = false;
    String modified = null;
    String spelling = null;
    String dimension = null;
    String registry = null;
    boolean vanilla = false;

    for (String line : lines(directory, "site.txt")) {
      String[] words = line.split(" ", -1);
      switch (words[0]) {
        case "solver" ->
            solvers
                .computeIfAbsent(words[1], _ -> new ArrayList<>())
                .add("solver " + String.join(" ", List.of(words).subList(2, words.length)));
        case "accepted" -> accepted.add(words[1]);
        case "locked" -> locked.add(words[1]);
        case "unlisted" -> unlisted.add(words[1]);
        case "incomplete" -> incomplete = true;
        case "outcome" -> outcomes.put(words[1], words[2]);
        case "interrupt" -> interrupts.add(line);
        case "modified" -> modified = words[1];
        case "spelling" -> spelling = words[1];
        case "dimension" -> dimension = words[1];
        case "registry" -> registry = words[1];
        case "vanilla" -> vanilla = true;
        case "misplaced" -> misplaced.add(words[1]);
        case "owner" -> owners.add(List.of(words[1], words[2]));
        case "stages" -> stages.computeIfAbsent(words[1], _ -> new ArrayList<>()).add(words[2]);
        default -> throw new IllegalArgumentException(line);
      }
    }
    return new StaleCase(
        directory.getFileName().toString(),
        directory,
        text(directory, "design.ae"),
        text(directory, "kinds.txt"),
        solvers,
        accepted,
        locked,
        incomplete,
        outcomes,
        interrupts,
        Optional.ofNullable(modified),
        Optional.ofNullable(spelling),
        Optional.ofNullable(dimension),
        Optional.ofNullable(registry),
        vanilla,
        misplaced,
        owners,
        stages,
        progress(directory),
        lines(directory, "plan.txt"),
        lines(directory, "run.txt"),
        lines(directory, "findings.txt"),
        lines(directory, "again.txt"),
        unlisted,
        Files.exists(directory.resolve("world.json"))
            ? Optional.of(text(directory, "world.json"))
            : Optional.empty(),
        lines(directory, "planned.txt"));
  }

  /// The elements whose job reports progress in the case's expected events: each element of a job
  /// event that a progress event follows.
  private static List<String> progress(Path directory) throws IOException {
    var elements = new ArrayList<String>();
    String job = "";
    for (String line : lines(directory, "events.jsonl")) {
      var element = ELEMENT.matcher(line);
      if (line.contains("\"event\":\"job\"") && element.find()) {
        job = element.group(1);
      } else if (line.contains("\"event\":\"progress\"") && !elements.contains(job)) {
        elements.add(job);
      }
    }
    return elements;
  }

  private static String text(Path directory, String file) throws IOException {
    Path path = directory.resolve(file);
    return Files.exists(path) ? Files.readString(path, StandardCharsets.UTF_8) : "";
  }

  private static List<String> lines(Path directory, String file) throws IOException {
    return text(directory, file).lines().toList();
  }

  /// The ids of the components the case's site uses, in code point order.
  List<String> components() {
    var ids = new TreeSet<String>(CodePointOrder.INSTANCE);
    ids.add(CHAIN);
    ids.addAll(solvers.keySet());
    return List.copyOf(ids);
  }

  /// Installs the case's site: its components, design and stored world, the solved files given for
  /// the elements `site.txt` lists, and the misspelled store directory the compile finds.
  void install(Path root, Map<String, byte[]> files) throws IOException {
    var solved = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
    for (String element : accepted) solved.put(element, files.get(element));
    var installed = new LinkedHashMap<>(solvers);
    unlisted.forEach(id -> installed.putIfAbsent(id, List.of()));
    install(root, kinds, design, installed, true, locked, solved);
    if (world.isPresent()) replaceStored(root, world.orElseThrow());
    if (registry.isPresent()) replaceDump(root, ROOT.resolveSibling(registry.orElseThrow()));
    if (vanilla) lockVanilla(root);

    // A component that another requires is loaded though the `site` block does not list it.
    for (String id : unlisted) {
      Path file = root.resolve("world.ae");
      Files.writeString(file, Files.readString(file).replace(", \"" + id + "\"", ""));
    }
    if (dimension.isPresent()) {
      Path file = root.resolve("bay/assembly.ae");
      Files.writeString(
          file, Files.readString(file).replace("minecraft:overworld", dimension.orElseThrow()));
    }
    if (spelling.isPresent())
      Files.createDirectories(root.resolve("bay").resolve(spelling.orElseThrow()));
  }

  /// Puts the case's stored snapshot in place of the common one, which a run would else select.
  static void replaceStored(Path root, String world) throws IOException {
    Path snapshots = root.resolve(".ae-world/snapshots");
    try (var listed = Files.list(snapshots)) {
      for (Path common : listed.toList()) Files.delete(common);
    }
    byte[] bytes = world.getBytes(StandardCharsets.UTF_8);
    Files.write(snapshots.resolve(Fingerprint.of(bytes).digits() + ".json"), bytes);
  }

  /// Puts the case's registry dump in place of the common one, which a run would else select.
  static void replaceDump(Path root, Path dump) throws IOException {
    replaceRegistry(root.resolve(".ae-world/registry"), dump);
  }

  private static void replaceRegistry(Path registries, Path dump) throws IOException {
    try (var listed = Files.list(registries)) {
      for (Path common : listed.toList()) Files.delete(common);
    }
    String digits = Fingerprint.of(Files.readAllBytes(dump)).digits();
    Files.copy(dump, registries.resolve(digits + ".json"));
  }

  /// Locks the vanilla block pack beside the site's components and stores the vanilla registry dump
  /// in place of the common one.
  static void lockVanilla(Path root) throws IOException {
    boolean world = Files.exists(root.resolve("world.ae"));
    Path store = root.resolve(world ? ".ae-world" : ".ae");
    byte[] pack = Files.readAllBytes(VANILLA.resolve("vanilla-1.20.1.jar"));
    Fingerprint locked = Fingerprint.of(pack);
    Files.write(store.resolve("components").resolve(locked.digits() + ".jar"), pack);
    Path lock = root.resolve(world ? "world.lock" : "ae.lock");
    Files.writeString(
        lock,
        Files.readString(lock)
            .replace(
                "},\"libraries\":",
                ",\"vanilla_1_20_1\":\"" + locked.text() + "\"},\"libraries\":"));
    replaceRegistry(store.resolve("registry"), VANILLA.resolve("registry-1.20.1.json"));
  }

  /// Puts the site in the state of its solver stores, solvers and interruptions the case gives. An
  /// owner directory is made in the component's store under `data/stores`; on a volume that ignores
  /// letter case it lands in the misspelled directory `install` made, which keeps its spelling. The
  /// fixture solver reports progress in the jobs the case's events show it for, and reads its store
  /// only when the case gives an owner directory or a staged file.
  void state(Path root) throws IOException {
    Path control = Files.createDirectories(root.resolve(CONTROL));
    if (incomplete) write(control.resolve("incomplete"), "");
    outcomes.forEach((element, outcome) -> write(control.resolve("outcome." + element), outcome));
    stages.forEach(
        (element, paths) -> write(control.resolve("stages." + element), String.join("\n", paths)));
    progress.forEach(element -> write(control.resolve("progress." + element), ""));
    if (!owners.isEmpty() || !stages.isEmpty()) write(control.resolve("store"), "");

    for (var owner : owners) {
      Files.createDirectories(
          root.resolve("bay/data/stores").resolve(owner.get(0)).resolve(owner.get(1)));
    }
    for (String component : misplaced) {
      Files.createDirectories(root.resolve("bay/.ae/stores").resolve(component));
    }
  }

  private static void write(Path path, String text) {
    try {
      Files.writeString(path, text, StandardCharsets.UTF_8);
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  /// Installs a saved site that uses the components, with the design, the stored world when
  /// `stored`, and each element of `locked` in a locked library.
  static void install(
      Path root,
      String kinds,
      String design,
      Map<String, List<String>> solvers,
      boolean stored,
      List<String> locked,
      Map<String, byte[]> solved)
      throws IOException {
    install(root, kinds, design, solvers, stored, locked, solved, CHAIN);
  }

  /// Installs the fixture kinds under the component that owns them in this case.
  static void install(
      Path root,
      String kinds,
      String design,
      Map<String, List<String>> solvers,
      boolean stored,
      List<String> locked,
      Map<String, byte[]> solved,
      String owner)
      throws IOException {
    Files.createDirectories(root);
    String member =
        kinds
            .lines()
            .filter(line -> line.startsWith("solved "))
            .findFirst()
            .orElseThrow()
            .substring("solved ".length());
    var ids = new TreeSet<String>(CodePointOrder.INSTANCE);
    ids.add(owner);
    ids.addAll(solvers.keySet());

    String worldUses = String.join(", ", ids.stream().map(id -> "\"" + id + "\"").toList());
    Path store = PendingSolveSite.installWorld(root, worldUses);
    if (!stored) {
      CaseFiles.delete(store.resolve("snapshots"));
      CaseFiles.delete(store.resolve("registry"));
    }
    var lock = new StringBuilder("{\"components\":{");
    Path components = Files.createDirectories(store.resolve("components"));
    String separator = "";
    for (String id : ids) {
      byte[] jar = StaleComponents.jar(id, kinds, solvers.getOrDefault(id, List.of()), owner);
      Fingerprint fingerprint = Fingerprint.of(jar);
      Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
      lock.append(separator).append('"').append(id).append("\":\"").append(fingerprint.text());
      lock.append('"');
      separator = ",";
    }
    lock.append("},\"libraries\":{");

    String main = design;
    if (!locked.isEmpty()) {
      var files = new TreeMap<String, byte[]>(CodePointOrder.INSTANCE);
      for (String element : locked) {
        var blocks = new ArrayList<>(List.of(main.split("\n\n", -1)));
        String block =
            blocks.stream()
                .filter(
                    candidate -> candidate.split("\n", -1)[0].matches("\\w+ " + element + " \\{"))
                .findFirst()
                .orElseThrow();
        blocks.remove(block);
        main = String.join("\n\n", blocks).stripTrailing() + "\n";
        files.put(element + ".ae", (block.stripTrailing() + "\n").getBytes(StandardCharsets.UTF_8));
        if (solved.containsKey(element)) {
          files.put("data/solved/" + element + "." + member, solved.get(element));
        }
      }
      var uses = new StringBuilder("{\"uses\":[");
      uses.append(String.join(",", ids.stream().map(id -> "\"" + id + "\"").toList()));
      uses.append("]}\n");
      files.put("library.json", uses.toString().getBytes(StandardCharsets.UTF_8));

      var entries = new ArrayList<JsonValue>();
      files.forEach((file, bytes) ->
          entries.add(
              new JsonArray(
                  List.of(new JsonString(file), new JsonString(Fingerprint.of(bytes).text())))));
      var digest = Fingerprint.of(new JsonArray(entries));
      Path library = Files.createDirectories(store.resolve("libraries").resolve(digest.digits()));
      for (var file : files.entrySet()) {
        Path target = library.resolve(file.getKey());
        Files.createDirectories(target.getParent());
        Files.write(target, file.getValue());
      }
      lock.append('"').append(LIBRARY).append("\":\"").append(digest.text()).append('"');
    }
    lock.append("}}");
    Files.writeString(root.resolve("world.lock"), lock);
    Files.writeString(root.resolve("bay/design.ae"), main, StandardCharsets.UTF_8);
    var bindings = new StaleBindings();
    for (var file : solved.entrySet()) {
      if (locked.contains(file.getKey())) continue;
      Path destination = root.resolve("bay/data/solved").resolve(file.getKey() + "." + member);
      Files.createDirectories(destination.getParent());
      Files.write(destination, file.getValue());
      bindings.bind(file.getKey(), member, file.getValue());
    }
    bindings.write(root);
  }
}
