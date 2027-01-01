package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.apply.ScriptedMod;
import picocli.CommandLine.Help.Ansi;

/// Running `ae` on, reading, copying and comparing the files of a command-line fixture case, which
/// the command-line conformance tests share.
final class CaseFiles {
  private static final Pattern FINDING_LINE =
      Pattern.compile("(AE\\d{4}) ([a-z_]+)(?: at (.+?))?: .*");
  private static final Pattern POSITION = Pattern.compile("(.+):(\\d+):(\\d+)");
  private static final Pattern RESULT_MEMBER =
      Pattern.compile("\"(cells|id|key|request)\":(\"[^\"]*\"|\\d+)");
  private static final String RECEIPTS = "receipts/";
  private static final String INDEX = "index/";
  // The lock file of the index, which a merge, an unmerge and a verify leave empty.
  static final String LOCK = ".ae/index/lock";
  static final String PUBLICATION_LOCK = ".ae/.publish.lock";
  private static final String SNAPSHOTS = ".ae/snapshots/";
  // The lock files of the snapshot store, which a fetch makes with the store, empty.
  static final List<String> STORE_LOCKS =
      List.of(SNAPSHOTS + ".fetch.lock", SNAPSHOTS + ".plan.lock", SNAPSHOTS + ".prune.lock");

  private CaseFiles() {}

  /// A disposable world for store tests. A query must still ignore broken designs and locks.
  static Map<String, byte[]> world(Path root, String dimension) throws IOException {
    Files.createDirectories(root.resolve("bay"));
    Files.createDirectories(root.resolve(".ae-world"));
    Files.writeString(root.resolve("world.ae"), "world hall { language = 1 format = 2 }");
    Files.writeString(
        root.resolve("bay/assembly.ae"),
        "assembly bay { dimension = \""
            + dimension
            + "\" bounds = { min = [0,0,0] max = [15,15,15] } }");
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":2,\"world\":\"hall\"}");
    return read(root);
  }

  /// Gives a site whose files hold a snapshot store the store's three empty lock files, as a store
  /// a fetch made holds them, so that a command that takes a lock of the store creates none there.
  static void storeLocks(Map<String, byte[]> files) {
    if (files.keySet().stream().anyMatch(path -> path.startsWith(SNAPSHOTS))) {
      STORE_LOCKS.forEach(lock -> files.put(lock, new byte[0]));
    }
  }

  /// The `cells`, `id`, `key` and `request` of a transaction state, as their JSON text.
  static Map<String, String> members(String result) {
    var members = new TreeMap<String, String>();
    Matcher member = RESULT_MEMBER.matcher(result);
    while (member.find()) {
      members.put(member.group(1), member.group(2));
    }
    return members;
  }

  /// A case that ends with a receipt store expects exactly the store of the receipt fixture case
  /// its `receipts.from` names, in place of the receipts it started with.
  static void expectedReceipts(Path fixtures, Path directory, Map<String, byte[]> expected)
      throws IOException {
    Path from = directory.resolve("receipts.from");
    if (!Files.exists(from)) {
      return;
    }
    expected.keySet().removeIf(path -> path.startsWith(RECEIPTS));
    Path store = fixtures.resolve(text(from).strip()).resolve("receipts");
    for (Map.Entry<String, byte[]> file : read(store).entrySet()) {
      expected.put(RECEIPTS + file.getKey(), file.getValue());
    }
  }

  /// A case whose `index.base` names an index fixture case starts with that case's `index/`.
  static void layIndex(Path fixtures, Path directory, Path work) throws IOException {
    Path base = directory.resolve("index.base");
    if (Files.exists(base)) {
      copy(fixtures.resolve(text(base).strip()).resolve("index"), work.resolve("index"));
    }
  }

  /// A case whose `index.from` names an index fixture case ends with exactly that case's `index/`,
  /// and with the empty lock file that a merge or an unmerge leaves.
  static void expectedIndex(Path fixtures, Path directory, Map<String, byte[]> expected)
      throws IOException {
    Path from = directory.resolve("index.from");
    if (!Files.exists(from)) {
      return;
    }
    expected.keySet().removeIf(path -> path.startsWith(INDEX));
    Path index = fixtures.resolve(text(from).strip()).resolve("index");
    if (Files.isDirectory(index)) {
      for (Map.Entry<String, byte[]> file : read(index).entrySet()) {
        expected.put(INDEX + file.getKey(), file.getValue());
      }
    }
    expected.put(LOCK, new byte[0]);
  }

  /// Scripts a mod's answer to the lookup of each receipt of the starting store that the case gives
  /// a `<mod>-lookup.<id>.json` for, as reconciliation sends it: the route is the transaction id of
  /// the key of the receipt's request, the body is that file and the status is the case's
  /// `<mod>-lookup.<id>.status`, or 200 when it has none.
  static void lookups(Path fixtures, Path directory, ScriptedMod mod, String name)
      throws IOException {
    Path base = directory.resolve("receipts.base");
    if (!Files.exists(base)) {
      return;
    }
    Path store = fixtures.resolve(text(base).strip()).resolve("receipts");
    String prefix = name + "-lookup.";
    try (Stream<Path> entries = Files.list(directory)) {
      for (Path answer : entries.sorted().toList()) {
        String file = answer.getFileName().toString();
        if (!file.startsWith(prefix) || !file.endsWith(".json")) {
          continue;
        }
        String id = file.substring(prefix.length(), file.length() - ".json".length());
        String request = text(store.resolve(id).resolve("request.json"));
        String key = members(request).get("key").replace("\"", "");
        Path status = directory.resolve(prefix + id + ".status");
        int code = Files.exists(status) ? Integer.parseInt(text(status).strip()) : 200;
        mod.on(
            "GET /v1/transactions/" + transactionId(key),
            new ScriptedMod.Reply(code, text(answer)));
      }
    }
  }

  // The transaction id of a key: `tx-` and the SHA-256 digest of the key in lowercase hexadecimal
  private static String transactionId(String key) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
      return "tx-" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("every Java platform has SHA-256", e);
    }
  }

  /// What a run of `ae` returned and wrote.
  ///
  /// @param refusal the one line `--json` prints for a refused command line whose text, which names
  ///   no cause, is in `err`; empty for any other run
  record Run(int status, String out, String err, String refusal) {
    Run(int status, String out, String err) {
      this(status, out, err, "");
    }

    /// Everything the run printed, standard output first.
    String printed() {
      return out + err;
    }

    /// What the run printed, then the line a refused command line's findings are read from.
    String stated() {
      return printed() + refusal;
    }
  }

  /// Runs `ae` with the arguments in the site directory, collecting what it writes as UTF-8.
  static Run run(List<String> arguments, Path site) {
    return run(arguments, site, Engine.COMPONENT_READ_TIMEOUT);
  }

  /// Runs `ae` as [#run(List, Path)] does, with a request of `ae component add` waiting at most
  /// `componentReadTimeout` for a byte of the host's answer.
  static Run run(List<String> arguments, Path site, Duration componentReadTimeout) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            arguments,
            site,
            InputStream.nullInputStream(),
            new Ae.Output(
                new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8),
                Ansi.OFF),
            componentReadTimeout);

    String errors = err.toString(StandardCharsets.UTF_8);
    return new Run(
        status,
        out.toString(StandardCharsets.UTF_8),
        errors,
        errors.startsWith("error[AE1003]: ") ? refusal(arguments, site, componentReadTimeout) : "");
  }

  // A refused line writes nothing, so it can run again. `--json` takes the place of `--short`.
  private static String refusal(List<String> arguments, Path site, Duration componentReadTimeout) {
    var canonical = new ArrayList<>(arguments);
    if (!canonical.isEmpty() && canonical.getFirst().equals("--short")) {
      canonical.removeFirst();
    }

    canonical.addFirst("--json");
    return run(canonical, site, componentReadTimeout).err();
  }

  /// A case states the standard output, standard error and exit status of its run in `stdout.txt`,
  /// `stderr.txt` and `exit.txt`, and the findings the run printed.
  static void assertOutputs(Path directory, List<String> arguments, Run run) throws IOException {
    assertOutputs(directory, arguments, run, UnaryOperator.identity());
  }

  /// As [#assertOutputs(Path, List, Run)], for a case whose `stdout.txt` and `stderr.txt` hold
  /// placeholders that the expansion replaces with the values of the run.
  static void assertOutputs(
      Path directory, List<String> arguments, Run run, UnaryOperator<String> expansion)
      throws IOException {
    assertEquals(expansion.apply(text(directory.resolve("stdout.txt"))), run.out(), "stdout");
    assertEquals(expansion.apply(text(directory.resolve("stderr.txt"))), run.err(), "stderr");
    assertEquals(
        Integer.parseInt(text(directory.resolve("exit.txt")).strip()), run.status(), "exit status");
    assertFindings(directory, arguments, run.stated(), expansion);
  }

  /// Keep each terminal fixture's complete original assertions. Text cases with findings run a
  /// second command on a disposable copy, so the machine evidence is independent of the text.
  static Run terminal(
      Path directory, List<String> arguments, Path site, UnaryOperator<String> expansion)
      throws IOException {
    String expected = expansion.apply(text(directory.resolve("stdout.txt")));
    String json = "";
    Map<String, byte[]> originals = Map.of();
    if (expected.lines().anyMatch(line -> FINDING_LINE.matcher(line).matches())) {
      originals = read(site);
      json = machineCopy(arguments, site).out();
    }
    Run run = run(arguments, site);
    assertTerminal(directory, arguments, run, expansion, json, originals);
    return run;
  }

  /// The JSON command sees the same initial files as the text command, including the history of any
  /// previously published plans.
  static Run machineCopy(List<String> arguments, Path site) throws IOException {
    Path copy = Files.createTempDirectory("finding-case");
    try {
      copy(site, copy);
      var command = new ArrayList<>(arguments);
      command.addFirst("--json");
      return run(command, copy);
    } finally {
      delete(copy);
    }
  }

  /// Compare the original event fields and every non-finding line before checking the new text.
  static void assertTerminal(
      Path directory,
      List<String> arguments,
      Run run,
      UnaryOperator<String> expansion,
      String json,
      Map<String, byte[]> originals)
      throws IOException {
    String expected = expansion.apply(text(directory.resolve("stdout.txt")));
    if (!arguments.isEmpty() && arguments.getFirst().equals("--json")) {
      assertEquals(expected, TerminalAssertions.legacy(run.out()), "stdout");
    } else if (!json.isEmpty()) {
      assertEquals(TerminalAssertions.expanded(expected, json, originals), run.out(), "stdout");
    } else {
      assertEquals(expected, run.out(), "stdout");
    }
    assertEquals(expansion.apply(text(directory.resolve("stderr.txt"))), run.err(), "stderr");
    assertEquals(
        Integer.parseInt(text(directory.resolve("exit.txt")).strip()), run.status(), "exit status");
    assertFindings(directory, arguments, expected + run.err() + run.refusal(), expansion);
  }

  /// A case that prints text states its findings, and they are the finding lines it printed.
  static void assertFindings(Path directory, List<String> arguments, String printed)
      throws IOException {
    assertFindings(directory, arguments, printed, UnaryOperator.identity());
  }

  /// Project visible paths in the expected findings by the same rule as the text output.
  private static void assertFindings(
      Path directory, List<String> arguments, String printed, UnaryOperator<String> expansion)
      throws IOException {
    Path expected = directory.resolve("findings.txt");
    if (!Files.exists(expected)) {
      return;
    }
    boolean json = !arguments.isEmpty() && arguments.getFirst().equals("--json");
    assertFalse(json, "a --json case states its findings in its stdout");
    assertEquals(
        lines(expected).stream().map(expansion).toList(), printedFindings(printed), "findings");
  }

  /// The findings among the lines a run printed, as a case's `findings.txt` states them: code,
  /// cause, path or `-`, line:column or `-`.
  static List<String> printedFindings(String printed) {
    var found = new ArrayList<String>();
    for (String line : printed.lines().toList()) {
      Matcher finding = FINDING_LINE.matcher(line);
      if (finding.matches()) {
        found.add(finding.group(1) + " " + finding.group(2) + " " + place(finding.group(3)));
      }
    }
    return found;
  }

  private static String place(String text) {
    if (text == null) {
      return "- -";
    }
    Matcher position = POSITION.matcher(text);
    return position.matches()
        ? position.group(1) + " " + position.group(2) + ":" + position.group(3)
        : text + " -";
  }

  static void assertSameFiles(Map<String, byte[]> expected, Map<String, byte[]> actual) {
    assertEquals(expected.keySet(), actual.keySet(), "files left on disk");
    for (Map.Entry<String, byte[]> file : expected.entrySet()) {
      assertEquals(
          new String(file.getValue(), StandardCharsets.UTF_8),
          new String(actual.get(file.getKey()), StandardCharsets.UTF_8),
          file.getKey());
      // Text shows a difference readably, but a chunk file is bytes that UTF-8 decoding can blur.
      assertArrayEquals(file.getValue(), actual.get(file.getKey()), file.getKey());
    }
  }

  // An absent file stands for empty output.
  static String text(Path file) throws IOException {
    return Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
  }

  static List<String> lines(Path file) throws IOException {
    return Files.readAllLines(file, StandardCharsets.UTF_8);
  }

  static Map<String, byte[]> read(Path root) throws IOException {
    var files = new TreeMap<String, byte[]>();
    try (Stream<Path> walk = Files.walk(root)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(root.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
      }
    }
    return files;
  }

  static void copy(Path from, Path to) throws IOException {
    for (Map.Entry<String, byte[]> file : read(from).entrySet()) {
      Path target = to.resolve(file.getKey());
      Files.createDirectories(target.getParent());
      Files.write(target, file.getValue());
    }
  }

  static void delete(Path directory) throws IOException {
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
        Files.delete(path);
      }
    }
  }
}
