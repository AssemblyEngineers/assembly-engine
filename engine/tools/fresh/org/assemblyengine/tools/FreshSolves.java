package org.assemblyengine.tools;

import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// An element left out of the stale run must reproduce its saved files and propose no design edits.
/// Each fresh solve starts from the same accepted inputs so earlier offers cannot hide a missed
/// dependency. An independent solver can also expose a question both runs forgot to ask.
public final class FreshSolves {
  private static final Path JOBS = Path.of(".ae-world/jobs");
  private static final Path SOLVED = Path.of("data/solved");
  private static final Path STORES = Path.of("data/stores");
  private static final String NAME = "[a-z][a-z0-9_]*";
  private static final String DIGEST = "[0-9a-f]{64}";

  private FreshSolves() {}

  /// Runs one command on the private copy and returns the JSON event lines of a successful run.
  @FunctionalInterface
  public interface Command {
    List<String> run(Path site, List<String> arguments) throws IOException, InterruptedException;
  }

  /// Exit 1 identifies a counterexample. Exit 2 means a complete comparison was impossible.
  public static void main(String[] args) throws InterruptedException {
    if (args.length != 5) {
      System.err.println("Usage: FreshSolves <ae> <site> <snapshot> <registry> <inventory>");
      System.exit(2);
    }
    try {
      Path ae = Path.of(args[0]).toRealPath();
      var inventory = Files.readAllLines(Path.of(args[4]));
      boolean passed =
          check(
              Path.of(args[1]),
              args[2],
              args[3],
              inventory,
              (site, command) -> invoke(ae, site, command),
              System.out::println);
      if (!passed) System.exit(1);
    } catch (IOException | IllegalArgumentException e) {
      System.err.println("Incomplete comparison. " + e.getMessage());
      System.exit(2);
    }
  }

  private static List<String> invoke(Path ae, Path site, List<String> arguments)
      throws IOException, InterruptedException {
    var command = new ArrayList<>(List.of(ae.toString()));
    command.addAll(arguments);
    Process process =
        new ProcessBuilder(command)
            .directory(site.toFile())
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    process.getOutputStream().close();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (process.waitFor() != 0) throw new IOException("Solve refused for " + arguments.get(2));
    return output.lines().toList();
  }

  /// Freezes the site before the first command. No command runs in the original directory.
  public static boolean check(
      Path site,
      String snapshot,
      String registry,
      List<String> inventory,
      Command command,
      Consumer<String> report)
      throws IOException, InterruptedException {
    require(snapshot.matches(DIGEST) && registry.matches(DIGEST), "Use full stored digests.");
    var targets = inventory(inventory);
    Path source = site.toRealPath();
    Path copy = Files.createTempDirectory("fresh-solves-").toRealPath();
    try {
      require(!copy.startsWith(source), "Keep the temporary directory outside the site.");
      var frozen = inputs(source, copy);
      var run =
          new Run(
              copy,
              frozen,
              assembly(copy),
              List.of("--snapshot", snapshot, "--registry", registry),
              command,
              report);
      return run.compare(targets);
    } finally {
      try (var paths = Files.walk(copy)) {
        for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
      }
    }
  }

  /// This diagnostic runs with only the canonical JSON library. The command checks both headers;
  /// identify their single assembly directory before choosing the world-relative inputs.
  private static String assembly(Path root) throws IOException {
    require(
        Files.isRegularFile(root.resolve("world.ae"))
            && Files.isRegularFile(root.resolve(".ae-world/format.json")),
        "Expected a world.");
    try (var paths = Files.list(root)) {
      var names =
          paths
              .filter(path -> Files.isRegularFile(path.resolve("assembly.ae")))
              .map(path -> path.getFileName().toString())
              .toList();
      require(names.size() == 1 && names.getFirst().matches(NAME), "Expected one assembly.");
      return names.getFirst();
    }
  }

  /// A saved capture has no retained job results. Skip server credentials and repository metadata.
  private static Map<Path, Fingerprint> inputs(Path root, Path destination) throws IOException {
    var files = new LinkedHashMap<Path, Fingerprint>();
    try (var paths = Files.walk(root)) {
      for (Path file : paths.toList()) {
        Path path = root.relativize(file);
        if (path.startsWith(JOBS)
            || path.startsWith(".git")
            || path.equals(Path.of("servers.json"))) continue;
        if (Files.isSymbolicLink(file)) throw new IOException("A site input is a symbolic link.");
        if (Files.isDirectory(file)) {
          if (!root.equals(destination)) Files.createDirectories(destination.resolve(path));
        } else {
          require(Files.isRegularFile(file), "A site input is not a regular file.");
          Path saved =
              root.equals(destination) ? file : Files.copy(file, destination.resolve(path));
          files.put(path, hash(saved));
        }
      }
    }
    return files;
  }

  private static Fingerprint hash(Path file) throws IOException {
    try (var stream = Files.newInputStream(file)) {
      return Fingerprint.of(stream);
    }
  }

  /// The selected solver is explicit even when the stale command would have no job for it.
  private record Solver(String component, String solver) {
    Solver {
      require(
          component.matches(NAME + "(\\." + NAME + ")*") && solver.matches(NAME),
          "Invalid solver selection.");
    }
  }

  /// The inventory names each target once, with an optional second solver for the same target.
  private record Target(String element, Solver solver, Optional<Solver> reference) {}

  private static Map<String, Target> inventory(List<String> lines) {
    var targets = new TreeMap<String, Target>();
    for (String line : lines) {
      if (line.isBlank()) continue;
      String[] words = line.strip().split("\\s+", -1);
      require(
          (words.length == 3 || words.length == 5) && words[0].matches(NAME),
          "Expected an element, component and solver, optionally a reference component and solver.");
      var solver = new Solver(words[1], words[2]);
      var reference =
          words.length == 5
              ? Optional.of(new Solver(words[3], words[4]))
              : Optional.<Solver>empty();
      require(!reference.equals(Optional.of(solver)), "A reference solver must be distinct.");
      var target = new Target(words[0], solver, reference);
      require(targets.putIfAbsent(target.element(), target) == null, "Duplicate target.");
    }
    require(!targets.isEmpty(), "The inventory is empty.");
    return targets;
  }

  /// The same answer can have different observations. Read the payload after the framed context.
  private record Member(Fingerprint file, Fingerprint payload) {
    static Member read(Path file, Fingerprint fingerprint) throws IOException {
      try (var stream = Files.newInputStream(file)) {
        byte[] header = stream.readNBytes(13);
        require(
            header.length == 13
                && new String(header, 0, 8, StandardCharsets.US_ASCII).equals("AEJOBDAT")
                && header[8] == 1,
            "Unrecognized solved file.");
        long length = Integer.toUnsignedLong(ByteBuffer.wrap(header, 9, 4).getInt());
        stream.skipNBytes(length);
        return new Member(fingerprint, Fingerprint.of(stream));
      }
    }
  }

  /// The fingerprint of a changed design or store entry, before and after the proposal.
  private record Change(String before, String after) {}

  /// All members offered by one job, with any effective changes beyond the solved files.
  private record Answer(Map<String, Member> members, Map<Path, Change> changes) {
    Map<String, Fingerprint> payloads() {
      var payloads = new TreeMap<String, Fingerprint>();
      members.forEach((name, member) -> payloads.put(name, member.payload()));
      return payloads;
    }

    boolean storeChanges() {
      return changes.keySet().stream().anyMatch(p -> p.startsWith(STORES));
    }

    boolean designChanges() {
      return changes.keySet().stream().anyMatch(p -> !p.startsWith(STORES));
    }
  }

  /// Counts jobs, not files. A changed context alone still changes the complete answer.
  private static final class Counts {
    private int starts;
    private int payloads;
    private int files;
    private int complete;
    private int stores;
    private int designs;

    void add(Answer saved, Answer answer) {
      starts++;
      if (saved.payloads().equals(answer.payloads())) payloads++;
      if (saved.members().equals(answer.members())) files++;
      if (saved.equals(answer)) complete++;
      if (answer.storeChanges()) stores++;
      if (answer.designChanges()) designs++;
    }

    String line(String path) {
      return path + " " + starts + "," + payloads + "," + files + "," + complete + "," + stores
          + "," + designs;
    }
  }

  /// One frozen run. Only the job directory grows as the commands produce their offers.
  private record Run(
      Path site,
      Map<Path, Fingerprint> frozen,
      String assembly,
      List<String> selection,
      Command command,
      Consumer<String> report) {
    boolean compare(Map<String, Target> targets) throws IOException, InterruptedException {
      var saved = saved(targets);
      var stale = new Counts();
      var marked = marked(targets, saved, stale);
      var fresh = new Counts();
      var reference = new Counts();
      var misses = new ArrayList<String>();
      var storeChanges = new ArrayList<String>();
      for (Target target : targets.values()) {
        String element = target.element();
        Answer before = saved.get(element);
        Answer answer = solve(target, target.solver(), before);
        fresh.add(before, answer);
        if (!marked.contains(element)) {
          differences(misses, "unmarked", element, before, answer);
          for (var entry : answer.changes().entrySet()) {
            String evidence = evidence(element, entry.getKey(), entry.getValue());
            if (entry.getKey().startsWith(STORES)) storeChanges.add("store " + evidence);
            else misses.add("unmarked " + evidence);
          }
        }
        if (target.reference().isPresent()) {
          Answer broad = solve(target, target.reference().orElseThrow(), before);
          reference.add(before, broad);
          differences(misses, "reference", element, answer, broad);
        }
      }
      report.accept(stale.line("stale"));
      report.accept(fresh.line("fresh"));
      report.accept(reference.line("reference"));
      misses.forEach(report);
      storeChanges.forEach(report);
      return misses.isEmpty();
    }

    private Map<String, Answer> saved(Map<String, Target> targets) throws IOException {
      var saved = new TreeMap<String, Answer>();
      targets.keySet().forEach(name -> saved.put(name, new Answer(new TreeMap<>(), Map.of())));
      for (var file : frozen.entrySet()) {
        Path path = file.getKey();
        if (!path.startsWith(Path.of(assembly).resolve(SOLVED))) continue;
        String name = path.getFileName().toString();
        require(
            path.getParent().equals(Path.of(assembly).resolve(SOLVED))
                && name.matches(NAME + "\\." + NAME),
            "Unexpected solved path.");
        String element = name.substring(0, name.indexOf('.'));
        require(saved.containsKey(element), "Unlisted solved element " + element);
        saved.get(element).members().put(name, Member.read(site.resolve(path), file.getValue()));
      }
      return saved;
    }

    private List<String> marked(
        Map<String, Target> targets, Map<String, Answer> saved, Counts counts)
        throws IOException, InterruptedException {
      var events = events(List.of("--stale"));
      var jobs = events.stream().filter(e -> text(e, "event").equals("job")).toList();
      var review = array(events.getLast(), "review");
      require(jobs.size() == review.size(), "The stale review does not cover its jobs.");
      var marked = new ArrayList<String>();
      var stores = new LinkedHashMap<Path, Fingerprint>();
      var common = new TreeSet<String>();
      for (int i = 0; i < jobs.size(); i++) {
        var job = jobs.get(i);
        String qualified = text(job, "element");
        require(qualified.startsWith(assembly + "."), "A job names another assembly.");
        String name = qualified.substring(assembly.length() + 1);
        require(targets.containsKey(name) && !marked.contains(name), "Unexpected job for " + name);
        var solver = new Solver(text(job, "component"), text(job, "solver"));
        require(solver.equals(targets.get(name).solver()), "Different solver for " + name);
        var result = object(review.get(i), "review result");
        require(text(job, "job").equals(text(result, "job")), "Stale review order differs.");
        var changes = array(object(result, "edit"), "documentChanges");
        require(changes.size() >= 3, "Incomplete world offer.");
        String table =
            text(object(changes.get(changes.size() - 2), "solution bindings"), "fingerprint");
        String guard = text(object(changes.getLast(), "solve guard"), "fingerprint");
        common.add(table + " " + guard);
        require(common.size() == 1, "Stale jobs disagree on the final table or review.");
        marked.add(name);
        counts.add(saved.get(name), answer(name, result, saved.get(name), stores));
      }
      for (var item : saved.entrySet()) {
        require(
            !item.getValue().members().isEmpty() || marked.contains(item.getKey()),
            "No saved answer or pending job for " + item.getKey());
      }
      report.accept("marked " + String.join(",", marked));
      return marked;
    }

    private Answer solve(Target target, Solver solver, Answer saved)
        throws IOException, InterruptedException {
      var events =
          events(
              List.of(
                  target.element(),
                  "--component",
                  solver.component(),
                  "--solver",
                  solver.solver()));
      var result = object(events.getLast(), "result");
      return answer(target.element(), result, saved, new LinkedHashMap<>());
    }

    private List<JsonObject> events(List<String> solve) throws IOException, InterruptedException {
      var arguments = new ArrayList<>(List.of("--json", "solve", "--assembly", assembly));
      arguments.addAll(solve);
      arguments.addAll(selection);
      var lines = command.run(site, arguments);
      require(inputs(site, site).equals(frozen), "A command changed its saved inputs.");
      var events = lines.stream().map(FreshSolves::parse).toList();
      require(
          !events.isEmpty()
              && text(events.getFirst(), "event").equals("started")
              && text(events.getLast(), "event").equals("finished"),
          "Incomplete solve.");
      return events;
    }

    private Answer answer(
        String element, JsonObject result, Answer saved, Map<Path, Fingerprint> stores)
        throws IOException {
      require(text(result, "outcome").equals("done"), "Unsuccessful solve for " + element);
      String job = text(result, "job");
      require(job.matches(DIGEST), "Invalid job identifier.");
      var changes = new TreeMap<Path, Change>();
      var members = new TreeMap<String, Member>();
      var offered = array(object(result, "edit"), "documentChanges");
      int end = guarded(offered, job);
      for (JsonValue item : offered.subList(0, end)) {
        var entry = object(item, "document change");
        switch (text(entry, "kind")) {
          case "solvedFile" -> {
            Path path = local(entry, "newUri");
            String name = path.getFileName().toString();
            require(
                path.getParent().equals(SOLVED) && name.matches(element + "\\." + NAME),
                "Unexpected destination for " + element);
            Path stage = staged(entry, job, "solutionFingerprint");
            String fingerprint = text(entry, "solutionFingerprint");
            var member = Member.read(stage, new Fingerprint(fingerprint));
            require(members.putIfAbsent(name, member) == null, "Repeated solved file.");
            verifyPrevious(entry, path);
          }
          case "solverStore" -> store(entry, job, stores, changes);
          case "designFile" -> design(entry, changes);
          default -> throw new IllegalArgumentException("Unsupported offer for " + element);
        }
      }
      require(
          !members.isEmpty() && members.keySet().containsAll(saved.members().keySet()),
          "Incomplete solved members for " + element);
      return new Answer(members, changes);
    }

    private void verifyPrevious(JsonObject entry, Path path) {
      var prior = entry.members().get("previousFingerprint");
      verifyPreviousValue(prior, Path.of(assembly).resolve(path));
    }

    /// The table and each solved file identify their own exact previous bytes.
    private void verifyPreviousValue(JsonValue prior, Path path) {
      require(
          frozen.containsKey(path)
              ? new JsonString(frozen.get(path).text()).equals(prior)
              : prior instanceof JsonNull,
          "The offer was made against a different answer.");
    }

    private void store(
        JsonObject entry, String job, Map<Path, Fingerprint> stores, Map<Path, Change> changes)
        throws IOException {
      for (JsonValue item : array(entry, "files")) {
        var move = object(item, "store file");
        Path path = local(move, "newUri");
        require(path.startsWith(STORES), "Invalid store path.");
        staged(move, job, "fingerprint");
        var after = new Fingerprint(text(move, "fingerprint"));
        var previous = stores.getOrDefault(path, frozen.get(Path.of(assembly).resolve(path)));
        if (!after.equals(previous)) {
          changes.put(
              path, new Change(previous == null ? "absent" : previous.text(), after.text()));
        }
        stores.put(path, after);
      }
    }

    private void design(JsonObject entry, Map<Path, Change> changes) {
      Path path = local(entry, "uri");
      require(!path.startsWith(STORES), "Invalid design path.");
      var prior = entry.members().get("fingerprint");
      var edits = entry.members().get("edits");
      require(
          edits instanceof JsonArray array && !array.elements().isEmpty(), "Empty design edit.");
      String before =
          prior instanceof JsonNull ? "absent" : new Fingerprint(text(entry, "fingerprint")).text();
      changes.put(path, new Change(before, Fingerprint.of(edits).text()));
    }

    /// Every world offer ends with its own staged copy of the table and the whole-set guard.
    private int guarded(List<JsonValue> changes, String job) throws IOException {
      int end = changes.size() - 2;
      require(end > 0, "Incomplete world offer.");
      var binding = object(changes.get(end), "solution bindings");
      var guard = object(changes.getLast(), "solve guard");
      require(
          text(guard, "kind").equals("solveGuard")
              && text(guard, "job").equals(job)
              && guard.members().size() == 4
              && new JsonInteger(1).equals(guard.members().get("version")),
          "Mismatched solve guard.");
      new Fingerprint(text(guard, "fingerprint"));
      Path target = Path.of(".ae-world/bindings", assembly + ".json");
      require(
          text(binding, "kind").equals("solutionBindings")
              && binding.members().size() == 5
              && destination(binding, "newUri").equals(target),
          "Unexpected solution bindings.");
      verifyPreviousValue(binding.members().get("previousFingerprint"), target);
      Path file = staged(binding, job, "fingerprint");
      require(
          file.equals(site.resolve(JOBS).resolve(job).resolve("bindings.json")),
          "Unexpected staged binding path.");
      return end;
    }

    /// A design, solved file or store entry is local to the checked assembly.
    private Path local(JsonObject entry, String field) {
      Path path = destination(entry, field);
      require(path.startsWith(assembly) && path.getNameCount() > 1, "Result outside the assembly.");
      return path.subpath(1, path.getNameCount());
    }

    private Path staged(JsonObject entry, String job, String field) throws IOException {
      Path path = destination(entry, "oldUri");
      require(path.startsWith(JOBS.resolve(job)), "Result outside the job directory.");
      Path file = site.resolve(path);
      require(
          file.toRealPath().equals(file) && hash(file).text().equals(text(entry, field)),
          "Staged file differs from its fingerprint.");
      return file;
    }

    private Path destination(JsonObject entry, String field) {
      Path path = Path.of(URI.create(text(entry, field)));
      require(path.equals(path.normalize()), "Noncanonical result path.");
      require(path.startsWith(site) && !path.equals(site), "Result outside the site.");
      return site.relativize(path);
    }
  }

  /// Keep the smallest useful evidence. Distinct reference observations are legitimate.
  private static void differences(
      List<String> misses, String reason, String element, Answer before, Answer after) {
    var names = new TreeSet<>(before.members().keySet());
    names.addAll(after.members().keySet());
    for (String name : names) {
      var left = before.members().get(name);
      var right = after.members().get(name);
      if (left == null || right == null || !left.payload().equals(right.payload())) {
        misses.add(
            reason
                + " "
                + element
                + " "
                + name
                + " payload "
                + (left == null ? "absent" : left.payload().text())
                + " "
                + (right == null ? "absent" : right.payload().text()));
      } else if (reason.equals("unmarked") && !left.file().equals(right.file())) {
        misses.add(
            reason
                + " "
                + element
                + " "
                + name
                + " context "
                + left.file().text()
                + " "
                + right.file().text());
      }
    }
  }

  /// Keep path identities without publishing the names of a user's source or store files.
  private static String evidence(String element, Path path, Change change) {
    String id = Fingerprint.of(path.toString().getBytes(StandardCharsets.UTF_8)).text();
    return element
        + " "
        + (path.startsWith(STORES) ? "store" : "design")
        + " "
        + id
        + " "
        + change.before()
        + " "
        + change.after();
  }

  private static JsonObject parse(String line) {
    if (CanonicalJson.readValue(line.getBytes(StandardCharsets.UTF_8))
            instanceof ReadResult.Accepted accepted
        && accepted.value() instanceof JsonObject object) return object;
    throw new IllegalArgumentException("Invalid solve event.");
  }

  private static String text(JsonObject object, String key) {
    if (object.members().get(key) instanceof JsonString value) return value.value();
    throw new IllegalArgumentException("Missing text field " + key);
  }

  private static JsonObject object(JsonObject object, String key) {
    return object(object.members().get(key), key);
  }

  private static JsonObject object(JsonValue item, String key) {
    if (item instanceof JsonObject value) return value;
    throw new IllegalArgumentException("Missing object field " + key);
  }

  private static List<JsonValue> array(JsonObject object, String key) {
    if (object.members().get(key) instanceof JsonArray value) return value.elements();
    throw new IllegalArgumentException("Missing array field " + key);
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalArgumentException(message);
  }
}
