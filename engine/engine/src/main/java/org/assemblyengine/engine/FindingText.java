package org.assemblyengine.engine;

import java.util.List;
import org.assemblyengine.engine.core.FindingCatalog;
import org.assemblyengine.engine.core.ScalarText;
import org.assemblyengine.engine.editor.Explanation;

/// The one-line heading and first action shared by the terminal and saved-input requests. The
/// action has more than one line only when its example does.
public record FindingText(String code, String message, String help) {
  /// Preserve the explanation's code and escape its summary and first applicable step.
  public static FindingText of(Explanation explanation) {
    return new FindingText(
        explanation.finding().code().text(), printable(explanation.summary()), help(explanation));
  }

  /// Prefer the editor's first step and its example to the title of a suggested edit.
  private static String help(Explanation explanation) {
    String instruction;
    if (!explanation.steps().isEmpty()) {
      var step = explanation.steps().getFirst();
      instruction =
          printable(step.text()) + step.example().map(FindingText::besideOrBelow).orElse("");
    } else if (!explanation.fixes().isEmpty()) {
      instruction = printable(explanation.fixes().getFirst().title());
    } else {
      return "";
    }
    return FindingCatalog.boundedStep(explanation.finding().code(), instruction);
  }

  /// An example of one line ends the sentence before it. A longer one starts below, because a
  /// person copies its lines. Only the line breaks of an example are kept: in any other text a
  /// break could come from a name or a path and pass for a line of the finding.
  private static String besideOrBelow(String example) {
    List<String> lines = example.lines().map(FindingText::printable).toList();
    return (lines.size() > 1 ? "\n" : " ") + String.join("\n", lines);
  }

  /// Escape controls before counting words or giving the text to a client.
  public static String printable(String text) {
    return ScalarText.printable(text);
  }

  /// Escape controls and Unicode line and direction controls in untrusted terminal text.
  public static boolean escaped(int point) {
    return ScalarText.escaped(point);
  }
}
