package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.List;
import org.assemblyengine.engine.core.UsageCause;
import org.junit.jupiter.api.Test;

/// Pins option refusal order through the command-line parser.
class ArgumentRefusalOrderTest {
  @Test
  void aMissingSolveValueLeavesLaterRefusalsInLineOrder() {
    assertCause(UsageCause.MISSING_OPTION, "solve", "--stale", "--snapshot", "--registry", "ab");
    assertCause(
        UsageCause.INVALID_VALUE, "solve", "--stale", "--snapshot", "--registry", "AB", "--bogus");
    assertCause(UsageCause.UNEXPECTED_ARGUMENT, "solve", "--stale", "--snapshot", "--snapshot");
    assertCause(UsageCause.UNEXPECTED_ARGUMENT, "solve", "--snapshot", "--component", "--stale");
  }

  @Test
  void aDashWordAfterAnOptionIsAValueInQueryAndAnOptionInSolve() {
    assertCause(UsageCause.INVALID_VALUE, "query", "--snapshot", "--bogus");
    assertCause(UsageCause.UNKNOWN_OPTION, "solve", "--stale", "--snapshot", "--bogus");
  }

  @Test
  void aDistributionFileOrAVersionWithoutAnIdAsksForTheIdAlone() {
    assertAdds("add a component id", "component", "add", "--distribution", "d.json");
    assertAdds("add a component id", "component", "add", "--version", "1.0.0");
    assertAdds("add a component id or --file <jar>", "component", "add");
  }

  @Test
  void aSolveIsAskedOnlyForWhatItsLineCanTake() {
    assertAdds(
        "add --assembly <name> --stale, or name an assembly-qualified element and add --component <id> and --solver <name>",
        "solve");
    assertAdds("add --component <id> and --solver <name>", "solve", "bay.span");
    assertAdds("add --solver <name>", "solve", "--assembly", "bay", "span", "--component", "x");
    assertAdds(
        "put an assembly-qualified element before --component",
        "solve",
        "--component",
        "x",
        "--solver",
        "y");
    assertAdds(
        "put an assembly-qualified element before --solver",
        "solve",
        "--solver",
        "y",
        "--component",
        "x");
    assertAdds(
        "put an assembly-qualified element before --component and add --solver <name>",
        "solve",
        "--component",
        "x");
    assertAdds(
        "put an assembly-qualified element before --snapshot and add --component <id>",
        "solve",
        "--snapshot",
        "ab",
        "--solver",
        "y");
    assertAdds(
        "add --assembly <name> --stale, or put an assembly-qualified element before --registry"
            + " and add --component <id> and --solver <name>",
        "solve",
        "--registry",
        "ab");
    assertAdds("add --assembly <name>", "solve", "--stale");
    assertCause(UsageCause.INVALID_VALUE, "solve", "span", "--component", "x", "--solver", "y");
  }

  @Test
  void aFetchIsAskedAtOnceForEverythingItLeavesOut() {
    String required = "--servers <file>, --server <name>, --dimension <id>";
    String box = "--cx <chunk>, --cz <chunk>, --count-x <chunks> and --count-z <chunks>";
    assertAdds("add " + required + " and either --region <region> or " + box, "fetch", "snapshot");
    assertAdds(
        "add " + required + ", --cz <chunk>, --count-x <chunks> and --count-z <chunks>",
        "fetch",
        "snapshot",
        "--cx",
        "0");
    assertAdds(
        "add " + box + ", or --region <region>",
        "fetch",
        "snapshot",
        "--servers",
        "s.json",
        "--server",
        "local",
        "--dimension",
        "minecraft:overworld");
  }

  private static void assertAdds(String remedy, String... arguments) {
    var usage = assertInstanceOf(Invocation.Usage.class, Invocation.parse(List.of(arguments)));
    assertEquals(
        "The command line is not accepted: missing_option: " + remedy + ".",
        usage.finding().message(),
        List.of(arguments)::toString);
  }

  private static void assertCause(UsageCause expected, String... arguments) {
    var usage = assertInstanceOf(Invocation.Usage.class, Invocation.parse(List.of(arguments)));
    assertEquals(expected.text(), usage.finding().cause().text(), List.of(arguments)::toString);
  }
}
