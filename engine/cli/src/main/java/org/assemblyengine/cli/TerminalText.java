package org.assemblyengine.cli;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.FindingText;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.Explanation;
import org.jspecify.annotations.Nullable;

/// Plain finding output. Only the primary and related ranges supplied by the engine are marked. A
/// missing source still leaves its location and the explanation visible.
final class TerminalText {
  // One command can capture several sources and print several lists of findings.
  private final Set<String> shown = new LinkedHashSet<>();

  /// Write the heading in both forms and the evidence only in full text.
  String render(TerminalFindings.Explained finding, Rendering rendering) {
    boolean shortForm = rendering == Rendering.SHORT;
    var explanation = finding.explanation();
    var heading = FindingText.of(explanation);
    var place = explanation.finding().place();
    var context = finding.context();
    String location =
        explanation
            .primary()
            .map(primary -> {
              var range = primary.range();
              var start = context.position(range.path(), range.start());
              return location(range.path(), start.line(), start.column());
            })
            .orElseGet(() ->
                switch (place) {
                  case Place.None _ -> "";
                  case Place.WholeFile file -> Lines.printable(file.path());
                  case Place.Position point -> location(point.path(), point.line(), point.column());
                });
    var text = new StringBuilder(finding.standing()).append('[').append(heading.code()).append(']');
    if (shortForm && !location.isEmpty()) text.append(" at ").append(location);
    text.append(": ").append(heading.message()).append('\n');
    if (shortForm) return text.toString();

    int gutter = gutter(context, explanation);
    if (explanation.primary().isPresent()) {
      var primary = explanation.primary().orElseThrow();
      String label = primary.message().equals(explanation.summary()) ? "" : primary.message();
      mark(text, gutter, context, primary, label, "^");
    } else {
      if (!location.isEmpty()) text.append(" --> ").append(location).append('\n');
      if (place instanceof Place.Position point) {
        excerpt(
            text,
            gutter,
            finding.source().orElse(null),
            point.line(),
            point.column(),
            point.column(),
            "^");
      }
    }
    for (var related : explanation.related()) {
      mark(text, gutter, context, related, related.message(), "-");
    }
    for (var fact : explanation.facts()) {
      String label = fact.name().replace('_', ' ');
      text.append("  = note: ")
          .append(Character.toUpperCase(label.charAt(0)))
          .append(label.substring(1))
          .append(' ')
          .append(Lines.printable(fact.value()))
          .append('\n');
    }
    String instruction = help(explanation, heading.help());
    if (!instruction.isEmpty() && shown.add(instruction)) {
      text.append(helpLine(instruction));
    }
    return text.toString();
  }

  /// The first offered repair carries its own confidence, independently of ordering.
  private static String help(Explanation explanation, String instruction) {
    if (explanation.fixes().isEmpty()) return instruction;
    var sure = explanation.fixes().getFirst().sure();
    if (sure.isEmpty()) return instruction;
    String prefix =
        sure.orElseThrow().equals("certain")
            ? "Certain fix. "
            : "Likely fix. Check before applying. ";
    return FindingCatalog.boundedStep(explanation.finding().code(), prefix + instruction);
  }

  /// A refused command line in the layout of a finding with no place: the heading and, outside the
  /// short form, a line for each instruction. The texts are printed as given, so whoever writes
  /// them escapes what they quote.
  static String refused(String code, String heading, List<String> help, Rendering rendering) {
    var text = new StringBuilder("error[").append(code).append("]: ").append(heading).append('\n');
    if (rendering == Rendering.SHORT) return text.toString();
    for (String instruction : help) {
      text.append(helpLine(instruction));
    }
    return text.toString();
  }

  /// The lines of an example stand under the instruction, so none of them reads as a new part of
  /// the finding.
  private static String helpLine(String instruction) {
    return "  = help: " + instruction.replaceAll("\n(?!\n)", "\n" + " ".repeat(10)) + "\n";
  }

  /// Align every excerpt to the widest line number.
  private static int gutter(FindingContext context, Explanation explanation) {
    int largest = explanation.finding().place() instanceof Place.Position point ? point.line() : 1;
    if (explanation.primary().isPresent()) {
      var range = explanation.primary().orElseThrow().range();
      largest = context.position(range.path(), range.start()).line();
    }
    for (var related : explanation.related()) {
      var range = related.range();
      largest = Math.max(largest, context.position(range.path(), range.start()).line());
    }
    return Integer.toString(largest).length();
  }

  private static String location(String path, int line, int column) {
    return Lines.printable(path) + ":" + line + ":" + column;
  }

  /// Show a multiline range's first line and its exclusive end.
  private static void mark(
      StringBuilder text,
      int gutter,
      FindingContext context,
      Explanation.Related place,
      String label,
      String mark) {
    var range = place.range();
    var start = context.position(range.path(), range.start());
    var end = context.position(range.path(), range.end());
    text.append(" --> ").append(location(range.path(), start.line(), start.column()));
    if (start.line() != end.line()) {
      text.append(" to ").append(end.line()).append(':').append(end.column());
    }
    if (!label.isEmpty()) text.append(": ").append(Lines.printable(label));
    text.append('\n');
    excerpt(
        text,
        gutter,
        context.line(range.path(), start.line()).orElse(null),
        start.line(),
        start.column(),
        start.line() == end.line() ? end.column() : Integer.MAX_VALUE,
        mark);
  }

  /// The gutter and mark share the displayed width of the escaped, clipped source.
  private static void excerpt(
      StringBuilder text,
      int gutter,
      @Nullable String line,
      int number,
      int column,
      int end,
      String mark) {
    if (line == null) return;
    var window = TerminalColumns.show(line, column, end);
    String numberText = Integer.toString(number);
    String indent = " ".repeat(gutter);
    text.append(indent)
        .append(" |\n")
        .append(" ".repeat(gutter - numberText.length()))
        .append(numberText)
        .append(" | ")
        .append(window.text())
        .append('\n')
        .append(indent)
        .append(" | ")
        .append(" ".repeat(window.offset()))
        .append(mark.repeat(window.width()))
        .append('\n');
  }
}
