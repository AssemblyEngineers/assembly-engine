package org.assemblyengine.build.fixtures;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;
import org.assemblyengine.build.reference.Markdown;
import org.assemblyengine.build.reference.ReferenceJson;

/// The check that every canonical JSON fixture agrees with the canonical JSON contract: each value
/// case's canonical bytes and fingerprint, each refusal and its stage, and the fixture index
/// against the case directories and the contract's requirement ids. It reads the fixtures with
/// `ReferenceJson`, never with an implementation.
public final class CanonicalJsonFixtures {
  public static final String CONTRACT = "contracts/canonical-json.ids";
  static final String FIXTURES = "engine/conformance/fixtures/canonical-json";

  private static final String INDEX = "README.md";
  private static final String FINGERPRINT = "fingerprint.txt";
  private static final Pattern IDENTIFIER = Pattern.compile("R-[A-Z]+-[1-9]\\d*");
  private static final Pattern HEX = Pattern.compile("[ \\n]*([0-9a-f]{2}[ \\n]*)*");
  private static final Set<String> TOP_LEVEL =
      Set.of(INDEX, ".gitattributes", "values", "refuse", "refuse-fingerprint");

  private CanonicalJsonFixtures() {}

  /// A kind of case: its directory, the heading of its table in the index, and the files a case may
  /// hold.
  private enum Kind {
    VALUES(
        "values",
        "Values",
        Set.of("input.json", "input.hex", "canonical.json", "canonical.hex", FINGERPRINT)),
    REFUSALS("refuse", "Refusals", Set.of("input.json", "input.hex")),
    FINGERPRINT_REFUSALS("refuse-fingerprint", "Fingerprint refusals", Set.of(FINGERPRINT));

    private final String directory;
    private final String heading;
    private final Set<String> files;

    Kind(String directory, String heading, Set<String> files) {
      this.directory = directory;
      this.heading = heading;
      this.files = files;
    }
  }

  /// One case as the index lists it: the row, and for a refusal the stage its row names.
  private record Listed(Markdown.Row row, Optional<ReferenceJson.Stage> stage) {}

  /// One index row with the values used to report requirement errors.
  private record RequirementRow(Markdown index, Markdown.Row row, List<Finding> findings) {}

  /// The values needed to check the requirement citations in one row.
  private record RequirementInput(RequirementRow row, String cell, Set<String> defined) {}

  /// The files and findings for one fixture case.
  private record CaseInput(
      Path directory, String path, List<String> files, List<Finding> findings) {}

  /// The kind and case data used to check one fixture case.
  private record CaseCheckInput(Kind kind, CaseInput caseInput, Listed entry) {}

  /// Whether a byte representation must be present.
  private enum Presence {
    REQUIRED,
    OPTIONAL
  }

  /// The values needed to read one byte representation from a case.
  private record BytesInput(CaseInput caseInput, String stem, Presence presence) {}

  /// The case and its listed row used to check a refusal.
  private record RefusalInput(CaseInput caseInput, Listed entry) {}

  /// Checks the fixtures against the contract.
  ///
  /// @param contract the contract file
  /// @param fixtures the contract's fixture directory
  static List<Finding> check(Path contract, Path fixtures) throws IOException {
    if (!Files.isRegularFile(contract)) {
      return List.of(new Finding(CONTRACT, 0, "the contract is missing"));
    }
    if (!Files.isRegularFile(fixtures.resolve(INDEX))) {
      return List.of(
          new Finding(FIXTURES, 0, "there are no fixtures: the directory has no " + INDEX));
    }

    var index =
        new Markdown(
            FIXTURES + "/" + INDEX,
            Files.readString(fixtures.resolve(INDEX), StandardCharsets.UTF_8));
    var findings = new ArrayList<Finding>();
    Set<String> defined = defined(contract, findings);

    for (String name : list(fixtures)) {
      if (!TOP_LEVEL.contains(name)) {
        findings.add(new Finding(FIXTURES + "/" + name, 0, "is not part of the fixture layout"));
      }
    }

    for (Kind kind : Kind.values()) {
      Map<String, Listed> listed = listed(index, kind, defined, findings);
      Path directory = fixtures.resolve(kind.directory);
      List<String> cases = Files.isDirectory(directory) ? list(directory) : List.of();
      if (cases.isEmpty()) {
        findings.add(
            new Finding(FIXTURES + "/" + kind.directory, 0, "there are no cases of this kind"));
      }

      for (String name : listed.keySet()) {
        if (!cases.contains(name)) {
          findings.add(
              index.finding(
                  listed.get(name).row().line(), "`" + name + "` is listed but has no directory"));
        }
      }

      for (String name : cases) {
        String path = FIXTURES + "/" + kind.directory + "/" + name;
        Listed entry = listed.get(name);
        if (entry == null) {
          findings.add(
              new Finding(path, 0, "has no row under `## " + kind.heading + "` in " + INDEX));
        }
        if (!Files.isDirectory(directory.resolve(name))) {
          findings.add(new Finding(path, 0, "a case is a directory"));
          continue;
        }
        var caseInput =
            new CaseInput(directory.resolve(name), path, list(directory.resolve(name)), findings);
        checkCase(new CaseCheckInput(kind, caseInput, entry));
      }
    }
    return List.copyOf(findings);
  }

  private static Set<String> defined(Path contract, List<Finding> findings) throws IOException {
    var ids = new TreeSet<String>();
    int line = 0;
    for (String id : Files.readAllLines(contract, StandardCharsets.UTF_8)) {
      line++;
      if (!IDENTIFIER.matcher(id).matches() || !ids.add(id)) {
        findings.add(new Finding(CONTRACT, line, "invalid or duplicate identifier: " + id));
      }
    }
    return ids;
  }

  // The rows of a kind's table, by case name, reporting each malformed row.
  private static Map<String, Listed> listed(
      Markdown index, Kind kind, Set<String> defined, List<Finding> findings) {
    var listed = new TreeMap<String, Listed>();
    Optional<Markdown.Heading> heading = index.heading(2, kind.heading);
    List<String> columns =
        kind == Kind.REFUSALS
            ? List.of("Case", "Refused at", "Requirements")
            : List.of("Case", "Requirements");
    Optional<Markdown.Table> table =
        heading.flatMap(h ->
            index.tables(index.section(h)).stream()
                .filter(t -> columns.stream().allMatch(c -> t.column(c).isPresent()))
                .findFirst());
    if (table.isEmpty()) {
      findings.add(
          index.finding(
              0,
              "needs a table with "
                  + String.join(", ", columns)
                  + " columns under `## "
                  + kind.heading
                  + "`"));
      return listed;
    }

    for (Markdown.Row row : table.get().rows()) {
      String cell = row.cell(table.get().column("Case").orElseThrow());
      Optional<String> name = Markdown.codeSpan(cell);
      if (name.isEmpty()) {
        findings.add(index.finding(row.line(), "the case must be one code span, not " + cell));
        continue;
      }

      var requirementRow = new RequirementRow(index, row, findings);
      checkRequirements(
          new RequirementInput(
              requirementRow, row.cell(table.get().column("Requirements").orElseThrow()), defined));
      Optional<ReferenceJson.Stage> stage = Optional.empty();
      if (kind == Kind.REFUSALS) {
        stage =
            stage(index, row, row.cell(table.get().column("Refused at").orElseThrow()), findings);
      }
      if (listed.putIfAbsent(name.get(), new Listed(row, stage)) != null) {
        findings.add(index.finding(row.line(), "`" + name.get() + "` is listed twice"));
      }
    }

    return listed;
  }

  private static void checkRequirements(RequirementInput input) {
    if (input.cell().isBlank()) {
      input
          .row()
          .findings()
          .add(
              input
                  .row()
                  .index()
                  .finding(input.row().row().line(), "a case must cite at least one requirement"));
      return;
    }

    for (String part : input.cell().split(",")) {
      Optional<String> id = Markdown.codeSpan(part).filter(input.defined()::contains);
      if (id.isEmpty()) {
        input
            .row()
            .findings()
            .add(
                input
                    .row()
                    .index()
                    .finding(
                        input.row().row().line(),
                        part.strip() + " is not a requirement id that " + CONTRACT + " defines"));
      }
    }
  }

  private static Optional<ReferenceJson.Stage> stage(
      Markdown index, Markdown.Row row, String cell, List<Finding> findings) {
    Optional<String> label = Markdown.codeSpan(cell);
    Optional<ReferenceJson.Stage> stage =
        label.flatMap(value ->
            Arrays.stream(ReferenceJson.Stage.values())
                .filter(s -> s.label().equals(value))
                .findFirst());
    if (stage.isEmpty()) {
      findings.add(
          index.finding(
              row.line(),
              "the stage must be `utf-8`, `json`, `value` or `canonical`, not " + cell));
    }
    return stage;
  }

  private static void checkCase(CaseCheckInput input) throws IOException {
    Kind kind = input.kind();
    CaseInput caseInput = input.caseInput();
    List<String> files = caseInput.files();
    for (String file : files) {
      if (!kind.files.contains(file)) {
        caseInput
            .findings()
            .add(
                new Finding(
                    caseInput.path() + "/" + file,
                    0,
                    "is not a file a " + kind.directory + " case holds"));
      }
    }

    switch (kind) {
      case VALUES ->
          checkValue(caseInput.directory(), caseInput.path(), files, caseInput.findings());
      case REFUSALS -> checkRefusal(new RefusalInput(caseInput, input.entry()));
      case FINGERPRINT_REFUSALS ->
          checkFingerprintRefusal(
              caseInput.directory(), caseInput.path(), files, caseInput.findings());
    }
  }

  private static void checkValue(
      Path directory, String path, List<String> files, List<Finding> findings) throws IOException {
    var caseInput = new CaseInput(directory, path, files, findings);
    Optional<byte[]> canonical = bytes(new BytesInput(caseInput, "canonical", Presence.REQUIRED));
    if (canonical.isEmpty()) {
      return;
    }

    try {
      ReferenceJson.read(canonical.get());
    } catch (ReferenceJson.Refused refused) {
      findings.add(
          new Finding(path, 0, "the canonical bytes are refused at " + refused.getMessage()));
    }

    Optional<byte[]> input = bytes(new BytesInput(caseInput, "input", Presence.OPTIONAL));
    try {
      byte[] written = ReferenceJson.write(ReferenceJson.parse(input.orElse(canonical.get())));
      if (!Arrays.equals(written, canonical.get())) {
        findings.add(
            new Finding(
                path,
                0,
                "the canonical bytes of the input are "
                    + new String(written, StandardCharsets.UTF_8)
                    + ", not the canonical file"));
      }
    } catch (ReferenceJson.Refused refused) {
      findings.add(new Finding(path, 0, "the input is refused at " + refused.getMessage()));
    }

    if (!files.contains(FINGERPRINT)) {
      findings.add(new Finding(path, 0, "has no " + FINGERPRINT));
      return;
    }

    String expected = ReferenceJson.fingerprint(canonical.get());
    if (!Arrays.equals(
        Files.readAllBytes(directory.resolve(FINGERPRINT)),
        expected.getBytes(StandardCharsets.US_ASCII))) {
      findings.add(
          new Finding(
              path + "/" + FINGERPRINT,
              0,
              "must be exactly " + expected + " with no final newline"));
    }
  }

  private static void checkRefusal(RefusalInput refusal) throws IOException {
    CaseInput caseInput = refusal.caseInput();
    Optional<byte[]> input = bytes(new BytesInput(caseInput, "input", Presence.REQUIRED));
    if (input.isEmpty()) {
      return;
    }

    try {
      ReferenceJson.read(input.get());
      caseInput
          .findings()
          .add(
              new Finding(
                  caseInput.path(), 0, "the input is canonical JSON, which a reader accepts"));
    } catch (ReferenceJson.Refused refused) {
      Optional<ReferenceJson.Stage> expected =
          refusal.entry() == null ? Optional.empty() : refusal.entry().stage();
      if (expected.isPresent() && expected.get() != refused.stage()) {
        caseInput
            .findings()
            .add(
                new Finding(
                    caseInput.path(),
                    0,
                    "is listed as refused at `"
                        + expected.get().label()
                        + "` but is refused at "
                        + refused.getMessage()));
      }
    }
  }

  private static void checkFingerprintRefusal(
      Path directory, String path, List<String> files, List<Finding> findings) throws IOException {
    if (!files.contains(FINGERPRINT)) {
      findings.add(new Finding(path, 0, "has no " + FINGERPRINT));
      return;
    }
    if (ReferenceJson.isFingerprint(Files.readAllBytes(directory.resolve(FINGERPRINT)))) {
      findings.add(
          new Finding(path + "/" + FINGERPRINT, 0, "is a fingerprint, which a reader accepts"));
    }
  }

  // A case's `<stem>.json` or `<stem>.hex` as bytes, reporting a missing, doubled or malformed
  // file.
  private static Optional<byte[]> bytes(BytesInput input) throws IOException {
    CaseInput caseInput = input.caseInput();
    String stem = input.stem();
    List<String> files = caseInput.files();
    boolean json = files.contains(stem + ".json");
    boolean hex = files.contains(stem + ".hex");
    if (json && hex) {
      caseInput
          .findings()
          .add(new Finding(caseInput.path(), 0, "has both " + stem + ".json and " + stem + ".hex"));
      return Optional.empty();
    }
    if (json) {
      return Optional.of(Files.readAllBytes(caseInput.directory().resolve(stem + ".json")));
    }
    if (!hex) {
      if (input.presence() == Presence.REQUIRED) {
        caseInput
            .findings()
            .add(new Finding(caseInput.path(), 0, "has no " + stem + ".json or " + stem + ".hex"));
      }
      return Optional.empty();
    }
    // ISO 8859-1 reads any bytes, so a stray byte is reported by the pattern, not as an I/O
    // failure.
    String text =
        Files.readString(caseInput.directory().resolve(stem + ".hex"), StandardCharsets.ISO_8859_1);
    if (!HEX.matcher(text).matches()) {
      caseInput
          .findings()
          .add(
              new Finding(
                  caseInput.path() + "/" + stem + ".hex",
                  0,
                  "must hold pairs of lowercase hexadecimal digits separated by spaces or line feeds"));
      return Optional.empty();
    }
    return Optional.of(HexFormat.of().parseHex(text.replace(" ", "").replace("\n", "")));
  }

  // The names in a directory, sorted.
  private static List<String> list(Path directory) throws IOException {
    try (Stream<Path> entries = Files.list(directory)) {
      return entries.map(p -> p.getFileName().toString()).sorted().toList();
    }
  }
}
