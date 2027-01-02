package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;
import picocli.CommandLine;
import picocli.CommandLine.Help;
import picocli.CommandLine.Help.Ansi;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.Model.PositionalParamSpec;

/// Pins the picocli commands of `ae`: each command has generated help that describes it and its
/// options and writes its line in the order the contracts give, prints it for `--help` without
/// `--json`, plain and the same under any locale; and each command refuses a line its contract
/// refuses with exit status 2, nothing on standard output and one finding line on standard error,
/// whatever picocli would make of the line itself.
@Isolated
class CommandsTest {
  @TempDir Path site;

  /// Every command of `ae`, the root first, each before the commands it groups.
  private static List<CommandLine> commands() {
    var all = new ArrayList<CommandLine>();
    var waiting = new ArrayList<>(List.of(new Ae().commandLine()));
    while (!waiting.isEmpty()) {
      CommandLine next = waiting.removeFirst();
      all.add(next);
      waiting.addAll(next.getSubcommands().values());
    }
    return all;
  }

  /// The plain help of a command as `ae` prints it. Picocli's own text ends lines as the system
  /// does.
  static String help(CommandLine command) {
    return command.getUsageMessage(Ansi.OFF).replace(System.lineSeparator(), "\n");
  }

  @Test
  void everyCommandHasHelpThatNamesItsOptions() throws IOException {
    for (CommandLine command : commands()) {
      String help = help(command);
      String name = command.getCommandSpec().qualifiedName();

      assertTrue(help.startsWith("Usage: " + name), help);
      // Solve's specified synopsis is longer than the usual help width.
      var lines = help.lines();
      if (command.getCommand() instanceof SolveCommand) {
        assertEquals(
            Files.readString(
                Path.of(System.getProperty("assembly.fixtureRoot"), "solve", "help.txt")),
            help);
        lines = lines.skip(1);
      }
      lines.forEach(line -> assertTrue(line.length() <= 80, name + ": " + line));
      assertFalse(command.getCommandSpec().usageMessage().description().length == 0, name);
      for (OptionSpec option : command.getCommandSpec().options()) {
        assertTrue(help.contains(option.longestName()), name + " " + option.longestName());
        assertFalse(option.description().length == 0, name + " " + option.longestName());
      }
    }
  }

  @Test
  void theHelpOfACommandThatStartsWithAServerSaysHowToSetOneUp() {
    var found = new ArrayList<String>();
    for (CommandLine command : commands()) {
      if (help(command).contains("\n" + ServerSetup.guide() + "\n")) {
        found.add(command.getCommandSpec().qualifiedName());
      }
    }

    assertEquals(
        Set.of("ae apply", "ae fetch", "ae fetch registry", "ae fetch snapshot", "ae info"),
        Set.copyOf(found));
  }

  @Test
  void everyOptionBoundToAMethodSetsItsOrder() {
    // The JVM does not list a class's methods in the order they are declared, and picocli lists
    // options bound to methods in the order it finds them, so without an explicit `order` the help
    // differs from one process to the next. No comparison inside one JVM can see that, so the
    // model is checked instead.
    for (CommandLine command : commands()) {
      CommandSpec spec = command.getCommandSpec();
      for (OptionSpec option : spec.options()) {
        if (option.userObject() instanceof Method) {
          assertTrue(
              option.order() >= 0,
              spec.qualifiedName() + " " + option.longestName() + " is bound to a method");
        }
      }
    }
  }

  @Test
  void theSynopsisWritesTheIdFirstAndNamesEveryOption() {
    // The id comes before any option, where picocli would write it last. Component add has a
    // second form with repeatable file options and no positional ids.
    for (CommandLine command : commands()) {
      CommandSpec spec = command.getCommandSpec();
      // Plain whatever terminal the tests run in.
      String synopsis =
          command.getHelpFactory().create(spec, Help.defaultColorScheme(Ansi.OFF)).synopsis(0);

      for (PositionalParamSpec id : spec.positionalParameters()) {
        if (command.getCommand() instanceof ComponentAddCommand) {
          assertEquals(
              "ae component add <id> [<id> ...] --distribution <file> [--version <version>] "
                  + "[--replace] [--help] ae component add --file <jar> [--file <jar> ...] "
                  + "[--replace] [--help]",
              synopsis.strip().replaceAll("\\s+", " "));
          continue;
        }
        if (command.getCommand() instanceof ComponentRemoveCommand) {
          assertEquals("ae component remove <id> [<id> ...] [--help]", synopsis.strip());
          continue;
        }
        if (id.isMultiValue()) {
          assertTrue(synopsis.strip().endsWith(" [" + id.paramLabel() + "...]"), synopsis);
          continue;
        }
        String start = spec.qualifiedName() + " " + id.paramLabel();
        String stageFirst = spec.qualifiedName() + " [--stage] " + id.paramLabel();
        assertTrue(synopsis.startsWith(start) || synopsis.startsWith(stageFirst), synopsis);
      }
      for (OptionSpec option : spec.options()) {
        // The whole name, so that `--servers` does not stand for `--server`.
        var named = Pattern.compile(Pattern.quote(option.longestName()) + "(?![a-z-])");
        assertTrue(named.matcher(synopsis).find(), option.longestName() + " in " + synopsis);
      }
    }
  }

  @Test
  void theHelpOfCheckIsItsLineInContractOrderAndItsOptions() {
    CommandLine check = new Ae().commandLine().getSubcommands().get("check");

    assertEquals(
        """
        Usage: ae check <receipt> --snapshot <hash> [--help]
        Answers whether the build an apply receipt applied landed, against a snapshot
        fetched after the apply.
              <receipt>           The apply receipt: r- and 12 digits, or the path ae
                                    apply prints.
              --snapshot <hash>   The stored snapshot read after the apply: its digest
                                    or a prefix of it.
              --help              Print this help, and run nothing. Not with --json.

        Example:
          ae check r-000000000001 --snapshot 7d01c2aa

        Then plan the next change with that snapshot:
          ae plan --assembly bay --snapshot 7d01c2aa --registry 91cc04d7
        """,
        help(check));
  }

  @Test
  void eachCommandRefusesALineItsContractRefusesWithOneFindingLine() {
    String plan = "p-e4747f74a8ae269a";
    String iso = ".ae-world/plans/" + plan + "/renders/iso.change.png";
    var lines = new LinkedHashMap<List<String>, UsageCause>();
    lines.put(List.of("fmt", "--frob"), UsageCause.UNKNOWN_OPTION);
    lines.put(List.of("fetch"), UsageCause.MISSING_COMMAND);
    lines.put(List.of("fetch", "registry", "--servers"), UsageCause.MISSING_OPTION);
    lines.put(
        List.of(
            "fetch",
            "snapshot",
            "--servers",
            "s.json",
            "--server",
            "a",
            "--dimension",
            "d",
            "--cx",
            "x",
            "--cz",
            "0",
            "--count-x",
            "1",
            "--count-z",
            "1"),
        UsageCause.INVALID_VALUE);
    lines.put(List.of("update", "now"), UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("--json", "update"), UsageCause.UNKNOWN_OPTION);
    lines.put(List.of("prune"), UsageCause.MISSING_COMMAND);
    lines.put(List.of("prune", "frob"), UsageCause.UNKNOWN_COMMAND);
    lines.put(List.of("prune", "snapshots", "all"), UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("prune", "snapshots", "--frob"), UsageCause.UNKNOWN_OPTION);
    lines.put(List.of("prune", "snapshots", "--keep"), UsageCause.MISSING_OPTION);
    lines.put(List.of("prune", "snapshots", "--keep", "zz"), UsageCause.INVALID_VALUE);
    lines.put(
        List.of("prune", "snapshots", "--dry-run", "--dry-run"), UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(
        List.of("prune", "snapshots", "--abandon-fetches", "--abandon-fetches"),
        UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("apply", "p-e47", "--live", "x"), UsageCause.UNKNOWN_OPTION);
    lines.put(List.of("rollback", "r-000000000001", "--stage"), UsageCause.UNKNOWN_OPTION);
    lines.put(
        List.of("check", "r-000000000001", "--snapshot", "1", "--snapshot", "2"),
        UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(
        List.of("render", plan, "--assets", "a.zip", "--view", "Top", "--image", "change"),
        UsageCause.INVALID_VALUE);
    lines.put(List.of("receipt"), UsageCause.MISSING_COMMAND);
    lines.put(List.of("receipt", "note", plan, "--by", "m"), UsageCause.MISSING_OPTION);
    lines.put(
        List.of("receipt", "note", plan, "--by", "m", "--render", iso, "--render", iso),
        UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("explain"), UsageCause.MISSING_OPTION);
    lines.put(List.of("explain", "ae8002"), UsageCause.INVALID_VALUE);
    lines.put(List.of("explain", "AE8002", "AE8003"), UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("index"), UsageCause.MISSING_COMMAND);
    lines.put(List.of("index", "verify", "now"), UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("index", "diff", "--snapshot"), UsageCause.MISSING_OPTION);
    lines.put(List.of("index", "accept-drift", "--snapshot", "zz"), UsageCause.INVALID_VALUE);
    lines.put(List.of("info", "--servers", "s.json"), UsageCause.MISSING_OPTION);
    lines.put(
        List.of("info", "--servers", "s.json", "--server", "a", "x"),
        UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(
        List.of("info", "--servers", "s.json", "--servers", "t.json"),
        UsageCause.UNEXPECTED_ARGUMENT);
    lines.put(List.of("info", "--frob"), UsageCause.UNKNOWN_OPTION);
    lines.put(queryLine("a04f", "0,0,0", "1,1,1", "--frob"), UsageCause.UNKNOWN_OPTION);
    lines.put(queryLine("zz", "0,0,0", "1,1,1"), UsageCause.INVALID_VALUE);
    lines.put(queryLine("a04f", "0,0", "1,1,1"), UsageCause.INVALID_VALUE);
    lines.put(queryLine("a04f", "0,0,0", "+1,1,1"), UsageCause.INVALID_VALUE);
    lines.put(queryLine("a04f", "0,0,0", "2147483648,1,1"), UsageCause.INVALID_VALUE);
    // The corners are read before they are compared, and each axis is compared on its own.
    lines.put(queryLine("a04f", "1,0,0", "0,5,5"), UsageCause.INVALID_VALUE);
    lines.put(queryLine("a04f", "0,1,0", "5,0,5"), UsageCause.INVALID_VALUE);
    lines.put(queryLine("a04f", "0,0,1", "5,5,0"), UsageCause.INVALID_VALUE);
    lines.put(List.of("query", "--snapshot", "a04f", "--min", "0,0,0"), UsageCause.MISSING_OPTION);

    for (Map.Entry<List<String>, UsageCause> line : lines.entrySet()) {
      assertRefused(line.getKey(), line.getValue());
    }
  }

  @Test
  void requiresAnAssemblyAndValidStoredSelectorsForPlanning() {
    assertRefused(
        List.of("plan", "--assembly", "bay", "--snapshot", "zz", "--registry", "0fd2"),
        UsageCause.INVALID_VALUE);
    assertRefused(
        List.of("plan", "--snapshot", "1a", "--registry", "0fd2"), UsageCause.MISSING_OPTION);
  }

  @Test
  void aLinePicocliWouldReadOtherwiseIsRefusedAsTheContractsGive() throws IOException {
    // Picocli on its own would take an option before the id, `--name=value`, a file of arguments
    // after `@` and help options; the contracts take none of them.
    assertRefused(
        List.of("check", "--snapshot", "3490", "r-000000000001"), UsageCause.MISSING_OPTION);
    assertRefused(
        List.of("apply", "p-e47", "--servers=s.json", "--server", "a"), UsageCause.UNKNOWN_OPTION);
    // The file exists and holds a plan id, so a line that expanded it would apply that plan.
    Path arguments = Files.writeString(site.resolve("arguments"), "p-e47\n");
    assertRefused(List.of("apply", "@" + arguments.toAbsolutePath()), UsageCause.INVALID_VALUE);
    assertRefused(List.of("--json", "--json", "fmt"), UsageCause.UNKNOWN_OPTION);
  }

  @Test
  void everyCommandPrintsItsHelpForHelpAfterItsWordsAndRunsNothing() {
    // The help of the command the words reached, on standard output only.
    CommandLine root = new Ae().commandLine();
    for (CommandLine command : commands()) {
      List<String> line = new ArrayList<>(words(command));
      line.add(Ae.HELP);

      Printed printed = run(line);

      String expected = help(command);
      assertEquals(0, printed.status(), line::toString);
      assertEquals(expected, printed.out(), line::toString);
      assertEquals("", printed.err(), line::toString);
      assertTrue(expected.startsWith("Usage: " + command.getCommandSpec().qualifiedName()));
    }
    assertEquals(help(root), run(List.of("--help")).out());
  }

  @Test
  void helpWinsOverAnyUsageErrorButNotOverJsonOrAnOptionsValue() {
    // Help takes precedence over the usage rules, and `--json` lines stay JSON only.
    String checkHelp = help(new Ae().commandLine().getSubcommands().get("check"));

    assertEquals(checkHelp, run(List.of("check", "--help")).out());
    assertEquals(checkHelp, run(List.of("check", "--snapshot", "--live", "--help")).out());
    assertEquals(checkHelp, run(List.of("check", "zz", "--frob", "--help", "x")).out());
    assertEquals(0, run(List.of("rollback", "--stage", "--help")).status());
    assertEquals(0, run(List.of("--help", "--json")).status());

    assertRefused(List.of("--json", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "apply", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "index", "verify", "--help"), UsageCause.UNEXPECTED_ARGUMENT);
    // A command that groups others is a command like the rest under `--json`.
    assertRefused(List.of("--json", "fetch", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "prune", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "prune", "snapshots", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "index", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "receipt", "--help"), UsageCause.UNKNOWN_OPTION);
    assertRefused(
        List.of("check", "r-000000000001", "--snapshot", "--help"), UsageCause.INVALID_VALUE);
    assertRefused(List.of("frobnicate", "--help"), UsageCause.UNKNOWN_COMMAND);
    assertRefused(List.of("--json", "-h"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("--json", "help"), UsageCause.UNKNOWN_COMMAND);
    assertRefused(List.of("--json", "index", "-h"), UsageCause.UNKNOWN_OPTION);
    assertEquals(run(List.of("--help")), run(List.of("-h")));
    assertEquals(run(List.of("--help")), run(List.of("help")));
    assertEquals(run(List.of("index", "--help")), run(List.of("index", "-h")));
  }

  @Test
  void theVersionIsPrintedWhereTheCommandWordIsDueAndNowhereElse() {
    Printed printed = run(List.of("--version"));

    assertEquals(0, printed.status());
    assertTrue(printed.out().matches("ae \\d+\\.\\d+\\.\\d+\n"), printed.out());
    assertEquals("", printed.err());
    assertEquals(printed, run(List.of("--version", "--frob")));
    assertEquals(printed, run(List.of("--version", "--help")));

    assertRefused(List.of("--json", "--version"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("fmt", "--version"), UsageCause.UNKNOWN_OPTION);
    assertRefused(List.of("fetch", "--version"), UsageCause.UNKNOWN_OPTION);
  }

  @Test
  void styledHelpIsThePlainHelpWithColorEscapesAdded() {
    // Color only adds escapes, so the plain form the fixtures pin is the same text.
    var escape = Pattern.compile("\u001b\\[[0-9;]*m");
    for (CommandLine command : commands()) {
      var help = new Invocation.Help(command);

      String styled = help.text(Ansi.ON);

      assertTrue(styled.contains("\u001b["), command.getCommandName());
      assertEquals(help.text(Ansi.OFF), escape.matcher(styled).replaceAll(""));
    }
  }

  @Test
  void plainHelpIsTheSameBytesUnderAnyDefaultLocale() {
    // Locales that change digits, case and separators where Java formats by default.
    // Turkish and Azerbaijani upper-case `i` to U+0130, which would order an option list sorted by
    // upper-cased name (`--image` after `--view`) differently.
    Locale before = Locale.getDefault();
    var plain = new LinkedHashMap<List<String>, String>();
    for (CommandLine command : commands()) {
      List<String> line = new ArrayList<>(words(command));
      line.add(Ae.HELP);
      plain.put(line, run(line).out());
    }
    try {
      for (String tag : List.of("tr-TR", "az-AZ", "ar-EG", "de-DE", "hi-IN", "th-TH", "lt-LT")) {
        Locale.setDefault(Locale.forLanguageTag(tag));

        for (Map.Entry<List<String>, String> help : plain.entrySet()) {
          assertEquals(help.getValue(), run(help.getKey()).out(), tag + " " + help.getKey());
        }
      }
    } finally {
      Locale.setDefault(before);
    }
  }

  @Test
  void picocliUsageWidthChangesNoHelpAndIsPutBack() throws IOException {
    // Picocli lets this system property win over the width a command sets, and `AUTO`
    // asks the terminal; neither reaches help, and the property is as it was afterward.
    String root =
        Files.readString(
            Path.of(System.getProperty("assembly.fixtureRoot"), "fmt", "help-root", "stdout.txt"),
            StandardCharsets.UTF_8);
    String check = run(List.of("check", "--help")).out();
    String before = System.getProperty(Invocation.USAGE_WIDTH);
    try {
      for (String width : List.of("40", "200", "AUTO")) {
        System.setProperty(Invocation.USAGE_WIDTH, width);

        assertEquals(root, run(List.of("--help")).out(), width);
        assertEquals(check, run(List.of("check", "--help")).out(), width);
        assertEquals(width, System.getProperty(Invocation.USAGE_WIDTH));
      }
    } finally {
      if (before == null) {
        System.clearProperty(Invocation.USAGE_WIDTH);
      } else {
        System.setProperty(Invocation.USAGE_WIDTH, before);
      }
    }
  }

  // The words after `ae` that lead to a command.
  private static List<String> words(CommandLine command) {
    var words = new ArrayList<String>();
    for (CommandLine at = command; at.getParent() != null; at = at.getParent()) {
      words.addFirst(at.getCommandName());
    }
    return words;
  }

  /// What a run of `ae` returned and wrote.
  private record Printed(int status, String out, String err) {}

  private Printed run(List<String> line) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            line,
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Printed(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  @Test
  void theArgumentAfterAnOptionIsItsValueUnlessItIsAnotherOption() {
    // Arguments picocli treats specially, and a dash word that is no option of the command.
    for (String value : List.of("--", "--dry-runs", "@servers", "-x", "fmt")) {
      var run =
          (Invocation.Run)
              Invocation.parse(List.of("apply", "p-e47", "--servers", "s.json", "--server", value));

      assertEquals(value, ((ApplyCommand) run.command()).server, value);
    }
  }

  @Test
  void aQueryLineWithEqualCornersOrALowCornerBelowTheHighIsRead() {
    for (List<String> line :
        List.of(
            queryLine("a04f", "0,0,0", "0,0,0"), queryLine("sha256:a04f", "-5,-5,-5", "5,5,5"))) {
      var run = (Invocation.Run) Invocation.parse(line);

      assertTrue(run.command() instanceof QueryCommand, line::toString);
    }
  }

  private static List<String> queryLine(String snapshot, String min, String max, String... more) {
    var line =
        new ArrayList<>(List.of("query", "--snapshot", snapshot, "--min", min, "--max", max));
    line.addAll(List.of(more));
    return line;
  }

  private void assertRefused(List<String> line, UsageCause cause) {
    // The line `--json` prints is the one that states the cause.
    var json = new ArrayList<>(line);
    if (!line.getFirst().equals("--json")) {
      Printed plain = run(line);
      assertEquals(ExitCode.USAGE.status(), plain.status(), line::toString);
      assertTrue(plain.err().startsWith("error[AE1003]: "), plain::err);
      json.addFirst("--json");
    }
    Printed printed = run(json);

    String said = "AE1003 " + cause.text() + ": The command line is not accepted: " + cause.text();
    // A line that leaves something out is also told what to add, which differs between lines.
    String added = cause == UsageCause.MISSING_OPTION ? ": (add|put) .+" : "";
    assertEquals(ExitCode.USAGE.status(), printed.status(), line::toString);
    assertEquals("", printed.out(), line::toString);
    assertTrue(
        printed.err().matches(Pattern.quote(said) + added + "\\.\n"),
        () -> line + " printed " + printed.err());
  }
}
