package org.assemblyengine.cli;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import picocli.CommandLine.Model.CommandSpec;

/// The example that ends the help of a command. All of them use the world `hall` and its
/// assemblies, so that a name or an id in one is the same thing in the next.
///
/// @param line the command, which breaks after a backslash where it is wider than the help
/// @param next the command that usually follows, for a command in the middle of a change
record HelpExample(String line, Optional<Next> next) {
  /// The command that usually follows.
  ///
  /// @param when what the reader does with it
  /// @param line the command
  record Next(String when, String line) {}

  private static final String SERVER = " --servers ../servers.json --server main";
  private static final String PLAN_ID = "p-e4747f74a8ae269a";
  private static final String BREAK = " \\\n    ";

  private static final String PLAN =
      "ae plan --assembly bay --snapshot 3f9a2c1e --registry 91cc04d7";
  private static final String RENDER =
      "ae render " + PLAN_ID + " --assets assets.zip --view iso --image change";
  private static final String NOTE =
      "ae receipt note "
          + PLAN_ID
          + " --by robin"
          + BREAK
          + "--render .ae-world/plans/"
          + PLAN_ID
          + "/renders/iso.change.png";
  private static final String APPLY = "ae apply " + PLAN_ID + SERVER;
  private static final String CHECK = "ae check r-000000000001 --snapshot 7d01c2aa";

  // Each command that runs, by the words that reach it. A group shows the example of its first
  // command.
  private static final Map<String, HelpExample> EXAMPLES =
      Map.ofEntries(
          alone(
              "ae world create",
              " hall --assembly bay --dimension minecraft:overworld"
                  + BREAK
                  + "--min 0,-64,0 --max 31,63,31"),
          alone(
              "ae world add-assembly",
              " --assembly loft --dimension minecraft:overworld"
                  + BREAK
                  + "--min 0,64,0 --max 31,95,31 --preview"),
          alone("ae world drop-protections", " --assembly loft --preview"),
          alone("ae world inspect", ""),
          alone("ae world settle", " --servers ../servers.json"),
          alone("ae world convert", " --assembly bay --preview"),
          alone("ae world undo-conversion", " --preview"),
          alone("ae world recover", ""),
          alone("ae component add", " sample.chime --distribution distribution.json"),
          alone("ae component remove", " sample.chime"),
          alone("ae info", SERVER),
          alone("ae fetch registry", SERVER),
          alone(
              "ae fetch snapshot",
              SERVER
                  + BREAK
                  + "--dimension minecraft:overworld --cx 0 --cz 0 --count-x 2 --count-z 2"),
          alone("ae query", " --snapshot 3f9a2c1e --min 0,64,0 --max 15,64,15"),
          alone("ae fmt", ""),
          alone("ae fix", ""),
          alone("ae kit heights", " kits/timber.aekit"),
          alone("ae solve", " --assembly bay melody --component sample.chime --solver tune"),
          alone("ae explain", " AE1003"),
          followed("ae plan", PLAN, "Then draw it:", RENDER),
          alone("ae assets build", " --game 1.21.1 --client client.jar --out assets.zip"),
          followed("ae render", RENDER, "Then look at it, and note that you did:", NOTE),
          followed("ae receipt note", NOTE, "Then apply the plan:", APPLY),
          followed(
              "ae apply", APPLY, "Then fetch a new snapshot, and check the build with it:", CHECK),
          followed(
              "ae check",
              CHECK,
              "Then plan the next change with that snapshot:",
              "ae plan --assembly bay --snapshot 7d01c2aa --registry 91cc04d7"),
          alone("ae rollback", " r-000000000001" + SERVER),
          alone("ae index verify", ""),
          alone("ae index diff", " --snapshot 7d01c2aa"),
          alone("ae index accept-drift", " --snapshot 7d01c2aa"),
          alone("ae prune snapshots", " --dry-run"),
          alone("ae prune scene", " --dry-run"),
          alone("ae update", ""),
          alone("ae batch", ""),
          alone("ae lsp", ""),
          alone("ae serve", ""),
          alone("ae check-solve", " --snapshot 3f9a2c1e --registry 91cc04d7"));

  /// The example of a command under `ae`.
  static HelpExample of(CommandSpec command) {
    if (!command.subcommands().isEmpty()) {
      var first = command.subcommands().values().iterator().next().getCommandSpec();
      return new HelpExample(of(first).line, Optional.empty());
    }
    String words = command.qualifiedName();
    return Objects.requireNonNull(EXAMPLES.get(words), () -> "`" + words + "` has no example");
  }

  /// The lines that end the help, after an empty one.
  List<String> footer() {
    var lines = new ArrayList<>(List.of("", "Example:"));
    lines.addAll(indented(line));
    next.ifPresent(following -> {
      lines.addAll(List.of("", following.when));
      lines.addAll(indented(following.line));
    });
    return lines;
  }

  private static List<String> indented(String command) {
    return command.lines().map(part -> "  " + part).toList();
  }

  private static Map.Entry<String, HelpExample> alone(String words, String rest) {
    return Map.entry(words, new HelpExample(words + rest, Optional.empty()));
  }

  private static Map.Entry<String, HelpExample> followed(
      String words, String line, String when, String next) {
    return Map.entry(words, new HelpExample(line, Optional.of(new Next(when, next))));
  }
}
