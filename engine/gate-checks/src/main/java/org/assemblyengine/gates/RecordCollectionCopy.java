package org.assemblyengine.gates;

import static com.google.errorprone.BugPattern.SeverityLevel.ERROR;

import com.google.errorprone.BugPattern;
import com.google.errorprone.VisitorState;
import com.google.errorprone.bugpatterns.BugChecker;
import com.google.errorprone.bugpatterns.BugChecker.ClassTreeMatcher;
import com.google.errorprone.matchers.Description;
import com.google.errorprone.util.ASTHelpers;
import com.sun.source.tree.AssignmentTree;
import com.sun.source.tree.BlockTree;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.ExpressionStatementTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LambdaExpressionTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.tree.ReturnTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.TreeScanner;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.Symbol;
import com.sun.tools.javac.code.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javax.lang.model.element.ElementKind;
import javax.lang.model.element.ModuleElement;

/// Requires the public records of exported packages to copy their collection components in the
/// canonical constructor and to expose them unchanged. The rule is read from the record's own
/// source: the last assignment to each collection component is a top-level statement of the
/// constructor, and its value is `List.copyOf`, `Set.copyOf`, `Map.copyOf`, a stream `toList`, or a
/// `Collections.unmodifiable...` wrapper around a new JDK collection. The canonical JSON module can
/// also use its two immutable copies that carry a checked depth. A constructor body with a `return`
/// is refused, since the last assignment in source order may not be the one that runs. An accessor
/// of such a component is exactly `return field;`. Records of other packages, and records that are
/// not public, are not checked.
@BugPattern(
    summary = "Record collection components need a defensive copy and immutable exposure",
    severity = ERROR)
public final class RecordCollectionCopy extends BugChecker implements ClassTreeMatcher {
  private static final Set<String> COPY_OWNERS =
      Set.of("java.util.List", "java.util.Set", "java.util.Map");
  private static final Set<String> STORAGE =
      Set.of(
          "java.util.ArrayList",
          "java.util.LinkedList",
          "java.util.TreeMap",
          "java.util.TreeSet",
          "java.util.LinkedHashMap",
          "java.util.LinkedHashSet",
          "java.util.HashMap",
          "java.util.HashSet",
          "java.util.ArrayDeque");

  @Override
  public Description matchClass(ClassTree tree, VisitorState state) {
    var record = ASTHelpers.getSymbol(tree);
    if (record == null || record.getKind() != ElementKind.RECORD || !exported(record, state)) {
      return Description.NO_MATCH;
    }

    var components =
        record.getRecordComponents().stream()
            .filter(component -> collection(component.type, state))
            .toList();

    for (Tree member : tree.getMembers()) {
      if (!(member instanceof MethodTree method)) {
        continue;
      }

      var symbol = ASTHelpers.getSymbol(method);
      if (canonical(symbol, record, state)) {
        checkConstructor(method, symbol, record, components, state);
      } else if (symbol != null && symbol.getParameters().isEmpty()) {
        components.stream()
            .filter(component -> component.name.equals(symbol.name))
            .findFirst()
            .filter(component -> !returnsField(method, field(record, component)))
            .ifPresent(_ -> state.reportMatch(describeMatch(method)));
      }
    }
    return Description.NO_MATCH;
  }

  /// Reports each collection component the canonical constructor does not copy as its last
  /// assignment.
  private void checkConstructor(
      MethodTree constructor,
      Symbol.MethodSymbol symbol,
      Symbol.ClassSymbol record,
      List<? extends Symbol.RecordComponent> components,
      VisitorState state) {
    boolean compact = (symbol.flags() & Flags.COMPACT_RECORD_CONSTRUCTOR) != 0;
    for (var component : components) {
      Symbol target =
          compact
              ? symbol.getParameters().stream()
                  .filter(parameter -> parameter.name.equals(component.name))
                  .findFirst()
                  .orElseThrow()
              : field(record, component);
      if (!copiedLast(constructor.getBody(), target, state)) {
        state.reportMatch(
            buildDescription(constructor)
                .setMessage(
                    "Record collection '"
                        + component.name
                        + "' must be copied by its last assignment, a top-level statement of the"
                        + " canonical constructor")
                .build());
      }
    }
  }

  /// A record is on the exported surface when it and every type around it is public and its package
  /// is exported to all modules. Code without a module descriptor exports every package.
  private static boolean exported(Symbol.ClassSymbol record, VisitorState state) {
    for (Symbol type = record; type instanceof Symbol.ClassSymbol; type = type.owner) {
      if ((type.flags() & Flags.PUBLIC) == 0) {
        return false;
      }
    }

    var module = state.getElements().getModuleOf(record);
    if (module == null || module.isUnnamed()) {
      return true;
    }

    var packageName = state.getElements().getPackageOf(record).getQualifiedName();
    return module.getDirectives().stream()
        .filter(ModuleElement.ExportsDirective.class::isInstance)
        .map(ModuleElement.ExportsDirective.class::cast)
        .anyMatch(directive ->
            directive.getTargetModules() == null
                && directive.getPackage().getQualifiedName().contentEquals(packageName));
  }

  private static boolean canonical(
      Symbol.MethodSymbol method, Symbol.ClassSymbol record, VisitorState state) {
    if (method == null
        || !method.isConstructor()
        || method.getParameters().size() != record.getRecordComponents().size()) {
      return false;
    }

    for (int index = 0; index < method.getParameters().size(); index++) {
      var parameter = method.getParameters().get(index);
      var component = record.getRecordComponents().get(index);
      if (!parameter.name.equals(component.name)
          || !ASTHelpers.isSameType(parameter.type, component.type, state)) {
        return false;
      }
    }
    return true;
  }

  private static boolean collection(Type type, VisitorState state) {
    if (type == null) {
      return false;
    }
    for (String name : List.of("java.util.Collection", "java.util.Map")) {
      Type parent = state.getTypeFromString(name);
      if (parent != null && state.getTypes().asSuper(type, parent.tsym) != null) {
        return true;
      }
    }
    return false;
  }

  private static Symbol field(Symbol.ClassSymbol record, Symbol.RecordComponent component) {
    for (Symbol member : record.members().getSymbolsByName(component.name)) {
      if (member.getKind() == ElementKind.FIELD && !member.isStatic()) {
        return member;
      }
    }
    throw new IllegalStateException("record component has no field: " + component.name);
  }

  /// Whether the body has a `return` of its own. It makes the last assignment in source order not
  /// the last to run. Lambdas and nested classes have returns of their own and are not read.
  private static boolean returns(BlockTree body) {
    Boolean found =
        new TreeScanner<Boolean, Void>() {
          @Override
          public Boolean visitReturn(ReturnTree tree, Void unused) {
            return true;
          }

          @Override
          public Boolean visitLambdaExpression(LambdaExpressionTree tree, Void unused) {
            return false;
          }

          @Override
          public Boolean visitClass(ClassTree tree, Void unused) {
            return false;
          }

          @Override
          public Boolean reduce(Boolean first, Boolean second) {
            return Boolean.TRUE.equals(first) || Boolean.TRUE.equals(second);
          }
        }.scan(body, null);
    return Boolean.TRUE.equals(found);
  }

  /// Whether the last assignment to the target, in source order, is a statement of the body itself,
  /// not nested in a branch, and assigns a copy.
  private static boolean copiedLast(BlockTree body, Symbol target, VisitorState state) {
    var assignments = new ArrayList<AssignmentTree>();
    new TreeScanner<Void, Void>() {
      @Override
      public Void visitAssignment(AssignmentTree tree, Void unused) {
        super.visitAssignment(tree, unused);
        if (ASTHelpers.getSymbol(tree.getVariable()) == target) {
          assignments.add(tree);
        }
        return null;
      }
    }.scan(body, null);

    if (assignments.isEmpty() || returns(body)) {
      return false;
    }

    var last = assignments.getLast();
    return body.getStatements().stream()
            .anyMatch(statement ->
                statement instanceof ExpressionStatementTree expression
                    && expression.getExpression() == last)
        && copy(last.getExpression(), state);
  }

  /// Whether the expression is one of the calls that yields a collection nothing else holds.
  private static boolean copy(ExpressionTree expression, VisitorState state) {
    if (!(expression instanceof MethodInvocationTree call)) {
      return false;
    }

    var method = ASTHelpers.getSymbol(call);
    if (method == null) {
      return false;
    }

    String owner = method.owner.getQualifiedName().toString();
    String name = method.name.toString();
    return COPY_OWNERS.contains(owner) && name.equals("copyOf")
        || jsonCopy(method, state)
        || owner.equals("java.util.stream.Stream") && name.equals("toList")
        || owner.equals("java.util.Collections")
            && name.startsWith("unmodifiable")
            && call.getArguments().getFirst() instanceof NewClassTree created
            && createsStorage(created);
  }

  /// The two private JSON collection types take defensive copies and retain their checked depth. A
  /// JDK copy would discard that depth. Only their exact factories in the defining module qualify.
  private static boolean jsonCopy(Symbol.MethodSymbol method, VisitorState state) {
    String json = "org.assemblyengine.canonical.json";
    String owner = method.owner.getQualifiedName().toString();
    String parameter =
        switch (owner) {
          case "org.assemblyengine.canonical.json.Nesting.Elements" ->
              "java.util.List<org.assemblyengine.canonical.json.JsonValue>";
          case "org.assemblyengine.canonical.json.Nesting.Members" ->
              "java.util.Map<java.lang.String,org.assemblyengine.canonical.json.JsonValue>";
          default -> "";
        };
    if (parameter.isEmpty()) return false;
    var module = state.getElements().getModuleOf(method.owner);
    return module != null
        && module.getQualifiedName().contentEquals(json)
        && (method.owner.flags() & Flags.FINAL) != 0
        && (method.flags() & Flags.STATIC) != 0
        && method.name.contentEquals("copyOf")
        && method.getParameters().size() == 1
        && method.getParameters().getFirst().asType().toString().equals(parameter)
        && method.getReturnType().tsym == method.owner;
  }

  private static boolean createsStorage(NewClassTree created) {
    Type type = ASTHelpers.getType(created);
    return type != null && STORAGE.contains(type.tsym.getQualifiedName().toString());
  }

  private static boolean returnsField(MethodTree accessor, Symbol field) {
    var statements =
        accessor.getBody() == null ? List.<Tree>of() : accessor.getBody().getStatements();
    return statements.size() == 1
        && statements.getFirst() instanceof ReturnTree returned
        && returned.getExpression() != null
        && ASTHelpers.getSymbol(returned.getExpression()) == field;
  }
}
