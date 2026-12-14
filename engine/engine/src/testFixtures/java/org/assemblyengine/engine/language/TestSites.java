package org.assemblyengine.engine.language;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;

/// Compiles and checks a site given as its files for the tests, over the one entry the language
/// has, [SiteCheck#inspect]. The files are the bytes of every file in the site by path relative to
/// the site with `/` separators. A site that locks no component binds against [Kinds#NONE], and
/// without a `dataFile` a path of `files` is a data file of the site.
public final class TestSites {
  private TestSites() {}

  /// Reads a local host fixture with the same before/open/after checks used by the engine.
  public static byte[] reservedBytes(java.nio.file.Path root, java.nio.file.Path file)
      throws java.io.IOException {
    return ReservedRead.prepare(root, file).read(_ -> {}, java.nio.file.Files::newInputStream);
  }

  /// The kinds of components that register no role and a site that locks no library.
  public static Kinds kinds(Map<String, Map<String, Map<String, Kinds.Type>>> components) {
    return kinds(components, Map.of());
  }

  /// The kinds of components, the roles each registered, and a site that locks no library. Every
  /// member is required.
  public static Kinds kinds(
      Map<String, Map<String, Map<String, Kinds.Type>>> components,
      Map<String, Set<String>> roles) {
    var declared = new TreeMap<String, Map<String, Map<String, Kinds.Declared>>>();
    components.forEach((component, byKind) -> {
      var kinds = new TreeMap<String, Map<String, Kinds.Declared>>();
      byKind.forEach((kind, members) -> {
        var shapes = new TreeMap<String, Kinds.Declared>();
        members.forEach((member, type) -> shapes.put(member, Kinds.Declared.required(type)));
        kinds.put(kind, shapes);
      });
      declared.put(component, kinds);
    });
    return declaredKinds(declared, roles);
  }

  /// The kinds of components whose members are declared with a presence and choices, the roles each
  /// registered, and a site that locks no library.
  public static Kinds declaredKinds(
      Map<String, Map<String, Map<String, Kinds.Declared>>> components,
      Map<String, Set<String>> roles) {
    return new Kinds(components, roles, Map.of(), Map.of());
  }

  /// The findings of a site that locks no component, empty when it reads cleanly.
  static List<Finding> check(Map<String, byte[]> files) {
    return check(files, Kinds.NONE);
  }

  /// The findings of a site bound against the element kinds of its locked components.
  public static List<Finding> check(Map<String, byte[]> files, Kinds kinds) {
    return check(files, kinds, files::containsKey);
  }

  /// The findings of a site, with `dataFile` saying whether a path relative to the site, such as
  /// `data/road.json`, is a regular file of it.
  static List<Finding> check(Map<String, byte[]> files, Kinds kinds, Predicate<String> dataFile) {
    return switch (compile(files, kinds, dataFile)) {
      case Outcome.Refused<Site> refused -> refused.findings();
      case Outcome.Done<Site> _ -> List.of();
    };
  }

  /// The site that locks no component, or the findings of the first stage that has any.
  static Outcome<Site> compile(Map<String, byte[]> files) {
    return compile(files, Kinds.NONE);
  }

  /// The site bound against the element kinds of its locked components, or the findings of the
  /// first stage that has any.
  public static Outcome<Site> compile(Map<String, byte[]> files, Kinds kinds) {
    return compile(files, kinds, files::containsKey);
  }

  /// The site, with `dataFile` saying whether a path relative to the site, such as
  /// `data/road.json`, is a regular file of it, or the findings of the first stage that has any.
  private static Outcome<Site> compile(
      Map<String, byte[]> files, Kinds kinds, Predicate<String> dataFile) {
    return SiteCheck.inspect(files, kinds, dataFile).outcome();
  }
}
