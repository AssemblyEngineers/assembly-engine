package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;
import picocli.CommandLine.Model.ArgSpec;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Model.OptionSpec;

/// Pins what a person reads when a command line is refused and how help is asked for. The tests
/// that cover every command or every value form find them in the command model and in [Form].
class RefusalTest {
  private static final String PLAN = "p-0123456789abcdef";
  private static final String RECEIPT = "r-000000000001";

  private static final String ADD_BY_ID =
      "Usage: ae component add <id> [<id> ...] --distribution <file> [--version <version>]"
          + " [--replace] [--help]";
  private static final String ADD_BY_FILE =
      "Usage: ae component add --file <jar> [--file <jar> ...] [--replace] [--help]";

  @TempDir Path site;

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  /// A command, by the words that name it.
  record Named(List<String> words, CommandLine command) {}

  private Result run(List<String> line) {
    var out = new ByteArrayOutputStream();
    var err = new ByteArrayOutputStream();
    int status =
        Ae.run(
            line,
            site,
            new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
    return new Result(
        status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
  }

  private static List<String> before(String flag, List<String> line) {
    var longer = new ArrayList<>(line);
    longer.addFirst(flag);
    return longer;
  }

  private static List<String> words(String line) {
    return Arrays.asList(line.split(" "));
  }

  // The heading and help in full, the heading alone with --short, and the line --json keeps.
  private void assertRefused(List<String> line, String canonical, String heading, String... help) {
    var text = new StringBuilder("error[AE1003]: " + heading + "\n");
    for (String each : help) {
      text.append("  = help: ").append(each).append('\n');
    }
    assertEquals(new Result(2, "", text.toString()), run(line), line::toString);
    assertEquals(
        new Result(2, "", "error[AE1003]: " + shortHeading(line.getFirst(), heading) + "\n"),
        run(before("--short", line)),
        line::toString);
    assertEquals(
        new Result(2, "", "AE1003 " + canonical + ".\n"),
        run(before("--json", line)),
        line::toString);
  }

  // Before a command with no short form, `--short` is the first thing that is wrong. Before one
  // with a short form, a `--json` to be moved would then stand beside it.
  private static String shortHeading(String first, String heading) {
    if (heading.equals("`--json` goes before the command.")
        && UsageText.SHORT_COMMANDS.contains(first)) {
      return "`--short` does not go with `--json`.";
    }
    boolean command = commands().anyMatch(named -> named.words().equals(List.of(first)));
    if (first.equals("help") || (command && !UsageText.SHORT_COMMANDS.contains(first))) {
      String what = command ? "ae " + first : first;
      return "`--short` does not go with `" + what + "`.";
    }
    return heading;
  }

  private static String cause(String cause) {
    return cause + ": The command line is not accepted: " + cause;
  }

  private static String adds(String remedy) {
    return cause("missing_option") + ": " + remedy;
  }

  @Test
  void anUnknownWordNamesTheClosestOneOrTheHelp() {
    assertRefused(
        words("plna"),
        cause("unknown_command"),
        "`ae` has no command `plna`.",
        "Did you mean `ae plan`?");
    assertRefused(
        words("zzzzzz"),
        cause("unknown_command"),
        "`ae` has no command `zzzzzz`.",
        "Run `ae --help` for the commands.");
    assertRefused(
        words("world inspcet"),
        cause("unknown_command"),
        "`ae world` has no command `inspcet`.",
        "Did you mean `ae world inspect`?");
    assertRefused(
        words("plan --asembly house"),
        cause("unknown_option"),
        "`ae plan` has no option `--asembly`.",
        "Did you mean `--assembly`?");
    assertRefused(
        words("plan --zzzzzz"),
        cause("unknown_option"),
        "`ae plan` has no option `--zzzzzz`.",
        "Run `ae plan --help` for its options.");
  }

  @Test
  void aGroupWithNoCommandNamesItsCommands() {
    assertRefused(
        words("world"),
        cause("missing_command"),
        "`ae world` needs a command after it.",
        "Write `ae world` and then `create`, `inspect`, `settle`, `convert`, `undo-conversion`"
            + " or `recover`.");
  }

  @Test
  void anOptionWrittenTheWrongWayShowsTheRightWay() {
    assertRefused(
        words("plan --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json plan`.");
    assertRefused(
        words("plan --short"),
        cause("unknown_option"),
        "`--short` goes before the command.",
        "Write `ae --short plan`.");
    assertRefused(
        words("plan --assembly=house"),
        cause("unknown_option"),
        "`--assembly=house` has to be two words.",
        "Write `--assembly house`.");
    assertRefused(
        words("plan --assembly"),
        adds("add <name> after --assembly"),
        "`--assembly` needs a value.",
        "Write `--assembly <name>`.");
    assertRefused(
        words("plan --snapshot ab --snapshot cd"),
        cause("unexpected_argument"),
        "`--snapshot` is given twice.",
        "Give it once.");
  }

  @Test
  void aLineThatLeavesSomethingOutListsAllOfIt() {
    assertRefused(
        words("check"),
        adds("add <receipt>"),
        "`ae check` needs `<receipt>` and `--snapshot <hash>`.",
        "Write `ae check <receipt> --snapshot <hash>`.");
  }

  @Test
  void anOptionThatTookTheNextOptionNeedsAValue() {
    String heading = "`--assembly` needs a value.";
    String help = "Write `--assembly <name>`.";
    assertRefused(
        words("plan --assembly --snapshot 00bcae6d"), cause("unexpected_argument"), heading, help);
    assertRefused(
        words("plan --assembly --snapshot"),
        adds("add --snapshot <hash> and --registry <hash>"),
        heading,
        help);
    assertRefused(
        words("plan --assembly --snapshot=00bcae6d --registry 00bcae6d"),
        adds("add --snapshot <hash>"),
        heading,
        help);
    assertRefused(
        words("component add --file --distribution x.jar"),
        cause("unexpected_argument"),
        "`--file` needs a value.",
        "Write `--file <jar>`.");
    // Without the value left out, these lines would be complete.
    assertRefused(
        words("component add --file --replace"),
        adds("add <jar> after --file"),
        "`--file` needs a value.",
        "Write `--file <jar>`.");
    assertRefused(
        words("component add sample.chime --distribution --replace"),
        adds("add <file> after --distribution"),
        "`--distribution` needs a value.",
        "Write `--distribution <file>`.");
    assertRefused(
        words("apply p-e47 --servers s.json --server --dry-run"),
        adds("add <name> after --server"),
        "`--server` needs a value.",
        "Write `--server <name>`.");
    assertRefused(
        words("component add --file --version=1.0.0"),
        adds("add <jar> after --file"),
        "`--file` needs a value.",
        "Write `--file <jar>`.");
    // A program still reads the cause of a value outside its form, and of a command's own check.
    assertRefused(
        words("index diff --snapshot --snapshot"),
        cause("invalid_value"),
        "`--snapshot` needs a value.",
        "Write `--snapshot <hash>`.");
    assertRefused(
        words("world undo-conversion --confirm --confirm --preview"),
        cause("unexpected_argument"),
        "`--confirm` needs a value.",
        "Write `--confirm <fingerprint>`.");
    // What was wrong before the option keeps its own words.
    assertRefused(
        words("plan house --assembly --snapshot 00bcae6d"),
        cause("unexpected_argument"),
        "`ae plan` does not take `house`.",
        "Usage: ae plan --assembly <name> --snapshot <hash> --registry <hash> [--time-limit"
            + " <duration>] [--stage <cells>] [--help]");
  }

  @Test
  void aWordThatDoesNotBelongIsNamed() {
    assertRefused(
        words("index verify house"),
        cause("unexpected_argument"),
        "`ae index verify` does not take `house`.",
        "Usage: ae index verify [--help]");
    assertRefused(
        words("component add --version 1.0.0 --file x.jar"),
        cause("unexpected_argument"),
        "`--version` does not go with `--file`.",
        ADD_BY_ID,
        ADD_BY_FILE);
    assertRefused(
        words("world create x --assembly house --min 0,0,0 --max 1,1,1 --dimension overworld"),
        cause("invalid_value"),
        "`overworld` is not accepted for `--dimension`.",
        "A dimension is a namespace, `:` and a path, in lowercase. For example,"
            + " `minecraft:overworld`.");
  }

  @Test
  void anUpdateEitherInstallsOrTurnsTheNotice() {
    assertRefused(
        words("update --yes --notice off"),
        cause("unexpected_argument"),
        "`--yes` does not go with `--notice`.",
        "Usage: ae update [--yes] [--notice <on|off>] [--help]");
    assertRefused(
        words("update --notice never"),
        cause("invalid_value"),
        "`never` is not accepted for `--notice`.",
        "The notice is `on` or `off`. For example, `off`.");
  }

  @Test
  void aReplacingAddSaysWhatIsWrongWithItsIdsAndOptions() {
    assertRefused(
        words("component add acme.a acme.a --replace"),
        cause("unexpected_argument"),
        "`acme.a` is given twice.",
        "Give it once.");
    assertRefused(
        words("component add acme.a --replace --replace"),
        cause("unexpected_argument"),
        "`--replace` is given twice.",
        "Give it once.");
    assertRefused(
        words("component add acme.a acme.b --replace --version 1.0.0"),
        cause("unexpected_argument"),
        "`--version` does not go with more than one id.",
        ADD_BY_ID,
        ADD_BY_FILE);
    assertRefused(
        words("component add --replace --file x.jar --distribution d.json"),
        cause("unexpected_argument"),
        "`--distribution` does not go with `--file`.",
        ADD_BY_ID,
        ADD_BY_FILE);
    assertRefused(
        words("component add acme.a --replace --distribution"),
        adds("add <file> after --distribution"),
        "`--distribution` needs a value.",
        "Write `--distribution <file>`.");
  }

  @Test
  void theLinesShownForAReplacingAddAreAccepted() {
    assertRefused(
        words("component add --replace"),
        adds("add a component id or --file <jar>"),
        "`ae component add` needs `<id>` and `--distribution <file>`, or `--file <jar>`.",
        "Write `ae component add <id> --replace --distribution <file>`.",
        "Or write `ae component add --replace --file <jar>`.");
    assertRefused(
        words("component add acme.a acme.b --replace"),
        adds("add --distribution <file>"),
        "`ae component add` needs `--distribution <file>`.",
        "Write `ae component add acme.a acme.b --replace --distribution <file>`.");
    for (String shown :
        List.of(
            "component add acme.a --replace --distribution d.json",
            "component add --replace --file x.jar",
            "component add acme.a acme.b --replace --distribution d.json")) {
      assertFalse(Invocation.parse(words(shown)) instanceof Invocation.Usage, shown);
    }
  }

  @Test
  void aWordAsTypedIsEscapedAndCut() {
    String control = run(List.of("\u001b[31m\r\n")).err();
    assertTrue(control.startsWith("error[AE1003]: `ae` has no command `"), control);
    assertFalse(control.contains("\u001b"), control);
    assertFalse(control.contains("\r"), control);
    assertEquals(2, control.lines().count(), control);

    // A wide character takes two columns, so half as many fit.
    String wide = run(List.of("\u6a4b".repeat(100))).err();
    assertTrue(wide.contains("`" + "\u6a4b".repeat(40) + "...`"), wide);

    String longWord = run(List.of("a".repeat(500))).err();
    assertTrue(longWord.contains("`" + "a".repeat(80) + "...`"), longWord);
  }

  @TestFactory
  Stream<DynamicTest> everyCommandSaysEverythingItNeeds() {
    // `ae` itself needs nothing after it: alone it prints where to start.
    return commands()
        .filter(named -> !named.words().isEmpty())
        .map(named -> dynamicTest(named.words().toString(), () -> assertNeeds(named)));
  }

  private void assertNeeds(Named named) {
    var spec = named.command().getCommandSpec();
    boolean group = !named.command().getSubcommands().isEmpty();
    if (!(Invocation.parse(named.words()) instanceof Invocation.Usage)) {
      assertFalse(group, "a group runs nothing by itself");
      assertTrue(
          spec.args().stream().noneMatch(ArgSpec::required), "a required value is not asked");
      return;
    }
    String err = run(named.words()).err();
    String command = "ae " + String.join(" ", named.words());
    assertTrue(err.startsWith("error[AE1003]: `" + command + "` needs "), err);
    assertTrue(err.contains("\n  = help: "), err);
    String heading = err.lines().findFirst().orElseThrow();
    for (ArgSpec argument : spec.args()) {
      if (argument.required()) {
        String name =
            argument instanceof OptionSpec option ? option.longestName() : argument.paramLabel();
        assertTrue(heading.contains(name), () -> name + " is not in " + heading);
      }
    }
    // With `--json` the line stays one line, where it is refused at all.
    assertTrue(run(before("--json", named.words())).err().lines().count() <= 1);
  }

  @TestFactory
  Stream<DynamicTest> everyCommandAnswersEachWayOfAskingForHelp() {
    return commands().map(named -> dynamicTest(named.words().toString(), () -> assertHelps(named)));
  }

  private void assertHelps(Named named) {
    var asked = new ArrayList<>(named.words());
    asked.add("--help");
    Result help = run(asked);
    assertEquals(0, help.status(), help.err());
    assertTrue(help.out().startsWith("Usage: ae"), help.out());

    asked.set(asked.size() - 1, "-h");
    assertEquals(help, run(asked));
    assertEquals(help, run(before("help", named.words())));
    assertEquals(2, run(before("--json", asked)).status());
    assertEquals(2, run(before("--json", before("help", named.words()))).status());
  }

  @Test
  void helpTakesOnlyCommandWordsAndIsNoCommandOfAGroup() {
    assertRefused(
        words("help plna"),
        cause("unknown_command"),
        "`ae` has no command `plna`.",
        "Did you mean `ae plan`?");
    assertEquals(2, run(words("world help")).status());
    // A value that reads like a request for help stays a value.
    assertNotEquals(0, run(words("plan --assembly -h")).status());
    assertNotEquals(0, run(words("plan --assembly help")).status());
  }

  @TestFactory
  Stream<DynamicTest> everyFormAcceptsItsOwnExample() {
    return Arrays.stream(Form.class.getDeclaredClasses())
        .filter(Form.class::isAssignableFrom)
        .filter(type -> !type.isRecord())
        .map(RefusalTest::made)
        .map(form ->
            dynamicTest(
                form.example(),
                () -> assertTrue(form.read(form.example()).isPresent(), form.accepts())));
  }

  // The command itself decides what a render is, so its example is put on a command line.
  @Test
  void theExampleOfARenderIsTakenByTheCommandThatShowsIt() {
    for (boolean rollback : List.of(false, true)) {
      var line = new ArrayList<>(words("receipt note " + PLAN + " --by sam --render"));
      line.add(new Form.NoteRender(PLAN, rollback, render -> true).example());
      if (rollback) {
        line.add("--rollback");
      }

      Result result = run(line);

      assertNotEquals(2, result.status(), result.err());
    }
  }

  private static Form<?> made(Class<?> type) {
    try {
      var constructor = type.getDeclaredConstructor();
      constructor.setAccessible(true);
      return (Form<?>) constructor.newInstance();
    } catch (ReflectiveOperationException e) {
      throw new LinkageError(type.getName(), e);
    }
  }

  @TestFactory
  Stream<DynamicTest> aWrongValueForEveryFormSaysTheFormAndItsExample() {
    // One argument of each form, which is enough to show what the form says.
    var lines = new LinkedHashMap<Class<?>, DynamicTest>();
    commands()
        .forEach(named -> {
          for (ArgSpec argument : named.command().getCommandSpec().args()) {
            if (hasForm(argument)) {
              Form<?> form = Invocation.form(argument);
              lines.computeIfAbsent(form.getClass(), type -> wrong(named, argument, form));
            }
          }
        });
    return lines.values().stream();
  }

  // A number has a form of its own; a value with no converter of [Form] is never refused.
  private static boolean hasForm(ArgSpec argument) {
    return argument.type() == int.class
        || Arrays.stream(argument.converters()).anyMatch(Form.class::isInstance);
  }

  private DynamicTest wrong(Named named, ArgSpec argument, Form<?> form) {
    String value = form.read("!?").isPresent() ? "" : "!?";
    var line = complete(named, argument, value);
    String subject =
        argument instanceof OptionSpec option ? option.longestName() : argument.paramLabel();
    String shown = value.isEmpty() ? "An empty value" : "`" + value + "`";
    String heading = shown + " is not accepted for `" + subject + "`.";
    String help = form.accepts() + " For example, `" + form.example() + "`.";
    return dynamicTest(
        line.toString(), () -> assertRefused(line, cause("invalid_value"), heading, help));
  }

  // A line that leaves nothing out, so that the value is all that is wrong with it. Ids come first.
  private static List<String> complete(Named named, ArgSpec wrong, String value) {
    var spec = named.command().getCommandSpec();
    var line = new ArrayList<>(named.words());
    for (ArgSpec argument : spec.positionalParameters()) {
      if (argument.equals(wrong) || argument.required()) {
        line.add(argument.equals(wrong) ? value : sample(argument));
      }
    }
    for (OptionSpec option : spec.options()) {
      if (option.equals(wrong) || option.required()) {
        line.add(option.longestName());
        if (option.arity().max() > 0) {
          line.add(option.equals(wrong) ? value : sample(option));
        }
      }
    }
    // The model does not say that the four options of a chunk region are needed together.
    if (line.contains("--cx")) {
      line.addAll(words("--cz 0 --count-x 1 --count-z 1"));
    }
    return line;
  }

  static String sample(ArgSpec argument) {
    return hasForm(argument) ? Invocation.form(argument).example() : "x";
  }

  @Test
  void aWrongValueOfAnArgumentThatIsReadAsTextSaysItsForm() {
    assertWrong(
        words("world convert --assembly shared"), "shared", "--assembly", new Form.AssemblyName());
    assertWrong(
        words("receipt note " + PLAN + " --by !? --render x"), "!?", "--by", new Form.NoteName());
    assertWrong(
        words("receipt note " + PLAN + " --by sam --render nope"),
        "nope",
        "--render",
        new Form.NoteRender(PLAN, false, render -> true));
  }

  private void assertWrong(List<String> line, String value, String subject, Form<?> form) {
    assertRefused(
        line,
        cause("invalid_value"),
        "`" + value + "` is not accepted for `" + subject + "`.",
        form.accepts() + " For example, `" + form.example() + "`.");
  }

  @Test
  void aSuggestedRollbackKeepsStage() {
    assertRefused(
        words("rollback --stage " + RECEIPT + " --servers s.json"),
        adds("add --server <name>"),
        "`ae rollback` needs `--server <name>`.",
        "Write `ae rollback --stage " + RECEIPT + " --servers s.json --server <name>`.");
    assertRefused(
        words("rollback --stage " + RECEIPT + " --json --servers s.json --server x"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json rollback --stage " + RECEIPT + " --servers s.json --server x`.");
    assertRefused(
        words("rollback --stage"),
        adds("add <receipt>"),
        "`ae rollback` needs `<receipt>`, `--servers <file>` and `--server <name>`.",
        "Write `ae rollback --stage <receipt> --servers <file> --server <name>`.");
    assertRefused(
        words("rollback --stage --servers s.json --server x " + RECEIPT),
        adds("put <receipt> before --servers"),
        "`ae rollback` needs `<receipt>` before `--servers`.",
        "Write `ae rollback --stage " + RECEIPT + " --servers s.json --server x`.");
  }

  @Test
  void stageInAnotherPlaceIsMovedAfterTheCommand() {
    String heading = "`--stage` goes right after `ae rollback`.";
    String whole = "Write `ae rollback --stage " + RECEIPT + " --servers s.json --server x`.";
    assertRefused(
        words("rollback " + RECEIPT + " --stage --servers s.json --server x"),
        cause("unknown_option"),
        heading,
        whole);
    assertRefused(
        words("rollback --servers s.json --stage " + RECEIPT + " --server x"),
        adds("put <receipt> before --servers"),
        heading,
        whole);
    assertRefused(
        words("rollback " + RECEIPT + " --stage"),
        cause("unknown_option"),
        heading,
        "Write `ae rollback --stage " + RECEIPT + " --servers <file> --server <name>`.");
    assertRefused(
        words("rollback --stage --stage " + RECEIPT),
        cause("unknown_option"),
        "`--stage` is given twice.",
        "Give it once.");
  }

  @Test
  void helpHasNoJsonOrShortForm() {
    for (String flag : List.of("--json", "--short")) {
      String heading = "error[AE1003]: `" + flag + "` does not go with `help`.\n";
      assertEquals(
          new Result(2, "", heading + "  = help: Write `ae help`.\n"), run(words("help " + flag)));
      assertEquals(
          new Result(2, "", heading + "  = help: Write `ae help plan`.\n"),
          run(words("help plan " + flag)));
    }
    assertRefused(
        words("help plan --snapshot"),
        cause("unknown_command"),
        "`--snapshot` does not go with `help`.",
        "Write `ae help plan`.");
  }

  // These commands have a `--json` of their own, so a line with it is refused in JSON.
  @Test
  void aLineWithACommandsOwnJsonKeepsItsCause() {
    String refused = "AE1003 " + cause("unknown_command") + ".\n";
    for (String line :
        List.of(
            "help world inspect --json",
            "help world convert --json",
            "help world undo-conversion --preview --json",
            "help world recover --json")) {
      assertEquals(new Result(2, "", refused), run(words(line)), line);
    }
    assertEquals(
        new Result(2, "", "AE1003 " + cause("unknown_option") + ".\n"),
        run(words("world inspect -h --json")));
    assertEquals(0, run(words("world inspect --help --json")).status());
  }

  // With `--json` anywhere on the line only `--help` asks for help.
  @Test
  void aShortHelpFlagBesideALaterJsonIsRefused() {
    for (String line : List.of("-h --json", "plan -h --json", "world -h --json")) {
      Result refused = run(words(line));
      assertEquals(2, refused.status(), line);
      assertEquals("", refused.out(), line);
    }
    // Moving `--json` before the command would give a line that is refused too.
    String apart = "error[AE1003]: `-h` does not go with `--json`.\n  = help: Give one of them.\n";
    for (String line : List.of("plan -h --json", "plan --json -h", "world -h --json")) {
      assertEquals(new Result(2, "", apart), run(words(line)), line);
    }
    assertEquals(0, run(words("plan --help --json")).status());
  }

  @Test
  void aKitQueryNamesThePathAndTheOtherHalfTogether() {
    assertRefused(
        words("kit heights --height 3"),
        adds("put <path> before --height"),
        "`ae kit heights` needs `<path>` and `--role <name>`.",
        "Write `ae kit heights <path> --height 3 --role <name>`.");
    assertRefused(
        words("kit heights --role wall"),
        adds("put <path> before --role"),
        "`ae kit heights` needs `<path>` and `--height <number>`.",
        "Write `ae kit heights <path> --role wall --height <number>`.");
  }

  @Test
  void aSolveWithALateElementAlsoAddsWhatIsMissing() {
    assertRefused(
        words("solve --component acme.a --solver s track"),
        cause("unexpected_argument"),
        "`ae solve` takes `track` only before `--component`.",
        "Write `ae solve track --component acme.a --solver s --assembly <name>`.");
    assertRefused(
        words("solve --component acme.a track"),
        cause("unexpected_argument"),
        "`ae solve` takes `track` only before `--component`.",
        "Write `ae solve track --component acme.a --assembly <name> --solver <name>`.");
    assertRefused(
        words("solve --assembly house --component acme.a lamps.wire --solver"),
        cause("unexpected_argument"),
        "`ae solve` takes `lamps.wire` only before `--component`.",
        "Write `ae solve --assembly house lamps.wire --component acme.a --solver <name>`.");
    assertRefused(
        words("solve --component --solver s track"),
        cause("unexpected_argument"),
        "`ae solve` takes `track` only before `--component`.",
        "Write `ae solve track --component <id> --solver s --assembly <name>`.");
  }

  @Test
  void shortAndJsonAreNotMovedBesideEachOther() {
    for (String line : List.of("plan --short --json", "plan --json --short")) {
      assertEquals(
          new Result(
              2,
              "",
              "error[AE1003]: `--short` does not go with `--json`.\n  = help: Give one of them.\n"),
          run(words(line)),
          line);
    }
    assertEquals(
        new Result(2, "", "error[AE1003]: `--short` does not go with `--json`.\n"),
        run(words("--short plan --json")));
  }

  @Test
  void aGroupsSuggestionLeavesRoomForItsCommand() {
    assertRefused(
        words("world --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json world <command>`.");
  }

  // zsh reads `=ls` as the path of `ls` unless it is quoted.
  @Test
  void aWordStartingWithAnEqualsSignIsQuoted() {
    assertRefused(
        words("fmt =ls --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json fmt '=ls'`.");
  }

  @Test
  void aLongWordIsCutInAHeadingAndWholeInALineToWrite() {
    String servers = "/srv/" + "building-site/".repeat(7) + "servers.json";
    assertRefused(
        words("info --servers=" + servers + " --server m"),
        cause("unknown_option"),
        "`" + TerminalColumns.cut("--servers=" + servers, 80) + "` has to be two words.",
        "Write `--servers " + servers + "`.");

    String element = "lamp".repeat(30);
    Result solve = run(List.of("solve", element, "--component", "acme.a"));
    assertTrue(
        solve.err().contains("Or name the element as `<assembly>." + element + "`."), solve.err());
  }

  @Test
  void aWordThatCannotBeShownAsTypedGetsTheUsageLine() {
    assertRefused(
        words("info --servers=a\u202eb --server m"),
        cause("unknown_option"),
        "`--servers=a\\u202eb` has to be two words.",
        "Usage: ae info --servers <file> --server <name> [--help]");
    assertRefused(
        words("component add acme.lamps --distribution a\u0007 --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        ADD_BY_ID,
        ADD_BY_FILE);
  }

  @TestFactory
  Stream<DynamicTest> aUsageLineHoldsEveryOptionOfItsCommand() {
    return commands()
        .map(named ->
            dynamicTest(
                named.words().toString(),
                () -> assertWholeUsage(named.command().getCommandSpec())));
  }

  private static void assertWholeUsage(CommandSpec command) {
    List<String> lines = UsageText.usage(command);
    String usage = String.join("\n", lines);
    for (String line : lines) {
      assertTrue(line.startsWith("Usage: ae"), usage);
    }
    command.options().stream()
        .filter(option -> !option.hidden())
        .forEach(option -> assertTrue(usage.contains(option.longestName()), usage));
    command.positionalParameters().stream()
        .filter(argument -> !argument.hidden())
        .forEach(argument -> assertTrue(usage.contains(argument.paramLabel()), usage));
  }

  @Test
  void aUsageLineIsNotWrapped() {
    assertRefused(
        words("render " + PLAN + " b"),
        cause("unexpected_argument"),
        "`ae render` does not take `b`.",
        "Usage: ae render <plan> --assets <archive> --view <name> --image <kind>"
            + " [--orbit <degrees>] [--tilt <degrees>] [--distance <percent>] [--shift <x,y,z>]"
            + " [--help]");
  }

  @Test
  void aGroupWithOneCommandPointsToItsHelp() {
    for (String line : List.of("kit heights", "assets build", "receipt note")) {
      String group = line.substring(0, line.indexOf(' '));
      assertRefused(
          words(group),
          cause("missing_command"),
          "`ae " + group + "` needs a command after it.",
          "Run `ae " + line + " --help` to see how to write it.");
    }
  }

  @Test
  void anOptionAfterHelpLeavesALineThatNamesACommand() {
    var written = new LinkedHashMap<String, String>();
    written.put("help --verbose plan", "--verbose does not go with help: ae help plan");
    written.put("help --json x", "--json does not go with help: ae help");
    written.put("help --json world create", "--json does not go with help: ae help world create");
    written.put("help plan --assembly house", "--assembly does not go with help: ae help");
    written.forEach((line, expected) -> {
      String option = expected.substring(0, expected.indexOf(' '));
      String write = expected.substring(expected.indexOf(": ") + 2);
      String text =
          "error[AE1003]: `"
              + option
              + "` does not go with `help`.\n  = help: Write `"
              + write
              + "`.\n";
      assertEquals(new Result(2, "", text), run(words(line)), line);
    });
  }

  @Test
  void aMisspelledOrValuedStageIsNamed() {
    String rest = " " + RECEIPT + " --servers s.json --server m";
    assertRefused(
        words("rollback --stag" + rest),
        cause("unknown_option"),
        "`ae rollback` has no option `--stag`.",
        "Did you mean `--stage`?");
    assertRefused(
        words("rollback --stage=x" + rest),
        cause("unknown_option"),
        "`--stage` takes no value.",
        "Write `--stage`.");
  }

  // A value that reads like the flag to be moved stays where it is.
  @Test
  void onlyTheFlagItselfIsMovedBeforeTheCommand() {
    assertRefused(
        words("component add acme.lamps --distribution --json --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json component add acme.lamps --distribution --json`.");
    assertRefused(
        words("component --json add acme.lamps --distribution --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json component add acme.lamps --distribution --json`.");
    assertRefused(
        words("solve --assembly --json"),
        cause("unknown_option"),
        "`--json` goes before the command.",
        "Write `ae --json solve --assembly`.");
  }

  @Test
  void theFormOfTheEventsNeedsJsonAndAValue() {
    String needsJson = "`--events` needs `--json`.";
    for (String line : List.of("--events 2 plan", "--events 2 --help", "--events 2 --version")) {
      assertEquals(
          new Result(
              2, "", "error[AE1003]: " + needsJson + "\n  = help: Give both before the command.\n"),
          run(words(line)),
          line);
    }
    for (String line : List.of("--json --events", "--json --events --events 2 plan")) {
      assertEquals(
          new Result(2, "", "AE1003 " + adds("add <form> after --events") + ".\n"),
          run(words(line)),
          line);
    }
    assertEquals(
        new Result(2, "", "AE1003 " + cause("invalid_value") + ".\n"),
        run(words("--json --events 3 plan")));
    assertEquals(
        new Result(2, "", "AE1003 " + cause("unknown_option") + ".\n"),
        run(words("--json --events 2 --events 2 plan")));
  }

  // A reader copies the suggested line, so it must hold both options and each word once.
  @Test
  void theFormOfTheEventsMovesBeforeTheCommandWithJson() {
    Map<String, String> written =
        Map.of(
            "plan --events 2", "ae --json --events 2 plan",
            "plan --events 2 --json", "ae --json --events 2 plan",
            "plan --events", "ae --json --events <form> plan",
            "component --events 2 list", "ae --json --events 2 component list",
            "world --events 2", "ae --json --events 2 world <command>");
    written.forEach((line, moved) -> {
      assertEquals(
          new Result(
              2,
              "",
              "error[AE1003]: `--events` goes before the command.\n  = help: Write `"
                  + moved
                  + "`.\n"),
          run(words(line)),
          line);
      assertEquals(
          new Result(2, "", "AE1003 " + cause("unknown_option") + ".\n"),
          run(before("--json", words(line))),
          line);
    });
    assertEquals(
        new Result(
            2,
            "",
            """
            error[AE1003]: `--json` goes before the command.
              = help: Write `ae --json --events 2 plan`.
            """),
        run(words("plan --json --events 2")));
  }

  static Stream<Named> commands() {
    var root = (Invocation.Help) Invocation.parse(List.of("--help"));
    return commands(List.of(), root.command());
  }

  private static Stream<Named> commands(List<String> words, CommandLine command) {
    Map<String, CommandLine> below = command.getSubcommands();
    return Stream.concat(
        Stream.of(new Named(words, command)),
        below.entrySet().stream()
            .flatMap(each -> {
              var longer = new ArrayList<>(words);
              longer.add(each.getKey());
              return commands(longer, each.getValue());
            }));
  }
}
