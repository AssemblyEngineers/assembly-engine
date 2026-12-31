package org.assemblyengine.build.reference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.build.findings.Finding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Builds repositories whose catalog, fixtures and source disagree in each way
/// `findingCatalogCheck` enforces and checks that the check names each disagreement.
class FindingCatalogTest {
  private static final String SOURCE = "engine/engine/src/main/java/Bind.java";
  private static final String LIVE = "engine/conformance/fixtures/live";
  private static final String QUIET = "engine/conformance/fixtures/quiet";

  @TempDir Path repository;

  @BeforeEach
  void copySchema() throws IOException {
    Path real = Path.of(System.getProperty("assembly.engineDir")).getParent();
    write(
        FindingCatalog.SCHEMA,
        Files.readString(real.resolve(FindingCatalog.SCHEMA), StandardCharsets.UTF_8));
  }

  @Test
  void aCatalogThatAgreesWithTheFixturesAndTheSourcePasses() throws IOException {
    write(FindingCatalog.CATALOG, catalog("AE2003", "AE2004"));
    write(LIVE + "/a/findings.txt", "AE2003 missing site.ae 1:1\n");
    write(QUIET + "/a/findings.txt", "AE2004 missing site.ae 1:1\n");
    write(SOURCE, "class Bind { String code = \"AE2003\"; }\n");

    assertEquals(List.of(), check());
  }

  @Test
  void checksTheCausesAndLengthOfCatalogSteps() throws IOException {
    String steps =
        "\"steps\": {\"missing\": \""
            + "word ".repeat(60)
            + "extra\", \"other\": \"See example.md.\"}";
    write(
        FindingCatalog.CATALOG,
        catalog("AE2003").replace("\"example\":", steps + ", \"example\":"));
    write(QUIET + "/a/findings.txt", "AE2003 missing site.ae 1:1\n");

    var findings = check();
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 step for missing exceeds 60 words");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 has a step for unknown cause other");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 step for other cites example.md");
  }

  @Test
  void everyDisagreementIsReported() throws IOException {
    write(FindingCatalog.CATALOG, catalog("AE2003", "AE2004", "AE2005"));
    write(LIVE + "/a/findings.txt", "AE2003 missing site.ae 1:1\nAE2004 missing site.ae 1:1\n");
    write(
        QUIET + "/a/findings.txt",
        "AE2003 unheard site.ae 1:1\nAE2009 missing site.ae 1:1\nAE2003\n");
    write(SOURCE, "class Bind {\n  String code = \"AE2003\";\n  String other = \"AE2008\";\n}\n");

    List<Finding> findings = check();

    assertReported(findings, FindingCatalog.CATALOG, "AE2005 has no fixture that expects it");
    assertReported(
        findings,
        LIVE + "/a/findings.txt",
        "AE2004 is expected by a contract whose conformance run is on");
    assertReported(findings, QUIET + "/a/findings.txt", "unheard is not a cause kind of AE2003");
    assertReported(findings, QUIET + "/a/findings.txt", "AE2009 is expected but is not in");
    assertReported(findings, QUIET + "/a/findings.txt", "starts with a code and a cause kind");
    assertReported(findings, SOURCE, "AE2008 is raised but is not in");
    assertEquals(6, findings.size(), findings.toString());
  }

  @Test
  void anUnknownLiveExpectationDoesNotNeedARaiser() throws IOException {
    write(FindingCatalog.CATALOG, "{}\n");
    write(LIVE + "/a/findings.txt", "AE2099 missing site.ae 1:1\n");

    assertEquals(
        List.of(
            new Finding(
                LIVE + "/a/findings.txt",
                1,
                "AE2099 is expected but is not in " + FindingCatalog.CATALOG)),
        check());
  }

  @Test
  void mixedExpectationsKeepSitesAndDiagnosticsInTheirEstablishedOrder() throws IOException {
    write(FindingCatalog.CATALOG, catalog("AE2003", "AE2004", "AE2005", "AE2006"));
    write(LIVE + "/z/findings.txt", "AE2003 missing site.ae 1:1\n");
    write(LIVE + "/a/findings.txt", "AE2003 unheard site.ae 1:1\nAE2004 missing site.ae 1:1\n");
    write(QUIET + "/a/findings.txt", "AE2099 missing site.ae 1:1\nAE2005\n");
    write(SOURCE, "class Bind { String code = \"AE2004\"; }\n");

    List<Finding> findings = check();

    assertEquals(
        List.of(
            LIVE + "/a/findings.txt:1",
            QUIET + "/a/findings.txt:1",
            QUIET + "/a/findings.txt:2",
            FindingCatalog.CATALOG + ":4",
            FindingCatalog.CATALOG + ":5",
            LIVE + "/a/findings.txt:1",
            LIVE + "/z/findings.txt:1"),
        findings.stream().map(f -> f.path() + ":" + f.line()).toList(),
        findings.toString());

    assertTrue(findings.get(0).message().contains("unheard is not a cause kind"));
    assertTrue(findings.get(1).message().contains("AE2099 is expected but is not in"));
    assertTrue(findings.get(2).message().contains("starts with a code and a cause kind"));
    assertTrue(findings.get(3).message().contains("AE2005 has no fixture that expects it"));
    assertTrue(findings.get(4).message().contains("AE2006 has no fixture that expects it"));
    assertTrue(findings.get(5).message().contains("AE2003 is expected by a contract"));
    assertTrue(findings.get(6).message().contains("AE2003 is expected by a contract"));
  }

  @Test
  void aCatalogThatBreaksItsSchemaIsReportedAlone() throws IOException {
    write(FindingCatalog.CATALOG, "{\"AE2003\": {}}\n");
    write(QUIET + "/a/findings.txt", "AE2009 missing site.ae 1:1\n");

    List<Finding> findings = check();

    assertTrue(
        findings.stream()
            .allMatch(
                f -> f.path().equals(FindingCatalog.CATALOG) && f.message().contains("is missing")),
        findings.toString());
  }

  @Test
  void anIdOrAPathInAnEntrysProseIsReportedAtItsField() throws IOException {
    write(
        FindingCatalog.CATALOG,
        proseCatalog(
            "see R-PLAN-12",
            "read examples/syntax.md",
            "QS-5 and R-EXTCOND-8, QG-1",
            "examples/x.md\\n"));
    write(QUIET + "/a/findings.txt", "AE2003 missing site.ae 1:1\n");

    List<Finding> findings = check();

    assertReported(findings, FindingCatalog.CATALOG, "AE2003 message cites R-PLAN-12");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 remedy cites examples/syntax.md");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 explanation cites QS-5");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 explanation cites R-EXTCOND-8");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 explanation cites QG-1");
    assertReported(findings, FindingCatalog.CATALOG, "AE2003 example cites examples/x.md");
    assertEquals(6, findings.size(), findings.toString());
  }

  @Test
  void proseThatOnlyLooksLikeAnIdOrAPathPasses() throws IOException {
    write(
        FindingCatalog.CATALOG,
        proseCatalog(
            "R-1 and BAR-PLAN-3", "see the input folder", "xexamples/y and QS-0", "sample data"));
    write(QUIET + "/a/findings.txt", "AE2003 missing site.ae 1:1\n");

    assertEquals(List.of(), check());
  }

  @Test
  void aMissingCatalogOrSchemaFails() throws IOException {
    assertReported(check(), FindingCatalog.CATALOG, "the finding catalog needs this file");
  }

  private List<Finding> check() throws IOException {
    return FindingCatalog.check(
        repository,
        Files.exists(repository.resolve(SOURCE)) ? List.of(SOURCE) : List.of(),
        List.of(LIVE));
  }

  private static String catalog(String... codes) {
    var out = new StringBuilder("{\n");
    for (int i = 0; i < codes.length; i++) {
      out.append("  \"")
          .append(codes[i])
          .append(
              "\": {\"name\": \"bind.member\", \"owner\": \"kernel\", \"severity\": \"error\", ")
          .append("\"downgradable\": false, \"causes\": [\"missing\"], \"message\": \"m\", ")
          .append("\"remedy\": \"r\", \"explanation\": \"e\", \"example\": \"x\"}")
          .append(i < codes.length - 1 ? ",\n" : "\n");
    }
    return out.append("}\n").toString();
  }

  private static String proseCatalog(
      String message, String remedy, String explanation, String example) {
    return "{\n  \"AE2003\": {\"name\": \"bind.member\", \"owner\": \"kernel\", \"severity\": \"error\", "
        + "\"downgradable\": false, \"causes\": [\"missing\"], \"message\": \""
        + message
        + "\", "
        + "\"remedy\": \""
        + remedy
        + "\", \"explanation\": \""
        + explanation
        + "\", "
        + "\"example\": \""
        + example
        + "\"}\n}\n";
  }

  private void write(String relative, String content) throws IOException {
    Path file = repository.resolve(relative);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
  }

  private static void assertReported(List<Finding> findings, String path, String message) {
    assertTrue(
        findings.stream().anyMatch(f -> f.path().equals(path) && f.message().contains(message)),
        "expected " + path + ": " + message + " in " + findings);
  }
}
