package org.assemblyengine.build.fixtures;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/// The command line of `ae assets build` as the assets build contract reads it: which lines ask for
/// help, which are usage errors and with what cause, and the arguments of the rest. It works from
/// the contract's table alone and shares no code with the tool.
final class AssetsBuildLine {
  static final String GAME = "--game";
  static final String CLIENT = "--client";
  static final String OUT = "--out";
  static final String MODS = "--mods";
  static final String PACK = "--pack";

  private static final Set<String> OPTIONS = Set.of(GAME, CLIENT, OUT, MODS, PACK);
  private static final List<String> REQUIRED = List.of(GAME, CLIENT, OUT);
  private static final Pattern GAME_VALUE = Pattern.compile("[0-9A-Za-z][0-9A-Za-z._-]{0,63}");

  private AssetsBuildLine() {}

  /// The arguments of an accepted line.
  ///
  /// @param packBeforeMods whether the first `--pack` stands before `--mods` on the line
  record Build(
      String game,
      String client,
      String out,
      Optional<String> mods,
      List<String> packs,
      boolean packBeforeMods) {}

  /// How a line reads.
  sealed interface Reading permits RootHelp, GroupHelp, BuildHelp, Usage, Accepted {}

  /// `ae --help`.
  record RootHelp() implements Reading {}

  /// `ae assets --help`.
  record GroupHelp() implements Reading {}

  /// `ae assets build ... --help`.
  record BuildHelp() implements Reading {}

  /// A usage error with its cause and the facts the line shows.
  record Usage(String cause, Set<String> facts) implements Reading {}

  /// A line the command accepts.
  record Accepted(Build build, boolean json, Set<String> facts) implements Reading {}

  /// Reads the arguments after `ae`, one per element.
  ///
  /// @return the reading, or nothing when the line is not one of `ae assets`
  static Optional<Reading> read(List<String> arguments) {
    boolean json = !arguments.isEmpty() && arguments.getFirst().equals("--json");
    List<String> words = json ? arguments.subList(1, arguments.size()) : arguments;
    if (!json && words.equals(List.of("--help"))) {
      return Optional.of(new RootHelp());
    }
    if (words.isEmpty() || !words.getFirst().equals("assets")) {
      return Optional.empty();
    }

    List<String> rest = words.subList(1, words.size());
    if (!json && !rest.isEmpty() && rest.getFirst().equals("--help")) {
      return Optional.of(new GroupHelp());
    }
    if (!json
        && !rest.isEmpty()
        && rest.getFirst().equals("build")
        && asksForHelp(rest.subList(1, rest.size()))) {
      return Optional.of(new BuildHelp());
    }
    return Optional.of(usageOrAccepted(rest, json));
  }

  // `--help` asks for help where an option is due, and after an option that takes a value it is
  // that value.
  private static boolean asksForHelp(List<String> rest) {
    for (int i = 0; i < rest.size(); i++) {
      if (rest.get(i).equals("--help")) {
        return true;
      }
      if (OPTIONS.contains(rest.get(i))) {
        i++;
      }
    }
    return false;
  }

  private static Reading usageOrAccepted(List<String> rest, boolean json) {
    if (rest.isEmpty()) {
      return new Usage("missing_command", Set.of("usage-missing-command"));
    }
    if (rest.getFirst().startsWith("-")) {
      return new Usage("unknown_option", Set.of("usage-unknown-option-after-assets"));
    }
    if (!rest.getFirst().equals("build")) {
      return new Usage(
          "unknown_command",
          Set.of(
              rest.contains("--help")
                  ? "usage-unknown-command-with-help"
                  : "usage-unknown-command"));
    }
    return readBuildOptions(rest.subList(1, rest.size()), json);
  }

  // Read option/value pairs from the left so a later fault cannot replace the first one.
  private static Reading readBuildOptions(List<String> words, boolean json) {
    var values = new LinkedHashMap<String, String>();
    var packs = new ArrayList<String>();
    var facts = new TreeSet<String>();
    for (int i = 0; i < words.size(); i += 2) {
      String option = words.get(i);
      Usage fault = optionFault(words, i, values.keySet());
      if (fault != null) {
        return fault;
      }
      String value = words.get(i + 1);
      values.putIfAbsent(option, value);
      if (option.equals(PACK)) {
        packs.add(value);
      }
      if (value.startsWith("-")) {
        facts.add("value-starts-with-dash");
      }
    }
    for (String option : REQUIRED) {
      if (!values.containsKey(option)) {
        return new Usage("missing_option", Set.of("usage-missing-" + option.substring(2)));
      }
    }
    return accepted(values, packs, json, facts);
  }

  // Repeated singleton options are diagnosed before their value is read.
  private static Usage optionFault(List<String> words, int index, Set<String> seen) {
    String option = words.get(index);
    if (!option.startsWith("-")) {
      return new Usage("unexpected_argument", Set.of("usage-unexpected-argument"));
    }
    if (!OPTIONS.contains(option)) {
      var found = new TreeSet<String>();
      found.add(unknownFact(option));
      if (words.subList(index + 1, words.size()).contains(GAME)) {
        found.add("usage-unknown-before-invalid");
      }
      return new Usage("unknown_option", found);
    }
    boolean missingValue = index + 1 == words.size();
    if (!option.equals(PACK) && seen.contains(option)) {
      return new Usage(
          "unexpected_argument",
          Set.of(
              missingValue ? "usage-second-without-value" : "usage-second-" + option.substring(2)));
    }
    if (missingValue) {
      return new Usage("missing_option", Set.of("usage-option-without-value"));
    }
    String value = words.get(index + 1);
    if (value.isEmpty()) {
      return new Usage("invalid_value", Set.of("usage-empty-" + option.substring(2)));
    }
    if (option.equals(GAME) && !GAME_VALUE.matcher(value).matches()) {
      return invalidGame(value, words.subList(index + 2, words.size()));
    }
    return null;
  }

  private static Usage invalidGame(String value, List<String> suffix) {
    var found = new TreeSet<String>();
    found.add("usage-game-" + gameFault(value));
    if (value.equals("--help")) {
      found.add("usage-help-as-value");
    }
    if (suffix.stream().anyMatch(word -> word.startsWith("-") && !OPTIONS.contains(word))) {
      found.add("usage-invalid-before-unknown");
    }
    return new Usage("invalid_value", found);
  }

  private static Accepted accepted(
      Map<String, String> values, List<String> packs, boolean json, Set<String> facts) {
    String game = values.get(GAME);
    Optional<String> mods = Optional.ofNullable(values.get(MODS));
    if (game.length() == 64) {
      facts.add("game-at-the-longest");
    }
    if (packs.size() > 1) {
      facts.add("pack-repeated");
    }
    if (mods.isEmpty()) {
      facts.add("mods-omitted");
    }
    if (packs.isEmpty()) {
      facts.add("packs-omitted");
    }
    // The first pack is what matters even when later packs follow the mods option.
    var order = List.copyOf(values.keySet());
    boolean packBeforeMods =
        !packs.isEmpty() && mods.isPresent() && order.indexOf(PACK) < order.indexOf(MODS);
    if (packBeforeMods) {
      facts.add("pack-option-before-mods-option");
    }
    if (!REQUIRED.equals(order.stream().filter(REQUIRED::contains).toList())) {
      facts.add("options-in-another-order");
    }
    return new Accepted(
        new Build(
            game, values.get(CLIENT), values.get(OUT), mods, List.copyOf(packs), packBeforeMods),
        json,
        facts);
  }

  // The situation an unknown option is: `--json` written after the command, `--help` where no line
  // asks for help, or another word.
  private static String unknownFact(String option) {
    return switch (option) {
      case "--json" -> "usage-json-after-assets";
      case "--help" -> "usage-help-with-json";
      default -> "usage-unknown-option";
    };
  }

  // Which part of the form a bad game version breaks, so that each is shown.
  private static String gameFault(String value) {
    if (value.length() > 64) {
      return "too-long";
    }
    if (value.chars().anyMatch(c -> c > 127)) {
      return "non-ascii";
    }
    return Character.isLetterOrDigit(value.charAt(0)) ? "bad-character" : "starts-with-sign";
  }
}
