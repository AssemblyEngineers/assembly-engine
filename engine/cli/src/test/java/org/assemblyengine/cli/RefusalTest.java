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
import picocli.CommandLine.Model.OptionSpec;

/// Pins what a person reads when a command line is refused and how help is asked for. The tests
/// that cover every command or every value form find them in the command model and in [Form].
class RefusalTest {
  private static final String PLAN = "p-0123456789abcdef";

  private static final String ADD_BY_ID =
      "Usage: ae component add <id> [<id> ...] --distribution <file> [--version <version>]"
          + " [--replace] [--help]";
  private static final String ADD_BY_FILE =
      "Usage: ae component add --file <jar> [--file <jar> ...] [--replace] [--help]";

  @TempDir Path site;

  /// What a run of `ae` returned and wrote.
  private record Result(int status, String out, String err) {}

  /// A command, by the words that name it.
  private record Named(List<String> words, CommandLine command) {}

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

  // Before a command with no short form, `--short` is the first thing that is wrong.
  private static String shortHeading(String first, String heading) {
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
    return commands().map(named -> dynamicTest(named.words().toString(), () -> assertNeeds(named)));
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
    assertTrue(err.startsWith("error[AE1003]: `" + command.strip() + "` needs "), err);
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

  private static String sample(ArgSpec argument) {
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

  private static Stream<Named> commands() {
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
