package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.CompilationUnitTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ErrorProneToken;
import com.google.errorprone.util.ErrorProneTokens;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.Tree;
import com.google.errorprone.util.ErrorProneComment;
import com.google.errorprone.util.ErrorProneComment.ErrorProneCommentStyle;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.util.JCDiagnostic.DiagnosticPosition;
import com.sun.tools.javac.tree.EndPosTable;

/// Refuses the `/** ... */` comment form anywhere in source; documentation is written as `///`
/// markdown.
@BugPattern(
    summary = "Write documentation as markdown with /// lines, not as a /** */ block",
    severity = ERROR)
public final class BlockDocComment extends BugChecker implements CompilationUnitTreeMatcher {
  @Override
  public Description matchCompilationUnit(CompilationUnitTree tree, VisitorState state) {
    String source = state.getSourceCode().toString();

    for (ErrorProneToken token : ErrorProneTokens.getTokens(source, state.context)) {
      for (ErrorProneComment comment : token.comments()) {
        if (comment.getStyle() == ErrorProneCommentStyle.JAVADOC_BLOCK) {
          state.reportMatch(buildDescription(at(comment.getSourcePos(0), tree)).build());
        }
      }
    }
    return Description.NO_MATCH;
  }

  private static DiagnosticPosition at(int offset, Tree tree) {
    return new DiagnosticPosition() {
      @Override
      public JCTree getTree() {
        return (JCTree) tree;
      }

      @Override
      public int getStartPosition() {
        return offset;
      }

      @Override
      public int getPreferredPosition() {
        return offset;
      }

      @Override
      public int getEndPosition(EndPosTable endPosTable) {
        return offset;
      }
    };
  }
}
