package org.assemblyengine.engine.language.explain;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.FindingCatalog;

/// Turn catalog language into reader-facing words before inserting names and external evidence. The
/// catalog and the machine message retain their original spelling.
public final class Prose {
  // Reach joins examples with "; " and quotes and escapes each entry and reference. Match only
  // a rule introducing a quoted entry, leaving every character inside the quotes alone.
  private static final Pattern CLASS_RULE = Pattern.compile("(?:^|; )([a-z_]+)(?= in \")");
  private static final Pattern CAUSES =
      Pattern.compile(
          Arrays.stream(Cause.values())
              .map(Cause::text)
              .filter(text -> text.contains("_"))
              .collect(Collectors.joining("|", "\\b(?:", ")\\b")));

  private static final Map<Cause, String> WORDS =
      Map.ofEntries(
          Map.entry(Cause.NESTED_TOO_DEEP, "excessive nesting"),
          Map.entry(Cause.UNEXPECTED_CHARACTER, "an unexpected character"),
          Map.entry(Cause.UNEXPECTED_END, "the file ends too soon"),
          Map.entry(Cause.INVALID_ENCODING, "the file is not valid UTF-8"),
          Map.entry(Cause.INTEGER_OUT_OF_RANGE, "an integer is out of range"),
          Map.entry(Cause.UNKNOWN_ELEMENT, "the element is unknown"),
          Map.entry(Cause.UNKNOWN_SOLVER, "the solver is unknown"),
          Map.entry(Cause.WRONG_KIND, "the solver handles a different kind"),
          Map.entry(Cause.INCOMPLETE_CAPTURE, "the captured inputs are incomplete"),
          Map.entry(Cause.SOLVER_FAILED, "the solver failed"),
          Map.entry(Cause.STOPPED, "the solver stopped"),
          Map.entry(Cause.LOCKED_LIBRARY, "the element is in a locked library"),
          Map.entry(Cause.MALFORMED_PATH, "the path is malformed"),
          Map.entry(Cause.NOT_A_KIT, "the file is not a kit"),
          Map.entry(Cause.UNLOCKED_LIBRARY, "the library is not locked"),
          Map.entry(Cause.UNREADABLE_KIT, "the kit cannot be read"),
          Map.entry(Cause.UNDEFINED_NAME, "the name is undefined"),
          Map.entry(Cause.NO_SOLVER, "no solver is registered"),
          Map.entry(Cause.AMBIGUOUS_SOLVER, "more than one solver is registered"),
          Map.entry(Cause.UNKNOWN_SHAPE, "the shape is unknown"),
          Map.entry(Cause.UNKNOWN_NEIGHBOR, "the neighbor is unknown"),
          Map.entry(Cause.UNSETTLED_NEIGHBOR, "the neighbor has not settled"),
          Map.entry(Cause.UNDESCRIBED_STATE, "the block state is not described"),
          Map.entry(Cause.UNKNOWN_READ, "a required element cannot be read"),
          Map.entry(Cause.DEPENDENCY, "a prerequisite failed"),
          Map.entry(Cause.NOT_ACCEPTED, "the value is not accepted"),
          Map.entry(Cause.MISSING_PART, "a part is missing"),
          Map.entry(Cause.SETS_NO_CELLS, "the element sets no cells"),
          Map.entry(Cause.BLOCK_NOT_LISTED, "the existing block is outside the list"),
          Map.entry(Cause.NOTHING_WRITTEN, "all the cells are already in place"),
          Map.entry(Cause.HOMEBREW, "Homebrew installed this copy"),
          Map.entry(Cause.OTHER_COPY, "this is not the copy the install script put in use"),
          Map.entry(Cause.NO_ANSWER, "the newest version is not known"),
          Map.entry(Cause.NO_TERMINAL, "there is nobody to ask"),
          Map.entry(Cause.NOT_INSTALLED, "the install script failed"));

  /// Prepare the catalog once. A single compile can explain many findings of the same code.
  record Text(String template, String remedy, String explanation) {}

  private static final Map<Code, Text> CATALOG = prepare();

  private Prose() {}

  /// Prepare human prose for every code, including codes without catalog advice.
  private static Map<Code, Text> prepare() {
    var catalog = new EnumMap<Code, Text>(Code.class);
    for (var code : Code.values()) {
      var entry = FindingCatalog.entry(code);
      catalog.put(
          code,
          new Text(
              readable(code.template()),
              entry.map(FindingCatalog.Entry::remedy).map(Prose::readable).orElse(""),
              entry.map(FindingCatalog.Entry::explanation).map(Prose::readable).orElse("")));
    }
    return Map.copyOf(catalog);
  }

  static Text catalog(Code code) {
    return Objects.requireNonNull(CATALOG.get(code));
  }

  /// A code-wide remedy only describes this finding when the code takes one cause.
  static String step(Finding finding) {
    Code code = finding.code();
    return FindingCatalog.step(code, finding.cause()).orElseGet(() -> fallback(code));
  }

  private static String fallback(Code code) {
    String remedy = catalog(code).remedy();
    if (remedy.isEmpty()) return "";
    return FindingCatalog.boundedStep(code, code.causes().size() == 1 ? remedy : "");
  }

  /// Use ordinary words for each cause the catalog discusses.
  private static String readable(String text) {
    return CAUSES
        .matcher(text.replace(Cause.NESTED_TOO_DEEP.text(), words(Cause.NESTED_TOO_DEEP)))
        .replaceAll(match -> match.group().replace('_', ' '));
  }

  /// A cause as it reads in a sentence.
  static String words(Cause cause) {
    return WORDS.getOrDefault(cause, cause.text().replace('_', ' '));
  }

  /// Preserve a grammar expectation or fill a template without changing the name or reason.
  public static String summary(Finding finding) {
    if (finding instanceof Finding.Plain plain && !plain.expectation().isEmpty()) {
      return plain.expectation();
    }
    if (finding instanceof Finding.Named named && finding.code() == Code.STALE_SOLVE) {
      return staleSolve(named);
    }
    String template = catalog(finding.code()).template().replace("{cause}", words(finding.cause()));
    if (!(finding instanceof Finding.Named named)) return template;
    String message =
        template
            .replace("{member}", named.name())
            .replace("{type}", named.name())
            .replace("{name}", named.name());
    if (named.reason().isEmpty()) return message;
    String reason = named.reason();
    if (named.hasClassScanReason()) {
      reason = CLASS_RULE.matcher(reason).replaceAll(rule -> rule.group().replace('_', ' '));
    }
    return message.substring(0, message.length() - 1) + ": " + reason;
  }

  /// A stale run may be missing a solver, have multiple choices, or have no valid order.
  private static String staleSolve(Finding.Named finding) {
    if (finding.cause() == Cause.CYCLE) {
      return "The pending solves for " + finding.name() + " form a cycle of digest reads.";
    }
    return "The pending solves cannot run because "
        + words(finding.cause())
        + " for "
        + finding.name()
        + ".";
  }
}
