package org.assemblyengine.build;

import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import javax.tools.ToolProvider;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks the engine's main-source package dependencies.
public abstract class PackageCycleCheck extends DefaultTask {
  /// The Java source files in the engine module.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getSources();

  /// Parses sources and reports package cycles with their source witnesses.
  @TaskAction
  public void check() throws IOException {
    var files = getSources().getFiles().stream().sorted().toList();
    if (files.isEmpty()) {
      throw new GradleException("packageCycleCheck: no Java source files");
    }

    var compiler = ToolProvider.getSystemJavaCompiler();
    try (var manager = compiler.getStandardFileManager(null, null, null)) {
      var task =
          (JavacTask)
              compiler.getTask(
                  null,
                  manager,
                  null,
                  List.of("-proc:none"),
                  null,
                  manager.getJavaFileObjectsFromFiles(files));
      var units = new ArrayList<CompilationUnitTree>();
      task.parse().forEach(units::add);

      var packages = new TreeSet<String>();
      var types = new TreeMap<String, String>();

      for (var unit : units) {
        if (unit.getPackageName() == null) continue;
        String source = unit.getPackageName().toString();
        packages.add(source);

        new TreeScanner<Void, String>() {
          @Override
          public Void visitClass(ClassTree tree, String owner) {
            if (tree.getSimpleName().isEmpty()) return super.visitClass(tree, owner);
            String name = owner + "." + tree.getSimpleName();
            types.put(name, source);
            return super.visitClass(tree, name);
          }
        }.scan(unit.getTypeDecls(), source);
      }

      var graph = new TreeMap<String, Map<String, String>>();
      for (var unit : units) {
        if (unit.getPackageName() == null) continue;
        String source = unit.getPackageName().toString();
        var edges = graph.computeIfAbsent(source, ignored -> new TreeMap<>());
        String file = unit.getSourceFile().getName();

        for (var imported : unit.getImports()) {
          String name = imported.getQualifiedIdentifier().toString();
          if (!imported.isStatic() && name.endsWith(".*")) {
            String target = name.substring(0, name.length() - 2);
            if (packages.contains(target) && !target.equals(source))
              edges.putIfAbsent(target, file + ": " + name);
          }
          addEdge(types, source, edges, name, file);
        }

        new TreeScanner<Void, Void>() {
          @Override
          public Void visitMemberSelect(MemberSelectTree tree, Void unused) {
            addEdge(types, source, edges, tree.toString(), file);
            return super.visitMemberSelect(tree, unused);
          }
        }.scan(unit, null);
      }

      var cycles = new ArrayList<String>();
      for (String start : packages) findCycles(start, start, graph, new ArrayList<>(), cycles);

      if (!cycles.isEmpty())
        throw new GradleException("packageCycleCheck: cycles:\n" + String.join("\n", cycles));
    }
  }

  private static void addEdge(
      Map<String, String> types,
      String source,
      Map<String, String> edges,
      String name,
      String file) {
    for (var type : types.entrySet()) {
      String target = type.getValue();
      if (!target.equals(source)
          && (name.equals(type.getKey()) || name.startsWith(type.getKey() + "."))) {
        edges.putIfAbsent(target, file + ": " + name);
      }
    }
  }

  private static void findCycles(
      String start,
      String current,
      Map<String, Map<String, String>> graph,
      List<String> path,
      List<String> cycles) {
    path.add(current);

    for (var edge : graph.getOrDefault(current, Map.of()).entrySet()) {
      String next = edge.getKey();

      if (next.equals(start)) {
        var witness = new ArrayList<String>();
        for (int i = 0; i < path.size(); i++) {
          String from = path.get(i);
          String to = i + 1 == path.size() ? start : path.get(i + 1);
          witness.add(from + " -> " + to + " (" + graph.get(from).get(to) + ")");
        }

        cycles.add(String.join("; ", witness));
      } else if (next.compareTo(start) > 0 && !path.contains(next)) {
        findCycles(start, next, graph, path, cycles);
      }
    }

    path.removeLast();
  }
}
