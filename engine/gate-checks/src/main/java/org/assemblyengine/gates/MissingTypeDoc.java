package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.ClassTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.sun.source.doctree.DocCommentTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.util.TreePath;
import com.sun.tools.javac.api.JavacTrees;

/// Requires a doc comment on every class, interface, record and enum, at any visibility. Javac's
/// own doclint cannot express this: its missing-comment group is tied to visibility and demands
/// tags that a comment here leaves out when its sentence already says it.
@BugPattern(summary = "Every type needs a doc comment", severity = ERROR)
public final class MissingTypeDoc extends BugChecker implements ClassTreeMatcher {
  @Override
  public Description matchClass(ClassTree tree, VisitorState state) {
    // Anonymous classes have no declaration to describe.
    if (tree.getSimpleName().isEmpty() || hasDoc(state.getPath(), state)) {
      return Description.NO_MATCH;
    }
    return describeMatch(tree);
  }

  private static boolean hasDoc(TreePath path, VisitorState state) {
    DocCommentTree doc = JavacTrees.instance(state.context).getDocCommentTree(path);
    return doc != null && !doc.getFullBody().isEmpty();
  }
}
