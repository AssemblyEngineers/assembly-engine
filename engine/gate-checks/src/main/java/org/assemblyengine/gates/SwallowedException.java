package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.CatchTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.StatementTree;
import java.util.List;

/// Refuses a `catch` clause that is empty or only returns a literal, which discards the failure.
@BugPattern(
    summary =
        "A catch clause must not discard the failure: rethrow, wrap with the cause, or handle it",
    severity = ERROR)
public final class SwallowedException extends BugChecker implements CatchTreeMatcher {
  @Override
  public Description matchCatch(CatchTree tree, VisitorState state) {
    List<? extends StatementTree> body = tree.getBlock().getStatements();

    if (body.isEmpty()) {
      return describeMatch(tree);
    }
    if (body.size() == 1 && body.getFirst() instanceof ReturnTree returned) {
      boolean literal =
          returned.getExpression() == null || returned.getExpression() instanceof LiteralTree;
      return literal ? describeMatch(tree) : Description.NO_MATCH;
    }
    return Description.NO_MATCH;
  }
}
