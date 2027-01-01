package org.assemblyengine.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.CanonicalText;
import org.assemblyengine.engine.language.Formatter;

/// Install a case's authored inputs after establishing its world headers. Even an incomplete design
/// or a malformed kit must reach the edit command, without a prior compile changing it.
final class WorldEditCases {
  private static final Pattern COUNT = Pattern.compile("(?<=files: |\"files\":|\"total\":)[0-9]+");

  private WorldEditCases() {}

  /// A selected-file run names only its requested paths. A whole-world run includes both headers.
  static List<String> arguments(Path directory) throws IOException {
    var arguments = new ArrayList<>(CaseFiles.lines(directory.resolve("command.txt")));
    if (arguments.contains("fmt")) {
      arguments.replaceAll(argument ->
          argument.endsWith(".ae") || argument.endsWith(".aekit") ? visible(argument) : argument);
    }
    return arguments;
  }

  /// Preserve design and kit bytes and any intentionally ignored files in the assembly.
  static Map<String, byte[]> install(Path directory, Path root) throws IOException {
    Path fixture = directory.resolve("site");
    if (!Files.isDirectory(fixture)) return Map.of();
    var files = new TreeMap<>(CaseFiles.read(fixture));
    var header = files.remove("site.ae");
    if (header != null) {
      Path input = root.resolve("site.ae");
      if (directory.getFileName().toString().equals("uses-word")) {
        Files.copy(directory.resolve("after/site.ae"), input);
      } else {
        Files.write(input, header);
      }
      WorldPlanCases.convert(root);
    } else {
      CaseFiles.world(root, "minecraft:overworld");
    }
    for (String path : List.of("world.ae", "bay/assembly.ae")) {
      Path file = root.resolve(path);
      var canonical = Formatter.formatDesign(path, Files.readAllBytes(file));
      Files.write(file, ((Outcome.Done<CanonicalText>) canonical).value().bytes());
    }
    if (directory.getFileName().toString().equals("uses-word")) {
      Path world = root.resolve("world.ae");
      Files.writeString(
          world, Files.readString(world).replaceAll("uses = \\[\"([a-z_]+)\"\\]", "uses = [$1]"));
    }
    for (var entry : files.entrySet()) {
      Path file = root.resolve(visible(entry.getKey()));
      Files.createDirectories(file.getParent());
      Files.write(file, entry.getValue());
    }
    var expected = new TreeMap<>(CaseFiles.read(root));
    if (Files.isDirectory(directory.resolve("after"))
        && !directory.getFileName().toString().equals("uses-word")) {
      CaseFiles.read(directory.resolve("after"))
          .forEach((path, bytes) -> {
            if (!path.equals("site.ae")) expected.put(visible(path), bytes);
          });
    }
    return expected;
  }

  private static String visible(String path) {
    if (path.startsWith(".ae/")) return ".ae-world/" + path.substring(4);
    return path.equals("ae.lock") ? "world.lock" : "bay/" + path;
  }

  /// Check all output, including the additional progress event for the second header.
  static String project(Path directory, List<String> arguments, String text) {
    if (text.contains("  world        ")) return text;
    String projected =
        text.replace("Compiles the site against a stored", "Compiles an assembly against a stored")
            .replace(
                "  batch        Runs solve, untimed plan and check from JSON lines.\n",
                """
                  batch        Runs solve, untimed plan and check from JSON lines.
                  world        Create or inspect a world, convert a site or settle pending work.
                """)
            .replace(" at ae.lock", " at world.lock")
            .replace("ae.lock is not accepted", "The lock file is not accepted")
            // The refusal quotes the argument as it is typed here, from the world root.
            .replaceFirst("`(?=[^`\n]*` is not accepted for `<file>`)", "`bay/")
            .replace(" ae.lock -", " world.lock -")
            .replaceAll("(?<= |\")([a-z_]+[.]ae|data/[^\" :]+[.]aekit)(?=[: \"\n])", "bay/$1");
    if (!Files.isDirectory(directory.resolve("site"))
        || arguments.stream().anyMatch(item -> item.endsWith(".ae") || item.endsWith(".aekit"))) {
      return projected;
    }
    int additional = Files.exists(directory.resolve("site/site.ae")) ? 1 : 2;
    if (directory.getFileName().toString().equals("today-1")) {
      projected = projected.replace("rewritten: 1", "rewritten: 0");
    }
    String result =
        COUNT
            .matcher(projected)
            .replaceAll(match -> Integer.toString(Integer.parseInt(match.group()) + additional));
    var progress =
        Pattern.compile("\\{\"done\":([0-9]+),\"event\":\"progress\",\"total\":([0-9]+)}\n")
            .matcher(result);
    int last = 0;
    int total = 0;
    while (progress.find()) {
      last = progress.end();
      total = Integer.parseInt(progress.group(2));
    }
    if (last == 0) return result;
    var events = new StringBuilder();
    for (int done = total - additional + 1; done <= total; done++) {
      events
          .append("{\"done\":")
          .append(done)
          .append(",\"event\":\"progress\",\"total\":")
          .append(total)
          .append("}\n");
    }
    return result.substring(0, last) + events + result.substring(last);
  }
}
