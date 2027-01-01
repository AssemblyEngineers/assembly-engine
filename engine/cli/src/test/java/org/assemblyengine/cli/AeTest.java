package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Pins the exit status of each way a command ends, the command line that selects them, the
/// canonical JSON of an event, and the finding and fault lines.
class AeTest {
  @TempDir Path site;

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  private Result run(Path directory, String... arguments) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();

    int status =
        Ae.run(
            List.of(arguments),
            directory,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));

    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void explainsWorldHeaderErrorsWithoutOpeningAWorld() {
    var result = run(site, "explain", "AE2007");
    assertEquals(0, result.status(), result.err());
    assertTrue(result.out().contains("world.ae"), result.out());
    assertTrue(result.out().contains("assembly.ae"), result.out());
    assertTrue(result.out().contains("format = 2"), result.out());
  }

  @Test
  void aSiteDirectoryThatIsMissingFailsWithExitFourAndTheDirectoryAsPath() {
    Result result = run(site.resolve("gone"), "fmt");

    assertEquals(ExitCode.IO.status(), result.status());
    assertEquals("", result.out());
    assertEquals("io failure .: opening the world failed: NoSuchFileException\n", result.err());
  }

  @Test
  void aFailureIsTheLastEventOfAJsonStream() {
    Result result = run(site.resolve("gone"), "--json", "fmt");

    assertEquals(4, result.status());
    assertEquals(
        """
        {"command":"fmt","event":"started","mode":"rewrite"}
        {"event":"failed","fault":{"kind":"io","message":"opening the world failed: NoSuchFileException","path":"."}}
        """,
        result.out());
    assertEquals("", result.err());
  }

  @Test
  void theStatusOfEachWayACommandEndsIsFixed() {
    assertEquals(0, ExitCode.FINISHED.status());
    assertEquals(1, ExitCode.REFUSED.status());
    assertEquals(2, ExitCode.USAGE.status());
    assertEquals(3, ExitCode.ENGINE_FAULT.status());
    assertEquals(4, ExitCode.IO.status());
  }

  @Test
  void anEngineFaultIsReportedWithItsInvariantAndExitsThree() {
    Event.Fault fault = Faults.of(new EngineFault("some-invariant", "it broke"));

    assertEquals(ExitCode.ENGINE_FAULT, fault.exitCode());
    assertEquals("engine fault some-invariant: it broke", Lines.fault(fault));
  }

  @Test
  void anyOtherThrowableIsAnEngineFaultNamedByItsClass() {
    Event.Fault fault = Faults.of(new IllegalStateException());

    assertEquals(ExitCode.ENGINE_FAULT, fault.exitCode());
    assertEquals("engine fault IllegalStateException: ", Lines.fault(fault));
  }

  @Test
  void anOriginalSiteNeedsConversionBeforeAnAssemblyCanBeSelected() throws java.io.IOException {
    Files.writeString(
        site.resolve("site.ae"),
        "site hall { language = 1 dimension = \"minecraft:overworld\" "
            + "bounds = { min = [0,0,0] max = [1,1,1] } }");
    Path nested = Files.createDirectory(site.resolve("designs"));
    String guidance =
        "This folder is a site from ae 0.5. This version works with worlds. "
            + "Run ae world convert --assembly <name> --preview to see what would change; "
            + "<name> is a name you choose for the design.";
    Result text = new Result(1, "", "site.ae " + guidance + "\n");
    Result json =
        new Result(
            1,
            "{\"event\":\"failed\",\"fault\":{\"kind\":\"io\",\"message\":\""
                + guidance
                + "\",\"path\":\"site.ae\"}}\n",
            "");
    assertEquals(text, run(nested, "plan", "--registry", "ab", "--snapshot", "cd"));
    assertEquals(json, run(nested, "--json", "plan", "--registry", "ab", "--snapshot", "cd"));
    assertEquals(text, run(nested, "solve", "--stale"));
    assertEquals(json, run(nested, "--json", "solve", "--stale"));
    assertEquals(
        text, run(nested, "solve", "pulse", "--component", "fixture.parts", "--solver", "sample"));
    assertEquals(
        json,
        run(
            nested,
            "--json",
            "solve",
            "pulse",
            "--component",
            "fixture.parts",
            "--solver",
            "sample"));
    assertEquals(
        2, run(site, "solve", "pulse", "--component", "bad-id", "--solver", "sample").status());
    assertEquals(2, run(site, "solve", "--stale", "--snapshot").status());
    assertEquals(2, run(site, "plan", "--unknown").status());
    assertEquals(2, run(site, "world", "convert", "--preview").status());
    assertEquals(0, run(site, "plan", "--help").status());
    assertTrue(Files.notExists(site.resolve(".ae-world")));
  }

  @Test
  void aWorldStillRequiresAnAssemblyForPlanAndUnscopedSolves() throws java.io.IOException {
    PlanHashTest.emptyWorld(site);
    Result missing =
        new Result(
            2,
            "",
            "AE1003 missing_option: The command line is not accepted: missing_option: "
                + "add --assembly <name>.\n");
    assertRefused(missing, "plan", "--registry", "ab", "--snapshot", "cd");
    assertRefused(missing, "solve", "--stale");
    Result invalid =
        new Result(
            2, "", "AE1003 invalid_value: The command line is not accepted: invalid_value.\n");
    assertRefused(invalid, "solve", "pulse", "--component", "fixture.parts", "--solver", "sample");
  }

  // The line `--json` prints states the cause; without it the refusal is written for a person.
  private void assertRefused(Result canonical, String... arguments) {
    var json = new ArrayList<>(List.of(arguments));
    json.addFirst("--json");
    assertEquals(canonical, run(site, json.toArray(String[]::new)));
    Result plain = run(site, arguments);
    assertEquals(canonical.status(), plain.status());
    assertEquals("", plain.out());
    assertTrue(plain.err().startsWith("error[AE1003]: "), plain.err());
  }

  @Test
  void aUsageErrorOfIndexEmitsNoEventAndOneFindingLine() {
    Result result = run(site, "--json", "index");

    assertEquals(ExitCode.USAGE.status(), result.status());
    assertEquals("", result.out());
    assertTrue(result.err().startsWith("AE1003 missing_command"), result.err());
    assertEquals(1, result.err().lines().count());
  }

  @Test
  void verifyingASiteWithNoIndexFinishesWithNoFilesNoRecordsAndANullReceipt()
      throws java.io.IOException {
    PlanHashTest.oneBoxWorld(site);
    Result json = run(site, "--json", "index", "verify");

    assertEquals(ExitCode.FINISHED.status(), json.status());
    assertEquals(
        """
        {"command":"index verify","event":"started"}
        {"event":"finished","files":0,"receipt":null,"records":0}
        """,
        json.out());
    assertEquals("", json.err());
  }

  @Test
  void verifyingInTextPrintsTheCountsOnOneLine() throws java.io.IOException {
    PlanHashTest.oneBoxWorld(site);
    Result text = run(site, "index", "verify");

    assertEquals(ExitCode.FINISHED.status(), text.status());
    assertEquals("verified: 0 records in 0 files\n", text.out());
    assertEquals("", text.err());
  }

  @Test
  void aJsonEventLineEscapesAStringByTheTableOfTheContractAndEndsWithALineFeed() {
    var bytes = new ByteArrayOutputStream();
    var out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
    var sink = new EventSink(Rendering.JSON, InputStream.nullInputStream(), out, out);

    sink.emit(new Event.Stored("q\"\\\b\t\n\f\r\u001f\u007f/é😀"));

    assertEquals(
        "{\"event\":\"finished\",\"path\":\"q\\\"\\\\\\b\\t\\n\\f\\r\\u001f\u007f/é😀\"}\n",
        bytes.toString(StandardCharsets.UTF_8));
  }

  @Test
  void aFindingLineWritesAControlCharacterOfAFileNameAsAnEscape() {
    var named =
        new Finding.Named(
            Code.APPLY_RECEIPTS,
            Cause.WRONG_FILES,
            new Place.WholeFile("receipts/a\tb"),
            "receipts/a\nb\r\u001b[31m\u009b is not a receipt directory");

    assertEquals(
        "AE6008 wrong_files at receipts/a\\tb: The receipt store is invalid:"
            + " receipts/a\\nb\\r\\u001b[31m\\u009b is not a receipt directory (wrong_files).",
        Lines.finding(named));
  }

  @Test
  void aFindingLineWritesAControlCharacterOfAPositionPathAsAnEscape() {
    var at =
        new Finding.Plain(
            Code.SYNTAX, Cause.UNEXPECTED_END, new Place.Position("a\nb\u001b.ae", 3, 1));

    assertEquals(
        "AE1001 unexpected_end at a\\nb\\u001b.ae:3:1: The file cannot be read as the .ae language: unexpected_end.",
        Lines.finding(at));
  }

  @Test
  void aFaultLineWritesAControlCharacterOfAPathAndAMessageAsAnEscape() {
    assertEquals(
        "io failure a\\tb\\u001b.ae: cannot read\\nthe file",
        Lines.fault(new Event.Fault.Io("a\tb\u001b.ae", "cannot read\nthe file")));
    assertEquals(
        "engine fault invariant: broke\\r\\u009b",
        Lines.fault(new Event.Fault.Engine("invariant", "broke\r\u009b")));
  }

  @Test
  void aFindingLineHasTheCodeTheKindAndThePlace() {
    var at = new Finding.Plain(Code.SYNTAX, Cause.UNEXPECTED_END, new Place.Position("a.ae", 3, 1));
    var none = UsageCause.MISSING_COMMAND.finding();

    assertEquals(
        "AE1001 unexpected_end at a.ae:3:1: The file cannot be read as the .ae language: unexpected_end.",
        Lines.finding(at));
    assertEquals(
        "AE1003 missing_command: The command line is not accepted: missing_command.",
        Lines.finding(none));
  }
}
