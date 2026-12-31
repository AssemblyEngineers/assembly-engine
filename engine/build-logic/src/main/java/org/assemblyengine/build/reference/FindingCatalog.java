package org.assemblyengine.build.reference;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.assemblyengine.build.findings.Finding;

/// The finding-catalog gate. The catalog, `findings.json` in the contracts, is valid against its
/// schema; no entry's message, remedy, step, explanation or example cites a requirement id or a
/// documentation path; every code and cause a fixture expects is in it; every entry is expected by
/// a fixture, which is its test; every code raised in main source is in it; and every code a
/// fixture of a contract whose conformance run is on expects has a raiser.
///
/// A fixture expects a code when a line of a file named `findings.txt` under
/// `engine/conformance/fixtures/` starts with the code and its cause kind. Source raises a code
/// when the code appears as a whole string literal, such as `"AE2003"`.
public final class FindingCatalog {
  public static final String CATALOG = "contracts/findings.json";
  public static final String SCHEMA = "contracts/schemas/findings.schema.json";
  static final String FIXTURES = "engine/conformance/fixtures";

  private static final String EXPECTED = "findings.txt";
  private static final Pattern RAISED = Pattern.compile("\"(AE[1-8]\\d{3})\"");
  private static final Pattern CITATION =
      Pattern.compile("\\b(?:R-[A-Z]+|QG|QS)-[1-9]\\d*\\b|\\b[\\w./-]+\\.md\\b");
  private static final Set<String> PROSE = Set.of("message", "remedy", "explanation", "example");
  private static final Pattern WORD = Pattern.compile("\\S+", Pattern.UNICODE_CHARACTER_CLASS);

  private FindingCatalog() {}

  /// Where a code is expected or raised.
  private record Site(String path, int line) {}

  /// An entry of the catalog: the line it starts on and its cause kinds.
  private record Entry(int line, List<String> causes) {}

  /// The sites fixtures expect and any problems found while reading those expectations.
  private record Expected(Map<String, List<Site>> sites, List<Finding> findings) {}

  private record Raised(Set<String> codes, List<Finding> findings) {}

  /// Checks the catalog against the fixtures and the main source files, given relative to the
  /// repository.
  public static List<Finding> check(
      Path repository, List<String> sources, List<String> liveFixtures) throws IOException {
    for (String required : List.of(CATALOG, SCHEMA)) {
      if (!Files.isRegularFile(repository.resolve(required))) {
        return List.of(new Finding(required, 0, "the finding catalog needs this file"));
      }
    }

    var findings = new ArrayList<Finding>();
    ReferenceJson.Json schema;
    ReferenceJson.Json catalog;
    try {
      schema = ReferenceJson.parse(Files.readAllBytes(repository.resolve(SCHEMA)));
    } catch (ReferenceJson.Refused e) {
      return List.of(
          new Finding(SCHEMA, e.line(), "is refused by the JSON reader (" + e.getMessage() + ")"));
    }
    try {
      catalog = ReferenceJson.parse(Files.readAllBytes(repository.resolve(CATALOG)));
    } catch (ReferenceJson.Refused e) {
      return List.of(
          new Finding(CATALOG, e.line(), "is refused by the JSON reader (" + e.getMessage() + ")"));
    }

    try {
      findings.addAll(JsonSchema.of(schema).validate(CATALOG, catalog));
    } catch (IllegalArgumentException e) {
      return List.of(
          new Finding(SCHEMA, 0, "is not a schema the gate can check: " + e.getMessage()));
    }
    if (!findings.isEmpty()) {
      return List.copyOf(findings);
    }

    Map<String, Entry> entries = entries((ReferenceJson.JsonObject) catalog);
    checkProse((ReferenceJson.JsonObject) catalog, entries, findings);

    Expected result = expected(repository, entries);
    findings.addAll(result.findings());
    Map<String, List<Site>> expected = result.sites();

    for (var entry : entries.entrySet()) {
      if (!expected.containsKey(entry.getKey())) {
        findings.add(
            new Finding(
                CATALOG,
                entry.getValue().line(),
                entry.getKey() + " has no fixture that expects it, which would be its test"));
      }
    }

    Raised raised = scanRaisers(repository, sources, entries.keySet());
    findings.addAll(raised.findings());
    checkLiveExpectations(expected, liveFixtures, raised.codes(), findings);
    return List.copyOf(findings);
  }

  // A code only needs one raiser, but every occurrence of an unknown code gets its own finding.
  private static Raised scanRaisers(Path repository, List<String> sources, Set<String> catalogCodes)
      throws IOException {
    var codes = new TreeSet<String>();
    var findings = new ArrayList<Finding>();
    for (String source : sources) {
      List<String> lines = Files.readAllLines(repository.resolve(source), StandardCharsets.UTF_8);
      for (int i = 0; i < lines.size(); i++) {
        Matcher code = RAISED.matcher(lines.get(i));
        while (code.find()) {
          String id = code.group(1);
          if (catalogCodes.contains(id)) {
            codes.add(id);
          } else {
            findings.add(new Finding(source, i + 1, id + " is raised but is not in " + CATALOG));
          }
        }
      }
    }
    return new Raised(codes, findings);
  }

  private static void checkLiveExpectations(
      Map<String, List<Site>> expected,
      List<String> liveFixtures,
      Set<String> raised,
      List<Finding> findings) {
    for (var code : expected.entrySet()) {
      if (raised.contains(code.getKey())) {
        continue;
      }
      for (Site site : code.getValue()) {
        boolean live = liveFixtures.stream().anyMatch(f -> site.path().startsWith(f + "/"));
        if (live) {
          findings.add(
              new Finding(
                  site.path(),
                  site.line(),
                  code.getKey()
                      + " is expected by a contract whose conformance run is on, and no main source raises it"));
        }
      }
    }
  }

  // The catalog's entries by code, read once the schema has fixed their shape.
  private static Map<String, Entry> entries(ReferenceJson.JsonObject catalog) {
    var entries = new LinkedHashMap<String, Entry>();
    for (ReferenceJson.Member member : catalog.members()) {
      var entry = (ReferenceJson.JsonObject) member.value();
      List<String> causes =
          entry.members().stream()
              .filter(m -> m.key().equals("causes"))
              .flatMap(m -> ((ReferenceJson.JsonArray) m.value()).elements().stream())
              .map(c -> ((ReferenceJson.Text) c).chars())
              .toList();
      entries.put(member.key(), new Entry(entry.line(), causes));
    }

    return entries;
  }

  // The prose reaches users who have neither the documents nor the requirement ids.
  private static void checkProse(
      ReferenceJson.JsonObject catalog, Map<String, Entry> entries, List<Finding> findings) {
    for (ReferenceJson.Member member : catalog.members()) {
      for (ReferenceJson.Member field : ((ReferenceJson.JsonObject) member.value()).members()) {
        if (field.value() instanceof ReferenceJson.Text text && PROSE.contains(field.key())) {
          checkCitations(member.key() + " " + field.key(), text, findings);
        } else if (field.key().equals("steps")) {
          checkSteps(member.key(), entries.get(member.key()), field.value(), findings);
        }
      }
    }
  }

  private static void checkSteps(
      String code, Entry entry, ReferenceJson.Json value, List<Finding> findings) {
    for (var step : ((ReferenceJson.JsonObject) value).members()) {
      var text = (ReferenceJson.Text) step.value();
      String label = code + " step for " + step.key();
      if (!entry.causes().contains(step.key())) {
        findings.add(
            new Finding(
                CATALOG, text.line(), code + " has a step for unknown cause " + step.key()));
      }
      long words = WORD.matcher(text.chars()).results().limit(61).count();
      if (words == 0) {
        findings.add(new Finding(CATALOG, text.line(), label + " is blank"));
      } else if (words > 60) {
        findings.add(new Finding(CATALOG, text.line(), label + " exceeds 60 words"));
      }
      checkCitations(label, text, findings);
    }
  }

  private static void checkCitations(
      String label, ReferenceJson.Text text, List<Finding> findings) {
    Matcher citation = CITATION.matcher(text.chars());
    while (citation.find()) {
      findings.add(
          new Finding(
              CATALOG,
              text.line(),
              label + " cites " + citation.group() + ", which a user who reads it cannot follow"));
    }
  }

  // Every code a fixture expects, where, checking each against the catalog on the way.
  private static Expected expected(Path repository, Map<String, Entry> entries) throws IOException {
    var findings = new ArrayList<Finding>();
    var expected = new TreeMap<String, List<Site>>();
    Path root = repository.resolve(FIXTURES);
    if (!Files.isDirectory(root)) {
      return new Expected(expected, findings);
    }

    var files = new TreeSet<String>();
    try (Stream<Path> all = Files.walk(root)) {
      all.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().equals(EXPECTED))
          .map(p -> repository.relativize(p).toString().replace('\\', '/'))
          .forEach(files::add);
    }

    for (String file : files) {
      List<String> lines = Files.readAllLines(repository.resolve(file), StandardCharsets.UTF_8);
      for (int i = 0; i < lines.size(); i++) {
        String[] fields = lines.get(i).split(" ", -1);
        if (fields.length < 2) {
          findings.add(
              new Finding(
                  file, i + 1, "a line of " + EXPECTED + " starts with a code and a cause kind"));
          continue;
        }
        Entry entry = entries.get(fields[0]);
        if (entry == null) {
          findings.add(
              new Finding(file, i + 1, fields[0] + " is expected but is not in " + CATALOG));
          continue;
        }
        if (!entry.causes().contains(fields[1])) {
          findings.add(
              new Finding(
                  file,
                  i + 1,
                  fields[1] + " is not a cause kind of " + fields[0] + " in " + CATALOG));
        }
        expected.computeIfAbsent(fields[0], c -> new ArrayList<>()).add(new Site(file, i + 1));
      }
    }
    return new Expected(expected, findings);
  }
}
