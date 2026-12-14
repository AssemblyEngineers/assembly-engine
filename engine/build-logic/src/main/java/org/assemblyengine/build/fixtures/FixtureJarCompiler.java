package org.assemblyengine.build.fixtures;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.tools.ToolProvider;
import org.assemblyengine.build.fixtures.FixtureJarManifest.Unit;

/// Compiles explicit source units in fresh directories without leaking the build's own classpath.
final class FixtureJarCompiler {
  private final Path repository;
  private final Path work;
  private final Map<String, Unit> units;
  private final Map<String, Path> compiled = new LinkedHashMap<>();
  private final Set<String> visiting = new LinkedHashSet<>();

  FixtureJarCompiler(Path repository, Path work, Map<String, Unit> units) {
    this.repository = repository;
    this.work = work;
    this.units = units;
  }

  /// Compiles even dependency-only stub units and refuses unused malformed compiler declarations.
  void compileAll() throws IOException {
    if (Runtime.version().feature() != 25 || ToolProvider.getSystemJavaCompiler() == null) {
      throw new IOException(
          "fixture jars require the selected Java 25 JDK, found " + Runtime.version());
    }
    Files.createDirectories(work.resolve("empty-classpath"));
    for (String name : units.keySet()) compile(name);
  }

  /// Dependencies are compiler edges, not component requires, so cycles always indicate a recipe
  /// error.
  Path compile(String name) throws IOException {
    Path ready = compiled.get(name);
    if (ready != null) return ready;
    Unit unit = units.get(name);
    if (unit == null) throw new IOException("unknown fixture compilation unit " + name);
    if (!visiting.add(name))
      throw new IOException("fixture compilation cycle " + visiting + " -> " + name);

    List<Path> classpath = new ArrayList<>();
    for (String dependency : unit.classpath()) classpath.add(compile(dependency));
    List<Path> roots = new ArrayList<>();
    List<Path> sources = new ArrayList<>();
    for (String input : unit.sources()) {
      Path root = FixtureJars.input(repository, input);
      if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("unit " + name + ": source root is not a directory: " + input);
      roots.add(root);
      sources.addAll(sources(root));
    }
    sources.sort((left, right) ->
        FixtureJars.compare(
            repository.relativize(left).toString(), repository.relativize(right).toString()));
    if (sources.isEmpty())
      throw new IOException("unit " + name + ": no Java sources under " + unit.sources());
    if (new LinkedHashSet<>(sources).size() != sources.size())
      throw new IOException("unit " + name + ": overlapping source roots");

    Path output = work.resolve("unit-" + compiled.size());
    Files.createDirectories(output);
    var options =
        new ArrayList<String>(
            List.of("-implicit:none", "-proc:none", "-encoding", "UTF-8", "-d", output.toString()));
    switch (unit.compiler()) {
      case RELEASE25 -> options.addAll(List.of("--release", "25", "-g:none"));
      case RELEASE25_DEBUG_LINES -> options.addAll(List.of("--release", "25", "-g:source,lines"));
      case PATCH_JAVA_XML ->
          options.addAll(List.of("-g:none", "--patch-module", "java.xml=" + joined(roots)));
    }
    options.addAll(
        List.of(
            "-classpath",
            classpath.isEmpty() ? work.resolve("empty-classpath").toString() : joined(classpath)));
    options.addAll(List.of("-sourcepath", work.resolve("empty-classpath").toString()));
    for (Path source : sources) options.add(source.toString());

    var log = new ByteArrayOutputStream();
    int status =
        ToolProvider.getSystemJavaCompiler().run(null, log, log, options.toArray(String[]::new));
    Files.write(work.resolve("unit-" + compiled.size() + ".javac.log"), log.toByteArray());
    Files.writeString(
        work.resolve("unit-" + compiled.size() + ".inputs.txt"),
        String.join("\n", options) + "\n",
        StandardCharsets.UTF_8);
    if (status != 0)
      throw new IOException(
          "unit "
              + name
              + ": javac failed ("
              + status
              + "): "
              + log.toString(StandardCharsets.UTF_8));
    compiled.put(name, output);
    visiting.remove(name);
    return output;
  }

  /// Refuses symlinks rather than allowing source discovery to escape a declared root.
  private static List<Path> sources(Path root) throws IOException {
    List<Path> result = new ArrayList<>();
    try (var paths = Files.walk(root)) {
      for (Path path : paths.toList()) {
        if (Files.isSymbolicLink(path))
          throw new IOException("symlink in fixture compilation inputs: " + path);
        if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
            && path.toString().endsWith(".java")
            && !path.getFileName().toString().equals("module-info.java")) result.add(path);
      }
    }
    return result;
  }

  /// Every emitted class of a packaged unit must occur in its recipes; stubs are dependency-only.
  void validateClasses(Map<String, Set<String>> packaged) throws IOException {
    for (var unit : packaged.entrySet()) {
      Path root = compile(unit.getKey());
      Set<String> emitted = new LinkedHashSet<>();
      try (var paths = Files.walk(root)) {
        for (Path path : paths.filter(Files::isRegularFile).toList()) {
          String relative = root.relativize(path).toString().replace(File.separatorChar, '/');
          if (!relative.endsWith(".class"))
            throw new IOException("unexpected compiler output " + path);
          emitted.add(relative);
        }
      }
      if (!emitted.equals(unit.getValue()))
        throw new IOException(
            "unit "
                + unit.getKey()
                + ": emitted classes "
                + emitted
                + " differ from declared classes "
                + unit.getValue());
    }
  }

  private static String joined(List<Path> paths) {
    return String.join(File.pathSeparator, paths.stream().map(Path::toString).toList());
  }
}
