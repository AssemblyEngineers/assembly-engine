package org.assemblyengine.build.modules;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assemblyengine.build.findings.Finding;

/// The module table: which engine modules may depend on which, and the checks that hold a build to
/// it. The file has one line per module, `name: dependency dependency`, with `#` comments.
final class ModuleTable {
  static final String MODULE_PREFIX = "org.assemblyengine.";

  private static final List<String> GAME_GROUPS =
      List.of(
          "net.minecraft",
          "net.fabricmc",
          "com.mojang",
          "net.minecraftforge",
          "net.neoforged",
          "org.spongepowered");
  private static final Pattern REQUIRES =
      Pattern.compile("\\brequires\\s+(?:(?:static|transitive)\\s+)*([\\w.]+)\\s*;");

  private final Map<String, Set<String>> edges;

  private ModuleTable(Map<String, Set<String>> edges) {
    this.edges = edges;
  }

  /// Parses the table file's text.
  static ModuleTable parse(String text) {
    var edges = new LinkedHashMap<String, Set<String>>();
    for (String raw : text.lines().toList()) {
      String line = raw.replaceFirst("#.*$", "").strip();
      if (line.isEmpty()) {
        continue;
      }

      int colon = line.indexOf(':');
      if (colon < 0) {
        throw new IllegalArgumentException("module table line has no colon: " + raw);
      }

      String name = line.substring(0, colon).strip();
      String rest = line.substring(colon + 1).strip();
      var dependencies = new LinkedHashSet<String>();
      if (!rest.isEmpty()) {
        dependencies.addAll(List.of(rest.split("\\s+")));
      }

      edges.put(name, dependencies);
    }

    return new ModuleTable(edges);
  }

  /// The names the table lists, in file order.
  Set<String> modules() {
    return edges.keySet();
  }

  /// The `module-info` name a project has: the prefix plus the project name with dots for hyphens.
  static String moduleName(String project) {
    return MODULE_PREFIX + project.replace('-', '.');
  }

  /// Checks the dependency edges and coordinates of one module.
  List<Finding> check(ModuleFacts facts) {
    var findings = new ArrayList<Finding>();
    String where = facts.module();
    Set<String> allowed = edges.get(where);

    if (allowed == null) {
      findings.add(new Finding(where, 0, "module is not listed in the module table"));
      return findings;
    }

    for (String edge : facts.mainProjectEdges()) {
      if (!allowed.contains(edge)) {
        findings.add(
            new Finding(
                where, 0, "depends on " + edge + ", which the module table does not allow"));
      }
    }

    for (String edge : facts.testProjectEdges()) {
      // An edge already refused for main code is not reported a second time for tests.
      if (!allowed.contains(edge) && !facts.mainProjectEdges().contains(edge)) {
        findings.add(
            new Finding(
                where,
                0,
                "test code depends on " + edge + ", which the module table does not allow"));
      }
    }

    if (!facts.versionModule()) {
      checkCoordinates(facts, findings);
      checkModuleInfo(facts, allowed, findings);
    }

    return findings;
  }

  private void checkCoordinates(ModuleFacts facts, List<Finding> findings) {
    for (String coordinate : facts.externalCoordinates()) {
      for (String group : GAME_GROUPS) {
        if (coordinate.equals(group)
            || coordinate.startsWith(group + ".")
            || coordinate.startsWith(group + ":")) {
          findings.add(
              new Finding(
                  facts.module(),
                  0,
                  "uses " + coordinate + ", a game coordinate outside the version modules"));
        }
      }
    }
  }

  private void checkModuleInfo(ModuleFacts facts, Set<String> allowed, List<Finding> findings) {
    String where = facts.module() + "/module-info.java";
    if (facts.moduleInfo().isEmpty()) {
      findings.add(
          new Finding(
              where, 0, "every module except the version modules needs a module-info.java"));
      return;
    }

    String moduleInfo = facts.moduleInfo().orElseThrow();
    Matcher declared = Pattern.compile("module\\s+([\\w.]+)\\s*\\{").matcher(moduleInfo);
    String expected = moduleName(facts.module());
    if (!declared.find() || !declared.group(1).equals(expected)) {
      findings.add(new Finding(where, 0, "the module must be named " + expected));
    }

    Matcher requires = REQUIRES.matcher(moduleInfo);
    while (requires.find()) {
      checkRequires(where, requires.group(1), allowed, findings);
    }
  }

  private void checkRequires(
      String where, String required, Set<String> allowed, List<Finding> findings) {
    for (String group : GAME_GROUPS) {
      if (required.startsWith(group)) {
        findings.add(
            new Finding(
                where, 0, "requires " + required + ", a game module outside the version modules"));
      }
    }

    if (!required.startsWith(MODULE_PREFIX)) {
      return;
    }

    for (String project : edges.keySet()) {
      if (moduleName(project).equals(required) && !allowed.contains(project)) {
        findings.add(
            new Finding(
                where, 0, "requires " + required + ", which the module table does not allow"));
      }
    }
  }

  /// What one module's build resolved, as plain values the rules can read.
  record ModuleFacts(
      String module,
      boolean versionModule,
      List<String> mainProjectEdges,
      List<String> testProjectEdges,
      List<String> externalCoordinates,
      Optional<String> moduleInfo) {}
}
