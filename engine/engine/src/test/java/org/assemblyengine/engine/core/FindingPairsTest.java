package org.assemblyengine.engine.core;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.MethodInvocationTree;
import com.sun.source.tree.NewClassTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/// Check constant pairs even on paths no fixture reaches. CodeCatalogTest checks the same
/// vocabulary against findings.json. Pairs computed at runtime still need the constructor check.
class FindingPairsTest {
  @Test
  void adjacentCodeAndCauseConstantsInCallsAgreeWithTheCatalog() throws IOException {
    var files = new ArrayList<Path>();
    for (Path root : List.of(Path.of("src/main/java"), Path.of("../cli/src/main/java"))) {
      try (var sources = Files.walk(root)) {
        sources.filter(path -> path.toString().endsWith(".java")).sorted().forEach(files::add);
      }
    }
    var compiler = ToolProvider.getSystemJavaCompiler();
    try (var manager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
      var task =
          (JavacTask)
              compiler.getTask(
                  null,
                  manager,
                  null,
                  List.of("-proc:none"),
                  null,
                  manager.getJavaFileObjectsFromPaths(files));
      var scanner = new Pairs();
      for (var unit : task.parse()) {
        scanner.scan(unit, unit.getSourceFile().getName());
      }
      assertTrue(scanner.checked > 0, "No constant code and cause pairs found");
    }
  }

  /// Inspect constructors and helper calls alike, without resolving or executing the source.
  private static final class Pairs extends TreeScanner<Void, String> {
    private int checked;

    @Override
    public Void visitNewClass(NewClassTree tree, String file) {
      check(tree.getArguments(), file);
      return super.visitNewClass(tree, file);
    }

    @Override
    public Void visitMethodInvocation(MethodInvocationTree tree, String file) {
      check(tree.getArguments(), file);
      return super.visitMethodInvocation(tree, file);
    }

    /// Only adjacent, explicitly qualified constants establish a pair without type resolution.
    private void check(List<? extends ExpressionTree> arguments, String file) {
      for (int i = 1; i < arguments.size(); i++) {
        if (arguments.get(i - 1) instanceof MemberSelectTree code
            && code.getExpression().toString().equals("Code")
            && arguments.get(i) instanceof MemberSelectTree cause
            && cause.getExpression().toString().equals("Cause")) {
          Code declared = Code.valueOf(code.getIdentifier().toString());
          Cause given = Cause.valueOf(cause.getIdentifier().toString());
          assertTrue(declared.causes().contains(given), file + ": " + code + " with " + cause);
          checked++;
        }
      }
    }
  }
}
