package org.assemblyengine.engine.language;

import static org.assemblyengine.engine.language.TemplateFixtures.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceRange;
import org.junit.jupiter.api.Test;

class TemplateBindingConformanceTest {
  private final TemplateFixtures fixtures = new TemplateFixtures();

  TemplateBindingConformanceTest() throws IOException {}

  private static BoundSite bound(Outcome<BoundSite> result) {
    return (BoundSite) assertInstanceOf(Outcome.Done.class, result, result.toString()).value();
  }

  private static List<Finding> refused(Outcome<BoundSite> result) {
    if (result instanceof Outcome.Refused<BoundSite> failure) return failure.findings();
    throw new AssertionError("Expected a refusal");
  }

  private static List<Object> inputs(BoundSite bound) {
    return Sites.of(bound).extensions().stream()
        .map(element -> (Object) List.of(element.name(), element.kind(), element.members(),
            element.texts(), element.defaults())).toList();
  }

  @Test
  void expandedInputsMatchTheWrittenOutForms() throws IOException {
    for (String name : List.of("compatibility", "nested", "files", "scope", "format")) {
      String definitions = name.equals("files") ? read("files/definitions") : "";
      String library = List.of("files", "scope").contains(name) ? read(name + "/library") : "";
      var result = fixtures.bind(read(name + "/written"), definitions, library);
      assertEquals(inputs(bound(fixtures.bind(read(name + "/ordinary")))), inputs(bound(result)), name);
    }
  }

  @Test
  void eachCopyPreservesItsOwnSources() throws IOException {
    var site = bound(fixtures.bind(read("nested/written")));
    var dawn = site.expansion().origins("dawn");
    var dusk = site.expansion().origins("dusk");
    assertEquals(range(17, 23, 24), dawn.get("beats[1].count").token());
    assertEquals(range(20, 23, 24), dusk.get("beats[1].count").token());
    assertEquals(range(7, 33, 36), dawn.get("beats[1].pitch").token());
    assertEquals(range(1, 28, 31), dawn.get("beats[0].pitch").token());
    assertEquals(dawn.get("beats[0].pitch").token(), dusk.get("beats[0].pitch").token());
    assertFalse(dawn.containsKey("beats[0].parent"));
    assertEquals(range(7, 3, 8), dawn.get("beats[1].parent").token());
    assertTrue(dawn.get("beats[1].count").origins().stream()
        .map(origin -> origin.range().start().line()).toList().containsAll(List.of(17, 10, 6, 1, 7)));
  }

  @Test
  void forwardingKeepsTheValueAndTheCallsAcrossFiles() throws IOException {
    var site = bound(fixtures.bind(read("files/written"), read("files/definitions"), read("files/library")));
    var pale = site.expansion().origins("pale").get("each");
    assertEquals(range(1, 26, 27), pale.token());
    assertEquals(List.of("main/design.ae", "main/wash.ae", ".ae/libraries/" + "a".repeat(64) + "/design.ae"),
        pale.origins().stream().map(mark -> mark.range().start().path()).distinct().toList());
    assertEquals(".ae/libraries/" + "a".repeat(64) + "/design.ae",
        site.expansion().origins("dark").get("each").token().start().path());
  }

  @Test
  void libraryLiteralsAndDefaultsCannotCaptureCallerNames() throws IOException {
    String library = read("scope/library");
    String design = read("scope/written");
    for (String changed : List.of(
        library.replace("(target)", "").replace("$target", "blue")
            .replace("(name)", "").replace("(target = $name)", ""),
        library.replace("(target)", "(target = blue)"))) {
      var findings = refused(fixtures.bind(design, "", changed));
      assertEquals(1, findings.size());
      assertTrue(((Place.Position) findings.getFirst().place()).path().startsWith(".ae/libraries/"));
    }
  }

  @Test
  void diagnosticRangesMatchEveryToken() throws IOException {
    for (String name : List.of("fault", "cycle", "forwarded")) {
      check(read(name + "/written"), read(name + "/findings").lines().toList());
    }
    var lines = read("diagnostics/written").lines().toList();
    var findings = read("diagnostics/findings").lines().toList();
    for (int i = 0; i < lines.size(); i++) {
      String line = String.valueOf(i + 1);
      check("\n".repeat(i) + lines.get(i),
          findings.stream().filter(finding -> finding.startsWith(finding.substring(0, 6) + " | " + line + " ")).toList());
    }
    check(read("named/elements/written"), List.of("AE2709 | 4 each"));
  }

  private void check(String source, List<String> expected) {
    var result = fixtures.bind(source);
    if (expected.isEmpty()) {
      bound(result);
      return;
    }
    var actual = refused(result);
    assertEquals(expected.size(), actual.size(), source + actual);
    for (int i = 0; i < expected.size(); i++) {
      String[] sites = expected.get(i).split(" \\| ");
      var finding = actual.get(i);
      assertEquals(sites[0], finding.code().text(), source);
      var ranges = new ArrayList<SourceRange>();
      for (int j = 1; j < sites.length; j++) ranges.add(site(source, sites[j]));
      assertEquals(ranges.getFirst().start(), finding.place(), source);
      assertEquals(ranges, finding.marks().stream().map(mark -> mark.range()).toList(), source);
    }
  }

  private static SourceRange site(String source, String spec) {
    var words = spec.split(" ", 3);
    int line = Integer.parseInt(words[0]);
    boolean numbered = words.length == 3 && words[1].matches("[0-9]+");
    String token = numbered ? words[2] : spec.substring(words[0].length() + 1);
    String text = source.lines().toList().get(line - 1);
    int occurrence = numbered ? Integer.parseInt(words[1]) : 1;
    int at = -1;
    var match = java.util.regex.Pattern.compile("(?<![a-z_0-9$])" + java.util.regex.Pattern.quote(token)
        + "(?![a-z_0-9])").matcher(text);
    for (int i = 0; i < occurrence; i++) {
      assertTrue(match.find(), spec);
      at = match.start();
    }
    return range(line, at + 1, at + 1 + token.length());
  }

  static SourceRange range(int line, int start, int end) {
    return new SourceRange(new Place.Position("main/design.ae", line, start),
        new Place.Position("main/design.ae", line, end));
  }
}
