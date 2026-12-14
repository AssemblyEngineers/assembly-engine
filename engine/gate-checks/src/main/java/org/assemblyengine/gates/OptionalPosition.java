package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.MethodTreeMatcher;
import com.google.errorprone.bugpatterns.BugChecker.VariableTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.VariableTree;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Type;
import javax.lang.model.element.ElementKind;

/// Restricts Optional to return types and record components, outside collection elements. A record
/// constructor that takes the types of the record's first components in order and delegates to the
/// canonical constructor may take them as parameters, so a record can gain a component and keep the
/// constructor older callers link to.
@BugPattern(summary = "Optional is not allowed in this position", severity = ERROR)
public final class OptionalPosition extends BugChecker
    implements VariableTreeMatcher, MethodTreeMatcher {
  @Override
  public Description matchVariable(VariableTree tree, VisitorState state) {
    Symbol.VarSymbol symbol = ASTHelpers.getSymbol(tree);
    if (symbol == null || symbol.type == null) {
      return Description.NO_MATCH;
    }

    if (containsCollectionElement(symbol.type, state)) {
      return describeMatch(tree);
    }

    var parent = state.getPath().getParentPath().getLeaf();
    boolean parameter =
        symbol.getKind() == ElementKind.PARAMETER
            && !(parent instanceof LambdaExpressionTree)
            && !RecordConstructors.canonical(symbol.owner, state)
            && !(parent instanceof MethodTree constructor
                && RecordConstructors.retained(symbol.owner, constructor, state));
    boolean field = symbol.getKind() == ElementKind.FIELD && (symbol.flags() & Flags.RECORD) == 0;
    return (parameter || field) && isOptional(symbol.type)
        ? describeMatch(tree)
        : Description.NO_MATCH;
  }

  @Override
  public Description matchMethod(MethodTree tree, VisitorState state) {
    Symbol.MethodSymbol method = ASTHelpers.getSymbol(tree);
    return method != null && containsCollectionElement(method.getReturnType(), state)
        ? describeMatch(tree)
        : Description.NO_MATCH;
  }

  private static boolean containsCollectionElement(Type type, VisitorState state) {
    if (type == null) {
      return false;
    }

    if (type instanceof Type.WildcardType wildcard) {
      return containsCollectionElement(wildcard.type, state);
    }
    if (type instanceof Type.ArrayType array) {
      return containsCollectionElement(array.elemtype, state);
    }

    Type collection = state.getTypeFromString("java.util.Collection");
    Type map = state.getTypeFromString("java.util.Map");
    Type collectionType =
        collection == null ? null : state.getTypes().asSuper(type, collection.tsym);
    Type mapType = map == null ? null : state.getTypes().asSuper(type, map.tsym);
    if (hasOptionalArgument(collectionType) || hasOptionalArgument(mapType)) {
      return true;
    }

    for (Type argument : type.getTypeArguments()) {
      if (containsCollectionElement(argument, state)) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasOptionalArgument(Type type) {
    if (type == null) {
      return false;
    }
    for (Type argument : type.getTypeArguments()) {
      if (containsOptional(argument)) {
        return true;
      }
    }
    return false;
  }

  private static boolean containsOptional(Type type) {
    if (type instanceof Type.WildcardType wildcard) {
      return containsOptional(wildcard.type);
    }
    if (type instanceof Type.ArrayType array) {
      return containsOptional(array.elemtype);
    }
    if (isOptional(type)) {
      return true;
    }
    for (Type argument : type.getTypeArguments()) {
      if (containsOptional(argument)) {
        return true;
      }
    }
    return false;
  }

  private static boolean isOptional(Type type) {
    return type != null
        && type.tsym != null
        && type.tsym.getQualifiedName().contentEquals("java.util.Optional");
  }
}
