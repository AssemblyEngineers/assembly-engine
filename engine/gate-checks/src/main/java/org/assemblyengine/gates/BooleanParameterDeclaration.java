package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.MethodTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.MethodTree;
import com.sun.tools.javac.api.JavacTrees;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.TypeTag;

/// Refuses behavioral boolean parameters while allowing record data and external signatures. A
/// record's earlier constructor, kept after the record gains a component, carries record data too.
@BugPattern(summary = "Ordinary declarations must not have boolean parameters", severity = ERROR)
public final class BooleanParameterDeclaration extends BugChecker implements MethodTreeMatcher {
  @Override
  public Description matchMethod(MethodTree tree, VisitorState state) {
    Symbol.MethodSymbol method = ASTHelpers.getSymbol(tree);
    if (method == null
        || RecordConstructors.canonical(method, state)
        || RecordConstructors.retained(method, tree, state)
        || externalOverride(method, state)) {
      return Description.NO_MATCH;
    }

    for (var parameter : tree.getParameters()) {
      var symbol = ASTHelpers.getSymbol(parameter);
      if (symbol != null && symbol.type.hasTag(TypeTag.BOOLEAN)) {
        state.reportMatch(describeMatch(parameter));
      }
    }
    return Description.NO_MATCH;
  }

  private static boolean externalOverride(Symbol.MethodSymbol method, VisitorState state) {
    for (Symbol.MethodSymbol overridden : ASTHelpers.findSuperMethods(method, state.getTypes())) {
      String owner = overridden.owner.getQualifiedName().toString();
      if (!owner.startsWith("org.assemblyengine.")
          && JavacTrees.instance(state.context).getPath(overridden) == null) {
        return true;
      }
    }
    return false;
  }
}
