package org.assemblyengine.gates;

import com.google.errorprone.VisitorState;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.tools.javac.code.Symbol;
import javax.lang.model.element.ElementKind;

/// Recognizes the record constructors whose parameters mirror the record's components: the
/// canonical constructor, and an earlier constructor a record keeps after it gains a component.
final class RecordConstructors {
  private RecordConstructors() {}

  /// Whether the symbol is a record's canonical constructor.
  static boolean canonical(Symbol owner, VisitorState state) {
    if (!(owner instanceof Symbol.MethodSymbol method)
        || method.getKind() != ElementKind.CONSTRUCTOR
        || !(method.owner instanceof Symbol.ClassSymbol record)
        || record.getKind() != ElementKind.RECORD) {
      return false;
    }

    var components = record.getRecordComponents();
    var parameters = method.getParameters();
    if (components.size() != parameters.size()) {
      return false;
    }

    for (int i = 0; i < components.size(); i++) {
      if (!components.get(i).getSimpleName().equals(parameters.get(i).getSimpleName())
          || !ASTHelpers.isSameType(components.get(i).type, parameters.get(i).type, state)) {
        return false;
      }
    }
    return true;
  }

  /// Whether the constructor passes its parameters unchanged to the canonical constructor's
  /// matching leading positions, keeping the descriptor older callers link to.
  static boolean retained(Symbol owner, MethodTree constructor, VisitorState state) {
    if (!(owner instanceof Symbol.MethodSymbol method)
        || method.getKind() != ElementKind.CONSTRUCTOR
        || !(method.owner instanceof Symbol.ClassSymbol record)
        || record.getKind() != ElementKind.RECORD) {
      return false;
    }

    var components = record.getRecordComponents();
    var parameters = method.getParameters();
    if (parameters.size() >= components.size()) {
      return false;
    }

    var body = constructor.getBody();
    if (body == null
        || body.getStatements().isEmpty()
        || !(body.getStatements().getFirst() instanceof ExpressionStatementTree first)
        || !(first.getExpression() instanceof MethodInvocationTree call)
        || !canonical(ASTHelpers.getSymbol(call.getMethodSelect()), state)) {
      return false;
    }

    var arguments = call.getArguments().iterator();
    for (var parameter : parameters) {
      if (!arguments.hasNext()
          || ASTHelpers.getSymbol(ASTHelpers.stripParentheses(arguments.next())) != parameter
          || !ASTHelpers.isSameType(components.head.type, parameter.type, state)) {
        return false;
      }
      components = components.tail;
    }
    return true;
  }
}
