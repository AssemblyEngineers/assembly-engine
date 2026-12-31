package org.assemblyengine.engine.conversion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.conversion.evidence.Baseline;
import org.assemblyengine.engine.conversion.evidence.Projection;
import org.assemblyengine.engine.conversion.evidence.UndoArchive;

/// Inspect project-local ignore rules without executing Git or changing the files.
final class RepositoryRules {
  /// The supported subset distinguishes exact paths, directory prefixes and one wildcard.
  private record Rule(String folder, String pattern, boolean include, boolean directory) {
    /// Test each parent as well as the file. A directory ignore can hide an entire subtree.
    boolean matches(String path) {
      String prefix = folder.isEmpty() ? "" : folder + "/";
      if (!path.startsWith(prefix)) return false;
      String local = path.substring(prefix.length());
      int end = local.length();
      while (end > 0) {
        if ((!directory || end < local.length()) && matchesPart(local.substring(0, end)))
          return true;
        end = local.lastIndexOf('/', end - 1);
      }
      return false;
    }

    /// A slash anchors the pattern within this rule file's directory.
    private boolean matchesPart(String path) {
      String candidate =
          pattern.contains("/") || pattern.startsWith("/")
              ? path
              : path.substring(path.lastIndexOf('/') + 1);
      String text = pattern.startsWith("/") ? pattern.substring(1) : pattern;
      if (!text.contains("*")) return text.equals(candidate);
      int star = text.indexOf('*');
      String start = text.substring(0, star);
      String end = text.substring(star + 1);
      if (!candidate.startsWith(start)
          || !candidate.endsWith(end)
          || candidate.length() < start.length() + end.length()) return false;
      return candidate.substring(start.length(), candidate.length() - end.length()).indexOf('/')
          < 0;
    }
  }

  private final List<Rule> rules = new ArrayList<>();
  private final List<String> uncertain = new ArrayList<>();

  /// Check only the root and ancestors of managed paths, including nested project rule files.
  static void inspect(Path root, Projection target, Findings findings) throws IOException {
    var reader = new RepositoryRules();
    var paths = new java.util.TreeSet<String>(CodePointOrder.INSTANCE);
    paths.add("");
    for (String source : target.moves().keySet()) {
      int slash = source.lastIndexOf('/');
      while (slash > 0) {
        paths.add(source.substring(0, slash));
        slash = source.lastIndexOf('/', slash - 1);
      }
    }
    for (String folder : paths) reader.read(root, folder);
    if (reader.rules.isEmpty()
        && reader.uncertain.isEmpty()
        && Files.notExists(root.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return;
    reader.report(target, findings);
  }

  /// Do not interpret ambiguous escaping, character classes or recursive wildcards as literal
  /// paths.
  private void read(Path root, String folder) throws IOException {
    Path file = root.resolve(folder).resolve(".gitignore");
    if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return;
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
      uncertain.add(folder);
      return;
    }
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      if (line.isEmpty() || line.startsWith("#")) continue;
      boolean include = line.startsWith("!");
      String text = include ? line.substring(1) : line;
      boolean directory = text.endsWith("/");
      String pattern = directory ? text.substring(0, text.length() - 1) : text;
      if (pattern.isEmpty()
          || pattern.indexOf('*') != pattern.lastIndexOf('*')
          || pattern.contains("[")
          || pattern.contains("?")
          || pattern.contains("\\")
          || !pattern.equals(pattern.strip())) {
        uncertain.add(folder);
      } else {
        rules.add(new Rule(folder, pattern, include, directory));
      }
    }
  }

  /// Report exact paths for possible ignored designs and newly visible private evidence. Without
  /// the project's index, a potential change is a review item rather than a claim about tracking.
  private void report(Projection target, Findings findings) {
    var files = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    files.putAll(target.moves());
    for (var path : target.generated().keySet()) files.put(path, path);
    files.put(UndoArchive.ARCHIVE, UndoArchive.ARCHIVE);
    for (var entry : files.entrySet()) {
      String source = entry.getKey();
      String path = entry.getValue();
      if (unknown(source) || unknown(path)) {
        findings.warn(path, "Review the applicable .gitignore rules for this path.");
      } else if (ignored(path) && !ignored(source)) {
        findings.warn(path, "The destination may hide a tracked input under .gitignore.");
      } else if (!ignored(path)
          && (path.equals(UndoArchive.ARCHIVE)
              || path.equals(Baseline.PATH)
              || path.startsWith(".ae-world/studio/")
              || path.contains("/data/stores/"))) {
        findings.warn(path, "Private evidence may be exposed. Check .gitignore before committing.");
      }
    }
  }

  private boolean unknown(String path) {
    return uncertain.stream().anyMatch(folder -> folder.isEmpty() || path.startsWith(folder + "/"));
  }

  /// Apply rules in parent-to-child order, then in their original order within each file.
  private boolean ignored(String path) {
    boolean ignored = false;
    for (var rule : rules) {
      if (rule.matches(path)) ignored = !rule.include();
    }
    return ignored;
  }
}
