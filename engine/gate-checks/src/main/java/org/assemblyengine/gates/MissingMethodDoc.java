package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.MethodTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.TreePath;
import com.sun.tools.javac.api.JavacTrees;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.Symbol.MethodSymbol;
import javax.lang.model.element.Modifier;

/// Requires a doc comment on every public method and on every method longer than five lines.
/// Overrides, generated constructors and short compact record constructors are exempt.
@BugPattern(
    summary = "Every public method and every method over five lines needs a doc comment",
    severity = ERROR)
public final class MissingMethodDoc extends BugChecker implements MethodTreeMatcher {
  private static final int LONG_METHOD_LINES = 5;

  @Override
  public Description matchMethod(MethodTree tree, VisitorState state) {
    MethodSymbol symbol = ASTHelpers.getSymbol(tree);
    boolean compact = (symbol.flags() & Flags.COMPACT_RECORD_CONSTRUCTOR) != 0;
    boolean exempt =
        ASTHelpers.isGeneratedConstructor(tree)
            || ASTHelpers.hasAnnotation(symbol, "java.lang.Override", state)
            || (compact && !isLong(tree, state));
    if (exempt) {
      return Description.NO_MATCH;
    }

    boolean required = symbol.getModifiers().contains(Modifier.PUBLIC) || isLong(tree, state);
    if (!required || hasDoc(state.getPath(), state)) {
      return Description.NO_MATCH;
    }
    return describeMatch(tree);
  }

  private static boolean isLong(MethodTree tree, VisitorState state) {
    int start = ASTHelpers.getStartPosition(tree);
    int end = state.getEndPosition(tree);
    if (start < 0 || end < 0) {
      return false;
    }

    String text = state.getSourceCode().subSequence(start, end).toString();
    return text.lines().count() > LONG_METHOD_LINES;
  }

  private static boolean hasDoc(TreePath path, VisitorState state) {
    DocCommentTree doc = JavacTrees.instance(state.context).getDocCommentTree(path);
    return doc != null && !doc.getFullBody().isEmpty();
  }
}
