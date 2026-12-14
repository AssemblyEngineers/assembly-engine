package org.assemblyengine.build.fixtures;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.build.NestedBuild;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Builds canonical JSON fixture trees that break each rule `canonicalJsonFixtures` enforces and
/// checks that the build names each break, while a tree that follows every rule passes.
class CanonicalJsonFixturesGateTest {
  private static final String FIXTURES = "engine/conformance/fixtures/canonical-json/";
  private static final String CONTRACT =
      """
      R-FINGERPRINT-1
      R-JSON-1
      R-JSON-15
      """;

  @TempDir Path temp;

  @Test
  void fixturesThatFollowTheContractPass() {
    var build = new NestedBuild(temp);
    write(build, "contracts/canonical-json.ids", CONTRACT);
    write(
        build,
        FIXTURES + "README.md",
        index(
            "| `spaced` | `R-JSON-1` | Spaces go |\n| `bare` | `R-JSON-1`, `R-FINGERPRINT-1` | No input file |\n",
            "| `fraction` | `value` | `R-JSON-15` | A fraction |\n| `bad-utf8` | `utf-8` | `R-JSON-15` | A stray byte |\n",
            "| `short` | `R-FINGERPRINT-1` | Too few digits |\n"));
    write(build, FIXTURES + "values/spaced/input.json", "[ 1, -0 ]\n");
    write(build, FIXTURES + "values/spaced/canonical.json", "[1,0]");
    write(build, FIXTURES + "values/spaced/fingerprint.txt", fingerprint("[1,0]"));

    write(
        build, FIXTURES + "values/bare/canonical.hex", "7b 22 62 22 3a 31 2c\n22 61 22 3a 32 7d\n");
    write(build, FIXTURES + "values/bare/fingerprint.txt", fingerprint("{\"b\":1,\"a\":2}"));
    write(build, FIXTURES + "refuse/fraction/input.json", "1.5");
    write(build, FIXTURES + "refuse/bad-utf8/input.hex", "22 ff 22\n");
    write(build, FIXTURES + "refuse-fingerprint/short/fingerprint.txt", "sha256:abc");

    String output = build.fails("canonicalJsonFixtures").getOutput();

    // `bare` holds keys out of order, so it is the one break in the tree; fixing it must pass.
    assertTrue(
        output.contains("values/bare:0: the canonical bytes are refused at canonical"), output);
    write(
        build, FIXTURES + "values/bare/canonical.hex", "7b 22 61 22 3a 32 2c\n22 62 22 3a 31 7d\n");
    write(build, FIXTURES + "values/bare/fingerprint.txt", fingerprint("{\"a\":2,\"b\":1}"));

    BuildResult result = build.succeeds("canonicalJsonFixtures");

    assertEquals(TaskOutcome.SUCCESS, result.task(":canonicalJsonFixtures").getOutcome());

    // A run on the same bytes is skipped, and an edit to either input reruns the gate. The input's
    // bytes change and its canonical form does not, so the first rerun passes.
    assertEquals(TaskOutcome.UP_TO_DATE, outcome(build), "a run with nothing changed");
    write(build, FIXTURES + "values/spaced/input.json", "[ 1,  -0 ]\n");
    assertEquals(TaskOutcome.SUCCESS, outcome(build), "a run after a fixture changed");
    write(
        build,
        "contracts/canonical-json.ids",
        CONTRACT.replace("R-JSON-1\nR-JSON-15", "R-JSON-15\nR-JSON-1"));
    assertEquals(TaskOutcome.SUCCESS, outcome(build), "a run after the contract changed");

    // A broken gate must break again on the next run, not pass because nothing changed since.
    write(build, FIXTURES + "values/spaced/canonical.json", "[1, 0]");
    for (String run : List.of("the first run after the break", "a run after the failure")) {
      assertEquals(
          TaskOutcome.FAILED,
          build.fails("canonicalJsonFixtures").task(":canonicalJsonFixtures").getOutcome(),
          run);
    }
  }

  private static TaskOutcome outcome(NestedBuild build) {
    return build.succeeds("canonicalJsonFixtures").task(":canonicalJsonFixtures").getOutcome();
  }

  // The contract is a declared root of its own, not a tree, and a link in its place has the same
  // fingerprint as the file it replaces.
  @Test
  void aLinkInPlaceOfTheContractRerunsTheGate() throws IOException {
    var build = new NestedBuild(temp);
    write(build, "contracts/canonical-json.ids", CONTRACT);
    write(
        build,
        FIXTURES + "README.md",
        index(
            "| `spaced` | `R-JSON-1` | Spaces go |\n",
            "| `fraction` | `value` | `R-JSON-15` | A fraction |\n",
            "| `short` | `R-FINGERPRINT-1` | Too few digits |\n"));
    write(build, FIXTURES + "values/spaced/input.json", "[ 1, -0 ]\n");
    write(build, FIXTURES + "values/spaced/canonical.json", "[1,0]");
    write(build, FIXTURES + "values/spaced/fingerprint.txt", fingerprint("[1,0]"));
    write(build, FIXTURES + "refuse/fraction/input.json", "1.5");
    write(build, FIXTURES + "refuse-fingerprint/short/fingerprint.txt", "sha256:abc");

    assertEquals(TaskOutcome.SUCCESS, outcome(build), "the first run");
    assertEquals(TaskOutcome.UP_TO_DATE, outcome(build), "a run with nothing changed");

    Path contract = temp.resolve("contracts/canonical-json.ids");
    Path held = temp.resolve("held-outside-the-trees");
    Files.move(contract, held);
    Files.createSymbolicLink(contract, held);

    assertEquals(TaskOutcome.SUCCESS, outcome(build), "a run after the contract became a link");
  }

  @Test
  void everyBreakOfTheFixturesIsReported() {
    var build = new NestedBuild(temp);
    write(build, "contracts/canonical-json.ids", CONTRACT);
    write(
        build,
        FIXTURES + "README.md",
        index(
            """
            | `not-canonical` | `R-JSON-1` | Spaced canonical bytes |
            | `wrong-fingerprint` | `R-JSON-1` | A final newline in the fingerprint |
            | `wrong-input` | `R-JSON-1` | An input of another value |
            | `doubled` | `R-JSON-1` | Two canonical files |
            | `stray-file` | `R-JSON-1` | A file a case does not hold |
            | `bad-hex` | `R-JSON-1` | Uppercase hex |
            | `uncited` | `R-JSON-99`, R-JSON-1 | An undefined id and a bare one |
            | `ghost` | `R-JSON-1` | Listed with no directory |
            | `wrong-input` | `R-JSON-1` | Listed twice |
            """,
            """
            | `accepted` | `json` | `R-JSON-15` | Canonical bytes |
            | `wrong-stage` | `json` | `R-JSON-15` | A fraction, refused at value |
            | `odd-stage` | `maybe` | `R-JSON-15` | No such stage |
            """,
            "| `valid` | `R-FINGERPRINT-1` | A real fingerprint |\n"));
    write(build, FIXTURES + "extra.txt", "Not part of the layout.\n");
    write(build, FIXTURES + "values/not-canonical/canonical.json", "[1, 2]");
    write(build, FIXTURES + "values/not-canonical/fingerprint.txt", fingerprint("[1, 2]"));
    write(build, FIXTURES + "values/wrong-fingerprint/canonical.json", "null");
    write(build, FIXTURES + "values/wrong-fingerprint/fingerprint.txt", fingerprint("null") + "\n");
    write(build, FIXTURES + "values/wrong-input/input.json", "[2]");
    write(build, FIXTURES + "values/wrong-input/canonical.json", "[1]");
    write(build, FIXTURES + "values/wrong-input/fingerprint.txt", fingerprint("[1]"));

    write(build, FIXTURES + "values/doubled/canonical.json", "null");
    write(build, FIXTURES + "values/doubled/canonical.hex", "6e 75 6c 6c\n");
    write(build, FIXTURES + "values/doubled/fingerprint.txt", fingerprint("null"));
    write(build, FIXTURES + "values/stray-file/canonical.json", "true");
    write(build, FIXTURES + "values/stray-file/fingerprint.txt", fingerprint("true"));
    write(build, FIXTURES + "values/stray-file/notes.txt", "Not a fixture file.\n");
    write(build, FIXTURES + "values/bad-hex/canonical.hex", "6E 75 6C 6C\n");
    write(build, FIXTURES + "values/bad-hex/fingerprint.txt", fingerprint("null"));

    write(build, FIXTURES + "values/uncited/canonical.json", "false");
    write(build, FIXTURES + "values/uncited/fingerprint.txt", fingerprint("false"));
    write(build, FIXTURES + "values/unlisted/canonical.json", "0");
    write(build, FIXTURES + "values/unlisted/fingerprint.txt", fingerprint("0"));
    write(build, FIXTURES + "refuse/accepted/input.json", "null");
    write(build, FIXTURES + "refuse/wrong-stage/input.json", "1.5");
    write(build, FIXTURES + "refuse/odd-stage/input.json", "01");
    write(build, FIXTURES + "refuse-fingerprint/valid/fingerprint.txt", fingerprint("null"));

    String output = build.fails("canonicalJsonFixtures").getOutput();

    assertLayoutAndIndexErrors(output);
    assertValueErrors(output);
    assertRefusalErrors(output);
  }

  private static void assertLayoutAndIndexErrors(String output) {
    String values = FIXTURES + "values/";
    assertTrue(
        output.contains(FIXTURES + "extra.txt:0: is not part of the fixture layout"), output);
    assertTrue(output.contains("`ghost` is listed but has no directory"), output);
    assertTrue(output.contains("`wrong-input` is listed twice"), output);
    assertTrue(
        output.contains(values + "unlisted:0: has no row under `## Values` in README.md"), output);
    assertTrue(
        output.contains(
            "`R-JSON-99` is not a requirement id that contracts/canonical-json.ids defines"),
        output);
    assertTrue(
        output.contains(
            ": R-JSON-1 is not a requirement id that contracts/canonical-json.ids defines"),
        output);
    assertTrue(
        output.contains("the stage must be `utf-8`, `json`, `value` or `canonical`, not `maybe`"),
        output);
  }

  private static void assertValueErrors(String output) {
    String values = FIXTURES + "values/";
    assertTrue(
        output.contains(values + "not-canonical:0: the canonical bytes are refused at canonical"),
        output);
    assertTrue(
        output.contains(
            values
                + "not-canonical:0: the canonical bytes of the input are [1,2], not the canonical file"),
        output);
    assertTrue(
        output.contains(
            values + "wrong-fingerprint/fingerprint.txt:0: must be exactly " + fingerprint("null")),
        output);
    assertTrue(
        output.contains(
            values
                + "wrong-input:0: the canonical bytes of the input are [2], not the canonical file"),
        output);
    assertTrue(
        output.contains(values + "doubled:0: has both canonical.json and canonical.hex"), output);
    assertTrue(
        output.contains(values + "stray-file/notes.txt:0: is not a file a values case holds"),
        output);
    assertTrue(
        output.contains(
            values + "bad-hex/canonical.hex:0: must hold pairs of lowercase hexadecimal digits"),
        output);
    assertFalse(output.contains(values + "uncited:0:"), output);
  }

  private static void assertRefusalErrors(String output) {
    assertTrue(
        output.contains(
            FIXTURES + "refuse/accepted:0: the input is canonical JSON, which a reader accepts"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "refuse/wrong-stage:0: is listed as refused at `json` but is refused at value: 1.5 is not an integer"),
        output);
    assertTrue(
        output.contains(
            FIXTURES
                + "refuse-fingerprint/valid/fingerprint.txt:0: is a fingerprint, which a reader accepts"),
        output);
  }

  @Test
  void missingFixturesFail() {
    var build = new NestedBuild(temp);
    write(build, "contracts/canonical-json.ids", CONTRACT);

    String absent = build.fails("canonicalJsonFixtures").getOutput();

    assertTrue(
        absent.contains(
            "fixtures/canonical-json:0: there are no fixtures: the directory has no README.md"),
        absent);

    write(build, FIXTURES + "README.md", index("", "", ""));

    String empty = build.fails("canonicalJsonFixtures").getOutput();

    assertTrue(empty.contains(FIXTURES + "values:0: there are no cases of this kind"), empty);
    assertTrue(empty.contains(FIXTURES + "refuse:0: there are no cases of this kind"), empty);
    assertTrue(
        empty.contains(FIXTURES + "refuse-fingerprint:0: there are no cases of this kind"), empty);
  }

  private static String index(String values, String refusals, String fingerprintRefusals) {
    return "# Fixtures\n\n## Values\n\n| Case | Requirements | What it shows |\n|---|---|---|\n"
        + values
        + "\n## Refusals\n\n| Case | Refused at | Requirements | What it shows |\n|---|---|---|---|\n"
        + refusals
        + "\n## Fingerprint refusals\n\n| Case | Requirements | What it shows |\n|---|---|---|\n"
        + fingerprintRefusals;
  }

  private static String fingerprint(String canonical) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
      return "sha256:" + HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void write(NestedBuild build, String relative, String content) {
    build.write(build.repository().resolve(relative), content);
  }
}
