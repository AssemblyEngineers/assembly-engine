package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.SwitchExpressionTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.SwitchTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.CaseTree;
import com.sun.source.tree.DefaultCaseLabelTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.SwitchExpressionTree;
import com.sun.source.tree.SwitchTree;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Type;
import java.util.List;

/// Refuses a `default` label on a switch over an enum or a sealed type, so a new case is a compile
/// error at every switch that forgot it.
@BugPattern(
    summary = "A switch over an enum or sealed type must list every case and have no default",
    severity = ERROR)
public final class DefaultOnClosedSwitch extends BugChecker
    implements SwitchTreeMatcher, SwitchExpressionTreeMatcher {
  @Override
  public Description matchSwitch(SwitchTree tree, VisitorState state) {
    return check(tree.getExpression(), tree.getCases(), state);
  }

  @Override
  public Description matchSwitchExpression(SwitchExpressionTree tree, VisitorState state) {
    return check(tree.getExpression(), tree.getCases(), state);
  }

  private Description check(
      ExpressionTree selector, List<? extends CaseTree> cases, VisitorState state) {
    Type type = ASTHelpers.getType(selector);
    if (type == null || !isClosed(type)) {
      return Description.NO_MATCH;
    }

    for (CaseTree branch : cases) {
      boolean isDefault =
          branch.getLabels().stream().anyMatch(label -> label instanceof DefaultCaseLabelTree);
      if (isDefault) {
        return describeMatch(branch);
      }
    }
    return Description.NO_MATCH;
  }

  private static boolean isClosed(Type type) {
    Symbol symbol = type.tsym;
    return symbol != null
        && (symbol.getKind().name().equals("ENUM") || (symbol.flags() & Flags.SEALED) != 0);
  }
}
