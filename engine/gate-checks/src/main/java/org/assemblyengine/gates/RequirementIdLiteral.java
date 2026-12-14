package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.LiteralTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.sun.source.tree.LiteralTree;
import java.util.regex.Pattern;

/// Keeps requirement ids out of the text of the product: a string literal that holds an id of the
/// form `R-AREA-n`, `QG-n` or `QS-n` reaches a person or a file the program writes, and the ids
/// belong to the contracts and to the fixtures that verify them. Comments are checked by the
/// comment citation gate instead.
@BugPattern(
    summary = "A requirement id does not belong in the text a product module writes",
    severity = ERROR)
public final class RequirementIdLiteral extends BugChecker implements LiteralTreeMatcher {
  private static final Pattern ID =
      Pattern.compile("\\b(R-[A-Z]+-[1-9][0-9]*|Q[GS]-[1-9][0-9]*)\\b");

  @Override
  public Description matchLiteral(LiteralTree tree, VisitorState state) {
    return tree.getValue() instanceof String text && ID.matcher(text).find()
        ? describeMatch(tree)
        : Description.NO_MATCH;
  }
}
