package org.assemblyengine.cli;

import java.util.LinkedHashSet;
import java.util.Set;
import org.assemblyengine.engine.FindingContext;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.Explanation;
import org.jspecify.annotations.Nullable;

/// Plain finding output. Only the primary point and related ranges supplied by the engine are
/// marked. A missing source still leaves its location and the explanation visible.
final class TerminalText {
  // One command can capture several sources and print several lists of findings.
  private final Set<String> shown = new LinkedHashSet<>();

  /// Write the heading in both forms and the evidence only in full text.
  String render(TerminalFindings.Explained finding, Rendering rendering) {
    boolean shortForm = rendering == Rendering.SHORT;
    var explanation = finding.explanation();
    var place = explanation.finding().place();
    String location =
        switch (place) {
          case Place.None _ -> "";
          case Place.WholeFile file -> Lines.printable(file.path());
          case Place.Position point -> location(point.path(), point.line(), point.column());
        };
    var text =
        new StringBuilder(finding.standing())
            .append('[')
            .append(explanation.finding().code().text())
            .append(']');
    if (shortForm && !location.isEmpty()) text.append(" at ").append(location);
    text.append(": ").append(Lines.printable(explanation.summary())).append('\n');
    if (shortForm) return text.toString();

    int gutter = gutter(finding.context(), explanation);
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
    for (var related : explanation.related()) {
      related(text, gutter, finding.context(), related);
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
    String instruction = help(explanation);
    if (!instruction.isEmpty() && shown.add(instruction)) {
      text.append("  = help: ").append(instruction).append('\n');
    }
    return text.toString();
  }

  /// Align every excerpt to the widest line number.
  private static int gutter(FindingContext context, Explanation explanation) {
    int largest = explanation.finding().place() instanceof Place.Position point ? point.line() : 1;
    for (var related : explanation.related()) {
      var range = related.range();
      largest = Math.max(largest, context.position(range.path(), range.start()).line());
    }
    return Integer.toString(largest).length();
  }

  private static String location(String path, int line, int column) {
    return Lines.printable(path) + ":" + line + ":" + column;
  }

  /// A related range can cross files and lines. Mark its first line.
  private static void related(
      StringBuilder text, int gutter, FindingContext context, Explanation.Related related) {
    var range = related.range();
    var start = context.position(range.path(), range.start());
    var end = context.position(range.path(), range.end());
    text.append(" --> ")
        .append(location(range.path(), start.line(), start.column()))
        .append(": ")
        .append(Lines.printable(related.message()))
        .append('\n');
    excerpt(
        text,
        gutter,
        context.line(range.path(), start.line()).orElse(null),
        start.line(),
        start.column(),
        start.line() == end.line() ? end.column() : Integer.MAX_VALUE,
        "-");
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

  /// Prefer the editor's first step and its example to the title of a suggested edit.
  private static String help(Explanation explanation) {
    String instruction;
    if (!explanation.steps().isEmpty()) {
      var step = explanation.steps().getFirst();
      instruction = step.text() + step.example().map(example -> " " + example).orElse("");
    } else if (!explanation.fixes().isEmpty()) {
      instruction = explanation.fixes().getFirst().title();
    } else {
      return "";
    }
    return FindingCatalog.boundedStep(explanation.finding().code(), Lines.printable(instruction));
  }
}
