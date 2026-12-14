package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;
import static com.google.errorprone.matchers.Matchers.anyOf;
import static com.google.errorprone.matchers.Matchers.instanceMethod;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.MethodInvocationTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.matchers.Matcher;
import com.sun.source.tree.CatchTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MethodInvocationTree;

/// Refuses `Optional.orElse`, `orElseGet` and `Map.getOrDefault` inside a `catch` block, where a
/// default value would turn a failure into a plausible answer.
@BugPattern(
    summary =
        "A default value on an exception path hides the failure; propagate it or report a finding",
    severity = ERROR)
public final class OrElseOnExceptionPath extends BugChecker implements MethodInvocationTreeMatcher {
  private static final Matcher<ExpressionTree> DEFAULTING =
      anyOf(
          instanceMethod().onDescendantOf("java.util.Optional").namedAnyOf("orElse", "orElseGet"),
          instanceMethod().onDescendantOf("java.util.Map").named("getOrDefault"));

  @Override
  public Description matchMethodInvocation(MethodInvocationTree tree, VisitorState state) {
    if (!DEFAULTING.matches(tree, state)) {
      return Description.NO_MATCH;
    }
    // The nearest enclosing catch is the one the call recovers for.
    CatchTree enclosing = state.findEnclosing(CatchTree.class);
    return enclosing == null ? Description.NO_MATCH : describeMatch(tree);
  }
}
