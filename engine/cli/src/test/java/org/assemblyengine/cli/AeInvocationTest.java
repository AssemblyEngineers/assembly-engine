package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.engine.command.ApplyMode;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;

/// Pins command line parsing and binding.
class AeInvocationTest {
  /// The command a line parses to, checked to be of its kind and in the rendering expected.
  private static <T extends SiteCommand> T parsed(
      Class<T> kind, Rendering rendering, List<String> line) {
    var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(line), line::toString);
    assertEquals(rendering, run.rendering(), line::toString);
    return assertInstanceOf(kind, run.command(), line::toString);
  }

  /// What `ae apply` bound: the plan, `--servers`, `--server` and the mode.
  private static List<Object> bound(ApplyCommand apply) {
    ApplyMode mode = apply.dryRun ? ApplyMode.DRY_RUN : ApplyMode.APPLY;
    return List.of(apply.plan, apply.servers, apply.server, mode);
  }

  /// What `ae rollback` bound: whether `--stage` led, the receipt, `--servers` and `--server`.
  private static List<Object> bound(RollbackCommand rollback) {
    return List.of(rollback.stages, rollback.receipt, rollback.servers, rollback.server);
  }

  /// What `ae plan` bound: `--snapshot`, `--registry` and the stage, empty when none was given.
  private static List<Object> bound(PlanCommand plan) {
    return List.of(plan.snapshot, plan.registry, plan.stage.cells());
  }

  @Test
  void theCommandLineAcceptsJsonOnlyBeforeTheCommandWord() {
    var checking = parsed(FmtCommand.class, Rendering.JSON, List.of("--json", "fmt", "--check"));
    var rewriting = parsed(FmtCommand.class, Rendering.TEXT, List.of("fmt"));

    assertTrue(checking.check);
    assertFalse(rewriting.check);

    var late = assertInstanceOf(Invocation.Usage.class, Invocation.parse(List.of("fmt", "--json")));
    assertEquals(UsageCause.UNKNOWN_OPTION.text(), late.finding().cause().text());
  }

  @Test
  void theFormOfTheEventsIsPerInvocationAndKeepsTheCommandWordVisibleToBatch() {
    for (var args :
        List.of(
            List.of("--json", "--events", "2", "solve", "--assembly", "bay", "--stale"),
            List.of("--events", "2", "--json", "solve", "--assembly", "bay", "--stale"))) {
      var request = new BatchLine.Request("job", java.nio.file.Path.of("site"), args);
      assertEquals("solve", request.command());
      var run = assertInstanceOf(Invocation.Run.class, Invocation.parse(args));
      assertEquals(Rendering.JSON, run.rendering());
      assertEquals(EventForm.SECOND, run.events());
    }
    for (var args : List.of(List.of("--json", "fmt"), List.of("--json", "--events", "1", "fmt"))) {
      var plain = assertInstanceOf(Invocation.Run.class, Invocation.parse(args));
      assertEquals(EventForm.FIRST, plain.events());
    }
  }

  @Test
  void applyTakesAPlanIdOrAPrefixOfOneToSixteenDigitsAfterPDash() {
    for (String named : List.of("p-e", "p-e47", "p-e4747f74a8ae269a")) {
      var digits = new DigestPrefix(named.substring("p-".length()));

      assertEquals(
          List.of(digits, "servers.json", "sandbox", ApplyMode.APPLY),
          bound(parsed(ApplyCommand.class, Rendering.TEXT, applying(named))),
          named);
    }
    for (String named :
        List.of("p-", "e47", "p-E47", "p-e4747f74a8ae269a0", "sha256:e47", "p-sha256:e47")) {
      var usage =
          assertInstanceOf(Invocation.Usage.class, Invocation.parse(applying(named)), named);

      assertEquals(UsageCause.INVALID_VALUE.text(), usage.finding().cause().text(), named);
    }
  }

  private static List<String> applying(String plan) {
    return List.of("apply", plan, "--servers", "servers.json", "--server", "sandbox");
  }

  @Test
  void applyTakesDryRunWithNoValueAnywhereAfterThePlanOrLeavesItOut() {
    var e47 = new DigestPrefix("e47");
    List<Object> dryRun = List.of(e47, "s.json", "a", ApplyMode.DRY_RUN);

    assertEquals(
        dryRun,
        bound(
            parsed(
                ApplyCommand.class,
                Rendering.TEXT,
                List.of("apply", "p-e47", "--dry-run", "--servers", "s.json", "--server", "a"))));
    assertEquals(
        dryRun,
        bound(
            parsed(
                ApplyCommand.class,
                Rendering.TEXT,
                List.of("apply", "p-e47", "--server", "a", "--dry-run", "--servers", "s.json"))));
    assertEquals(
        dryRun,
        bound(
            parsed(
                ApplyCommand.class,
                Rendering.TEXT,
                List.of("apply", "p-e47", "--servers", "s.json", "--server", "a", "--dry-run"))));
    assertEquals(
        List.of(e47, "s.json", "a", ApplyMode.APPLY),
        bound(
            parsed(
                ApplyCommand.class,
                Rendering.JSON,
                List.of("--json", "apply", "p-e47", "--server", "a", "--servers", "s.json"))));
  }

  @Test
  void theValueOfServersOrServerMayStartWithADashUnlessItIsAnotherOption() {
    assertEquals(
        List.of(new DigestPrefix("e47"), "-s.json", "--main", ApplyMode.APPLY),
        bound(
            parsed(
                ApplyCommand.class,
                Rendering.TEXT,
                List.of("apply", "p-e47", "--servers", "-s.json", "--server", "--main"))));
  }

  @Test
  void applyFindsTheCauseOfAUsageErrorAtTheFirstRowOfItsTableThatHolds() {
    // One line for each row of the usage table, in order.
    Map<List<String>, UsageCause> lines =
        Map.ofEntries(
            Map.entry(List.of("apply"), UsageCause.MISSING_OPTION),
            Map.entry(List.of("apply", "--dry-run", "p-e47"), UsageCause.MISSING_OPTION),
            Map.entry(List.of("apply", "--servers", "s.json"), UsageCause.MISSING_OPTION),
            Map.entry(List.of("apply", "--live", "main"), UsageCause.UNKNOWN_OPTION),
            Map.entry(List.of("apply", "e47", "--live", "main"), UsageCause.INVALID_VALUE),
            Map.entry(
                List.of("apply", "p-e47", "--dry-run", "main", "--live", "x"),
                UsageCause.UNEXPECTED_ARGUMENT),
            Map.entry(
                List.of("apply", "p-e47", "--servers", "s.json", "--server", "a", "--live", "m"),
                UsageCause.UNKNOWN_OPTION),
            Map.entry(
                List.of("apply", "p-e47", "--dry-run", "--dry-run", "--servers"),
                UsageCause.UNEXPECTED_ARGUMENT),
            Map.entry(
                List.of("apply", "p-e47", "--server", "a", "--server", "b"),
                UsageCause.UNEXPECTED_ARGUMENT),
            Map.entry(
                List.of("apply", "p-e47", "--dry-run", "--server"), UsageCause.MISSING_OPTION),
            Map.entry(
                List.of("apply", "p-e47", "--dry-run", "--servers", "s.json"),
                UsageCause.MISSING_OPTION));

    lines.forEach((line, cause) -> {
      var usage = assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line::toString);
      assertEquals(cause.text(), usage.finding().cause().text(), line::toString);
    });
  }

  @Test
  void receiptNoteTakesByOnceAndRenderOnceOrMoreInAnyOrder() {
    String plan = "p-e4747f74a8ae269a";
    String iso = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    String top = ".ae-world/plans/" + plan + "/renders/top.after.png";

    var note =
        parsed(
            ReceiptNoteCommand.class,
            Rendering.JSON,
            List.of(
                "--json",
                "receipt",
                "note",
                plan,
                "--render",
                top,
                "--by",
                "maintainer",
                "--render",
                iso));

    assertEquals(
        List.of(plan, "maintainer", List.of(top, iso)), List.of(note.plan, note.by, note.renders));
  }

  @Test
  void receiptNoteCausesFollowTheTablesOfTheContract() {
    // The first table is read from the left, then the second for the whole line.
    String plan = "p-e4747f74a8ae269a";
    String iso = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    Map<UsageCause, List<List<String>>> lines =
        Map.of(
            UsageCause.MISSING_COMMAND,
            List.of(List.of("receipt")),
            UsageCause.UNKNOWN_COMMAND,
            List.of(List.of("receipt", "show", plan)),
            UsageCause.UNKNOWN_OPTION,
            List.of(
                List.of("receipt", "--by"),
                List.of("receipt", "note", "--live"),
                List.of("receipt", "note", plan, "--server", "a")),
            UsageCause.MISSING_OPTION,
            List.of(
                List.of("receipt", "note"),
                List.of("receipt", "note", "--by", "maintainer"),
                List.of("receipt", "note", plan, "--by"),
                List.of("receipt", "note", plan, "--by", "maintainer"),
                List.of("receipt", "note", plan, "--render", iso)),
            UsageCause.INVALID_VALUE,
            List.of(
                List.of("receipt", "note", "p-e47", "--by", "m", "--render", iso),
                List.of("receipt", "note", plan, "--by", "Maintainer", "--render", iso),
                List.of(
                    "receipt",
                    "note",
                    plan,
                    "--by",
                    "m",
                    "--render",
                    ".ae-world/plans/p-0000000000000000/renders/iso.change.png"),
                List.of("receipt", "note", plan, "--by", "m", "--render", "iso.change.png")),
            UsageCause.UNEXPECTED_ARGUMENT,
            List.of(
                List.of("receipt", "note", plan, "m"),
                List.of("receipt", "note", plan, "--by", "a", "--by", "b", "--render", iso),
                List.of("receipt", "note", plan, "--by", "m", "--render", iso, "--render", iso)));
    for (var cause : lines.entrySet()) {
      for (List<String> line : cause.getValue()) {
        var usage =
            assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line.toString());

        assertEquals(cause.getKey().text(), usage.finding().cause().text(), line.toString());
      }
    }
  }

  @Test
  void rollbackTakesAReceiptIdOfRDashAndTwelveDigits() {
    // The options come in either order after the receipt id, and the id is `r-` and 12 decimal
    // digits.
    assertEquals(
        List.of(false, "r-000000000001", "servers.json", "sandbox"),
        bound(
            parsed(
                RollbackCommand.class,
                Rendering.JSON,
                List.of(
                    "--json",
                    "rollback",
                    "r-000000000001",
                    "--server",
                    "sandbox",
                    "--servers",
                    "servers.json"))));
    for (String named : List.of("r-1", "r-0000000000001", "r-00000000000a", "000000000001")) {
      var usage =
          assertInstanceOf(
              Invocation.Usage.class,
              Invocation.parse(
                  List.of("rollback", named, "--servers", "servers.json", "--server", "sandbox")),
              named);

      assertEquals(UsageCause.INVALID_VALUE.text(), usage.finding().cause().text(), named);
    }
  }

  @Test
  void aReceiptIsNamedByItsIdOrByThePathApplyPrints() {
    var form = new Form.ReceiptId();
    for (String folder : List.of("", "receipts/", ".ae-world/history/entries/")) {
      assertEquals(Optional.of("r-000000000001"), form.read(folder + "r-000000000001"), folder);
    }
    for (String named :
        List.of(
            "history/entries/r-000000000001",
            "xae-world/history/entries/r-000000000001",
            ".ae-world/history/entries/r-1",
            ".ae-world/history/entries/r-000000000001/receipt.json")) {
      assertEquals(Optional.empty(), form.read(named), named);
    }
  }

  @Test
  void rollbackStageIsTheFirstArgumentAndTakesNoValue() {
    // `--stage` starts the arguments after `rollback` and takes no value.
    assertEquals(
        List.of(true, "r-000000000001", "servers.json", "sandbox"),
        bound(
            parsed(
                RollbackCommand.class,
                Rendering.TEXT,
                List.of(
                    "rollback",
                    "--stage",
                    "r-000000000001",
                    "--servers",
                    "servers.json",
                    "--server",
                    "sandbox"))));
  }

  @Test
  void rollbackCausesFollowTheTableOfTheContract() {
    // `--live` is not an option of rollback, and the cause is the first row of the table that
    // holds, reading from the left, after a leading `--stage`.
    Map<UsageCause, List<List<String>>> lines =
        Map.of(
            UsageCause.MISSING_OPTION,
            List.of(
                List.of("rollback"),
                List.of("rollback", "--stage"),
                List.of("rollback", "--stage", "--servers", "servers.json"),
                List.of("rollback", "--servers", "servers.json"),
                List.of("rollback", "r-000000000001", "--servers", "servers.json"),
                List.of("rollback", "r-000000000001", "--server", "sandbox", "--servers")),
            UsageCause.UNKNOWN_OPTION,
            List.of(
                List.of("rollback", "--live"),
                List.of("rollback", "--stage", "--stage", "r-000000000001"),
                List.of(
                    "rollback",
                    "r-000000000001",
                    "--stage",
                    "--servers",
                    "servers.json",
                    "--server",
                    "sandbox"),
                List.of(
                    "rollback", "r-000000000001", "--servers", "servers.json", "--live", "live")),
            UsageCause.UNEXPECTED_ARGUMENT,
            List.of(
                List.of("rollback", "r-000000000001", "sandbox"),
                List.of(
                    "rollback",
                    "r-000000000001",
                    "--server",
                    "a",
                    "--server",
                    "b",
                    "--servers",
                    "servers.json")));

    for (Map.Entry<UsageCause, List<List<String>>> expected : lines.entrySet()) {
      for (List<String> line : expected.getValue()) {
        var usage =
            assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line.toString());

        assertEquals(expected.getKey().text(), usage.finding().cause().text(), line.toString());
      }
    }
  }

  @Test
  void indexTakesExactlyVerify() {
    // The cause of each command line `ae index` that is no accepted command.
    parsed(IndexVerifyCommand.class, Rendering.JSON, List.of("--json", "index", "verify"));
    Map<UsageCause, List<List<String>>> lines =
        Map.of(
            UsageCause.MISSING_COMMAND, List.of(List.of("index")),
            UsageCause.UNKNOWN_OPTION, List.of(List.of("index", "--json"), List.of("index", "-v")),
            UsageCause.UNKNOWN_COMMAND,
                List.of(List.of("index", "check"), List.of("index", "Verify")),
            UsageCause.UNEXPECTED_ARGUMENT,
                List.of(List.of("index", "verify", "now"), List.of("index", "verify", "--json")));

    for (Map.Entry<UsageCause, List<List<String>>> expected : lines.entrySet()) {
      for (List<String> line : expected.getValue()) {
        var usage =
            assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line.toString());

        assertEquals(expected.getKey().text(), usage.finding().cause().text(), line.toString());
      }
    }
  }

  @Test
  void indexDiffAndAcceptDriftTakeTheirSnapshotOnceAndReadTheArgumentsFromTheLeft() {
    // Both commands take `--snapshot` exactly once, with a hash value.
    assertEquals(
        new DigestPrefix("3490"),
        parsed(
                IndexDiffCommand.class,
                Rendering.JSON,
                List.of("--json", "index", "diff", "--snapshot", "sha256:3490"))
            .snapshot);
    assertEquals(
        new DigestPrefix("3490"),
        parsed(
                IndexAcceptDriftCommand.class,
                Rendering.TEXT,
                List.of("index", "accept-drift", "--snapshot", "3490"))
            .snapshot);
    Map<UsageCause, List<List<String>>> lines =
        Map.of(
            UsageCause.MISSING_OPTION,
                List.of(List.of("index", "diff"), List.of("index", "accept-drift", "--snapshot")),
            UsageCause.UNEXPECTED_ARGUMENT,
                List.of(
                    List.of("index", "diff", "now"),
                    List.of("index", "diff", "--snapshot", "3490", "--snapshot", "3490")),
            UsageCause.UNKNOWN_OPTION,
                List.of(List.of("index", "diff", "--receipt", "r-000000000001")),
            UsageCause.INVALID_VALUE, List.of(List.of("index", "diff", "--snapshot", "3490ZZ")));

    for (Map.Entry<UsageCause, List<List<String>>> expected : lines.entrySet()) {
      for (List<String> line : expected.getValue()) {
        var usage =
            assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line.toString());

        assertEquals(expected.getKey().text(), usage.finding().cause().text(), line.toString());
      }
    }
  }

  private static List<String> planning(String... more) {
    var arguments =
        new ArrayList<>(
            List.of("plan", "--assembly", "bay", "--snapshot", "bda5", "--registry", "0fd2"));
    arguments.addAll(List.of(more));
    return arguments;
  }

  @Test
  void planTakesStageOnceInAnyPlaceOrLeavesItOut() {
    var snapshot = new DigestPrefix("bda5");
    var registry = new DigestPrefix("0fd2");

    assertEquals(
        List.of(snapshot, registry, OptionalInt.empty()),
        bound(parsed(PlanCommand.class, Rendering.TEXT, planning())));
    assertEquals(
        List.of(snapshot, registry, OptionalInt.of(100)),
        bound(parsed(PlanCommand.class, Rendering.TEXT, planning("--stage", "100"))));
    assertEquals(
        List.of(snapshot, registry, OptionalInt.of(7)),
        bound(
            parsed(
                PlanCommand.class,
                Rendering.JSON,
                List.of(
                    "--json",
                    "plan",
                    "--assembly",
                    "bay",
                    "--stage",
                    "7",
                    "--registry",
                    "0fd2",
                    "--snapshot",
                    "bda5"))));
    assertEquals(
        List.of(snapshot, registry, OptionalInt.of(1)),
        bound(parsed(PlanCommand.class, Rendering.TEXT, planning("--stage", "1"))));
    assertEquals(
        List.of(snapshot, registry, OptionalInt.of(2_000_000)),
        bound(parsed(PlanCommand.class, Rendering.TEXT, planning("--stage", "2000000"))));
  }

  @Test
  void planTakesStageAsAWholeNumberFromOneToTwoMillionInDecimalDigits() {
    // No sign, no leading zero, no digit but 0 to 9, and a transaction holds at most 2,000,000
    // cells.
    for (String cells :
        List.of(
            "0",
            "05",
            "+5",
            "-5",
            "2000001",
            "9999999",
            "99999999999999999999",
            "1.5",
            "1e3",
            "0x10",
            "all",
            "",
            " 5",
            "٣")) {
      var usage =
          assertInstanceOf(
              Invocation.Usage.class, Invocation.parse(planning("--stage", cells)), cells);

      assertEquals(UsageCause.INVALID_VALUE.text(), usage.finding().cause().text(), cells);
    }
  }

  @Test
  void planRefusesStageGivenTwiceOrWithNoValue() {
    assertEquals(
        UsageCause.UNEXPECTED_ARGUMENT.text(),
        assertInstanceOf(
                Invocation.Usage.class, Invocation.parse(planning("--stage", "5", "--stage", "5")))
            .finding()
            .cause()
            .text());
    assertEquals(
        UsageCause.MISSING_OPTION.text(),
        assertInstanceOf(Invocation.Usage.class, Invocation.parse(planning("--stage")))
            .finding()
            .cause()
            .text());
    assertEquals(
        UsageCause.UNKNOWN_OPTION.text(),
        assertInstanceOf(Invocation.Usage.class, Invocation.parse(planning("--staged", "5")))
            .finding()
            .cause()
            .text());
  }

  @Test
  void planTakesTimeLimitAsWholeSecondsMinutesOrHoursFromOneSecondToTwentyFourHours() {
    Map<String, Integer> seconds =
        Map.of(
            "1s", 1,
            "90s", 90,
            "86400s", 86_400,
            "1m", 60,
            "1440m", 86_400,
            "1h", 3_600,
            "24h", 86_400);

    seconds.forEach((duration, expected) ->
        assertEquals(
            Optional.of(Duration.ofSeconds(expected)),
            parsed(PlanCommand.class, Rendering.TEXT, planning("--time-limit", duration))
                .limit
                .duration(),
            duration));
    assertEquals(
        Optional.empty(), parsed(PlanCommand.class, Rendering.TEXT, planning()).limit.duration());
  }

  @Test
  void planRefusesATimeLimitThatIsNotADurationOfTheTable() {
    // No space, sign, fraction, leading zero or digit but 0 to 9; a lowercase unit of s, m or h;
    // and the number held to the range of its unit before it is multiplied, so that no count of
    // minutes or hours wraps in 32 bits to a short limit.
    for (String duration :
        List.of(
            "0s",
            "0m",
            "0h",
            "01s",
            "00s",
            "1.5s",
            "-5s",
            "+5s",
            "١s",
            "1١s",
            "30",
            "s",
            "",
            "1d",
            "500ms",
            "5S",
            "5M",
            "5H",
            "5 s",
            " 5s",
            "5s ",
            "5ss",
            "1e3s",
            "86401s",
            "1441m",
            "25h",
            "1193047h",
            "71582789m",
            "4294968296s",
            "99999999999999999999h")) {
      var usage =
          assertInstanceOf(
              Invocation.Usage.class,
              Invocation.parse(planning("--time-limit", duration)),
              duration);

      assertEquals(UsageCause.INVALID_VALUE.text(), usage.finding().cause().text(), duration);
    }
  }

  @Test
  void planRefusesATimeLimitGivenTwiceOrWithNoValueAndTheFirstCauseWins() {
    assertEquals(
        UsageCause.UNEXPECTED_ARGUMENT.text(),
        assertInstanceOf(
                Invocation.Usage.class,
                Invocation.parse(planning("--time-limit", "1m", "--time-limit", "1m")))
            .finding()
            .cause()
            .text());
    assertEquals(
        UsageCause.UNEXPECTED_ARGUMENT.text(),
        assertInstanceOf(
                Invocation.Usage.class,
                Invocation.parse(planning("--time-limit", "1m", "--time-limit")))
            .finding()
            .cause()
            .text());
    assertEquals(
        UsageCause.MISSING_OPTION.text(),
        assertInstanceOf(Invocation.Usage.class, Invocation.parse(planning("--time-limit")))
            .finding()
            .cause()
            .text());
    // A line that breaks both rules has the cause of the rule about the option's count.
    assertEquals(
        UsageCause.UNEXPECTED_ARGUMENT.text(),
        assertInstanceOf(
                Invocation.Usage.class,
                Invocation.parse(planning("--time-limit", "0s", "--time-limit", "0s")))
            .finding()
            .cause()
            .text());
  }

  @Test
  void aHelpRequestBeatsABadTimeLimitButIsTheValueOfTheOptionRightAfterIt() {
    assertInstanceOf(
        Invocation.Help.class, Invocation.parse(planning("--time-limit", "5x", "--help")));
    assertEquals(
        UsageCause.INVALID_VALUE.text(),
        assertInstanceOf(
                Invocation.Usage.class, Invocation.parse(planning("--time-limit", "--help")))
            .finding()
            .cause()
            .text());
  }

  @Test
  void otherCommandsDoNotTakeTimeLimit() {
    var usage =
        assertInstanceOf(
            Invocation.Usage.class,
            Invocation.parse(
                List.of(
                    "apply", "p-e47", "--servers", "s", "--server", "a", "--time-limit", "5s")));

    assertEquals(UsageCause.UNKNOWN_OPTION.text(), usage.finding().cause().text());
  }

  @Test
  void otherCommandsDoNotTakeStage() {
    var usage =
        assertInstanceOf(
            Invocation.Usage.class,
            Invocation.parse(
                List.of("apply", "p-e47", "--servers", "s", "--server", "a", "--stage", "5")));

    assertEquals(UsageCause.UNKNOWN_OPTION.text(), usage.finding().cause().text());
  }

  @Test
  void checkTwiceIsAnUnexpectedArgument() {
    var usage =
        assertInstanceOf(
            Invocation.Usage.class, Invocation.parse(List.of("fmt", "--check", "--check")));

    assertEquals(UsageCause.UNEXPECTED_ARGUMENT.text(), usage.finding().cause().text());
  }

  @Test
  void fmtTakesItsFilesBeforeAndAfterItsFlag() {
    var command =
        parsed(FmtCommand.class, Rendering.TEXT, List.of("fmt", "a.ae", "--check", "b.aekit"));

    assertEquals(List.of("a.ae", "b.aekit"), command.files);
    assertTrue(command.check);
  }

  @Test
  void aDashWordAmongTheFilesOfFmtIsAnUnknownOption() {
    assertEquals(UsageCause.UNKNOWN_OPTION, causeOf(List.of("fmt", "a.ae", "--frob", "b.ae")));
  }

  /// What `ae assets build` bound: the game, the client, `--out`, the folder of mods when given and
  /// the packs in the order of the line.
  private static List<Object> bound(AssetsBuildCommand build) {
    return List.of(build.game, build.client, build.out, build.mods.folder(), build.packs);
  }

  private static UsageCause causeOf(List<String> line) {
    var usage = assertInstanceOf(Invocation.Usage.class, Invocation.parse(line), line::toString);
    return UsageCause.valueOf(usage.finding().cause().name());
  }

  @Test
  void assetsBuildBindsItsOptionsInAnyOrderAndTakesPacksInTheOrderOfTheLine() {
    var build =
        parsed(
            AssetsBuildCommand.class,
            Rendering.JSON,
            List.of(
                "--json",
                "assets",
                "build",
                "--pack",
                "b.zip",
                "--out",
                "o.zip",
                "--mods",
                "mods",
                "--client",
                "c.jar",
                "--pack",
                "a.zip",
                "--game",
                "1.20.1"));
    var plain =
        parsed(
            AssetsBuildCommand.class,
            Rendering.TEXT,
            List.of("assets", "build", "--game", "1.20.1", "--client", "c.jar", "--out", "o"));

    assertEquals(
        List.of("1.20.1", "c.jar", "o.zip", Optional.of("mods"), List.of("b.zip", "a.zip")),
        bound(build));
    assertEquals(List.of("1.20.1", "c.jar", "o", Optional.empty(), List.of()), bound(plain));
  }

  @Test
  void assetsBuildReadsTheValueOfAnOptionWhereItIsGiven() {
    // The leftmost problem decides: a value outside its form before an option the command lacks
    // is the value's cause, and the other way round is the option's.
    assertEquals(
        UsageCause.INVALID_VALUE, causeOf(List.of("assets", "build", "--game", "a/b", "--bogus")));
    assertEquals(
        UsageCause.UNKNOWN_OPTION, causeOf(List.of("assets", "build", "--bogus", "--game", "a/b")));
    // A second option is told before its value is read, and a value that is not there before its
    // form.
    assertEquals(
        UsageCause.UNEXPECTED_ARGUMENT,
        causeOf(List.of("assets", "build", "--game", "1.20.1", "--game", "a/b")));
    assertEquals(UsageCause.MISSING_OPTION, causeOf(List.of("assets", "build", "--game")));
    // Every value is read, the empty one of a path included, a pack among them.
    assertEquals(
        UsageCause.INVALID_VALUE, causeOf(List.of("assets", "build", "--client", "", "--bogus")));
    assertEquals(
        UsageCause.INVALID_VALUE,
        causeOf(List.of("assets", "build", "--pack", "a.zip", "--pack", "", "--bogus")));
    assertEquals(
        UsageCause.INVALID_VALUE, causeOf(List.of("assets", "build", "--mods", "", "--bogus")));
  }

  @Test
  void otherCommandsReadTheValueOfAnOptionAtTheEndOfTheLine() {
    // The value is outside its form, and the option after it is unknown: the unknown option is
    // found first, as the row about it stands above the values.
    assertEquals(
        UsageCause.UNKNOWN_OPTION,
        causeOf(List.of("check", "r-000000000001", "--snapshot", "zz", "--bogus")));
  }
}
