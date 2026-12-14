package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.CatchTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.Tree;
import com.sun.source.tree.UnionTypeTree;
import java.util.List;
import java.util.Set;

/// Refuses a `catch` clause that names `Exception`, `RuntimeException` or `Throwable`.
@BugPattern(
    summary =
        "Catching Exception, RuntimeException or Throwable hides faults; catch the specific type",
    severity = ERROR)
public final class BroadCatch extends BugChecker implements CatchTreeMatcher {
  private static final Set<String> BROAD =
      Set.of("java.lang.Exception", "java.lang.RuntimeException", "java.lang.Throwable");

  @Override
  public Description matchCatch(CatchTree tree, VisitorState state) {
    Tree typeTree = tree.getParameter().getType();
    List<? extends Tree> alternatives =
        typeTree instanceof UnionTypeTree union ? union.getTypeAlternatives() : List.of(typeTree);

    for (Tree alternative : alternatives) {
      var type = com.google.errorprone.util.ASTHelpers.getType(alternative);
      if (type != null && BROAD.contains(type.tsym.getQualifiedName().toString())) {
        return describeMatch(alternative);
      }
    }
    return Description.NO_MATCH;
  }
}
