package org.assemblyengine.build.findings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.assemblyengine.build.reference.FindingCatalog;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks the finding catalog and the examples in product text.
public abstract class FindingCatalogCheck extends DefaultTask {
  private static final Pattern REAL_EXTENSION =
      Pattern.compile("earthworks|urban[\\s_.-]*infrastructure|roadways", Pattern.CASE_INSENSITIVE);
  // Fixture descriptions quote the exact synthetic ID used in their inputs.
  private static final Pattern FIXTURE_ID =
      Pattern.compile("(?<![\\w.-])fixture\\.earthworks(?![\\w-]|\\.\\w)");

  // The engine serves any client, so what it prints names none. The manifest's `studio` member is
  // lowercase and stays allowed.
  private static final Pattern REAL_CLIENT = Pattern.compile("\\bStudio\\b");

  // Match complete literals so escaped quotes and comment markers inside them stay literal.
  private static final String LITERAL = "\"(?:[^\"\\\\\\r\\n]++|\\\\.)*+\"";
  private static final Pattern JAVA_TEXT =
      Pattern.compile(
          "(?m)^\\h*///\\h*\\S.*(?:\\R\\h*///\\h*\\S.*)*+"
              + "|//.*|/\\*(?s:.*?)\\*/|\"\"\"(?s:.*?)\"\"\""
              + "|(?<literals>"
              + LITERAL
              + "(?:\\s*\\+\\s*"
              + LITERAL
              + ")*+)");
  private static final Pattern CONCATENATION = Pattern.compile("\"\\s*\\+\\s*\"");
  private static final Pattern DOC_WRAP = Pattern.compile("\\R\\h*///");

  /// The repository root, which every path the check reads and reports is relative to.
  @Internal
  public abstract DirectoryProperty getRepository();

  /// The catalog, its schema, and the fixture inputs.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getContractFiles();

  /// Every engine module's main Java source.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getSources();

  /// Text shipped with the modules, including labels and help.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getTextResources();

  /// Repository documentation can describe a client by name, but examples must be synthetic.
  @InputFiles
  @PathSensitive(PathSensitivity.ABSOLUTE)
  public abstract ConfigurableFileCollection getDocumentation();

  /// Runs the check.
  @TaskAction
  public void check() throws IOException {
    Path repository = getRepository().get().getAsFile().toPath();
    List<String> sources =
        getSources().getFiles().stream()
            .map(f -> repository.relativize(f.toPath()).toString().replace('\\', '/'))
            .sorted()
            .toList();
    List<String> live = List.of("engine/conformance/fixtures");

    var findings = new ArrayList<>(FindingCatalog.check(repository, sources, live));
    // The catalog supplies CLI and editor prose. Main sources include the published API docs.
    // Test inputs may supply their own component names.
    var texts = new ArrayList<>(sources);
    texts.add(FindingCatalog.CATALOG);
    for (var resource : getTextResources()) {
      texts.add(repository.relativize(resource.toPath()).toString().replace('\\', '/'));
    }
    for (String path : texts.stream().sorted().toList()) {
      checkExamples(repository, path, findings);
    }
    // Shipped Markdown already went through the stricter product text check.
    var docs = getDocumentation().minus(getTextResources());
    for (var document : docs.getFiles().stream().sorted().toList()) {
      String path = repository.relativize(document.toPath()).toString().replace('\\', '/');
      String text = Files.readString(document.toPath());
      if (path.startsWith("engine/conformance/fixtures/")) {
        text = FIXTURE_ID.matcher(text).replaceAll("fixture.example");
      }
      checkExtensions(path, text, 1, findings);
    }
    Findings.failIfAny("findingCatalogCheck", findings);
  }

  static void checkExamples(Path repository, String path, List<Finding> findings)
      throws IOException {
    Path file = repository.resolve(path);
    if (!Files.isRegularFile(file)) {
      return;
    }
    if (path.endsWith(".java")) {
      checkJava(path, Files.readString(file), findings);
      return;
    }
    List<String> lines = Files.readAllLines(file);
    for (int i = 0; i < lines.size(); i++) {
      checkExtensions(path, lines.get(i), i + 1, findings);
      var client = REAL_CLIENT.matcher(lines.get(i));
      if (client.find()) {
        findings.add(namedClient(path, i + 1, client.group()));
      }
    }
  }

  private static void checkJava(String path, String source, List<Finding> findings) {
    var parts = JAVA_TEXT.matcher(source);
    while (parts.find()) {
      String text = parts.group();
      boolean printed = text.startsWith("\"");
      if (parts.group("literals") != null) {
        text = CONCATENATION.matcher(text).replaceAll("");
      } else if (text.stripLeading().startsWith("///")) {
        text = DOC_WRAP.matcher(text).replaceAll("\n");
      }
      int first = 1 + newlinesBefore(source, parts.start());
      checkExtensions(path, text, first, findings);
      var client = REAL_CLIENT.matcher(text);
      if (printed && client.find()) {
        int line = first + newlinesBefore(text, client.start());
        findings.add(namedClient(path, line, client.group()));
      }
    }
  }

  private static void checkExtensions(String path, String text, int first, List<Finding> findings) {
    var match = REAL_EXTENSION.matcher(text);
    int line = first;
    int previous = 0;
    while (match.find()) {
      line += newlines(text, previous, match.start());
      previous = match.start();
      findings.add(unnamedExample(path, line, match.group()));
    }
  }

  private static int newlinesBefore(String text, int offset) {
    return newlines(text, 0, offset);
  }

  private static int newlines(String text, int start, int end) {
    return (int) text.substring(start, end).chars().filter(c -> c == '\n').count();
  }

  private static Finding unnamedExample(String path, int line, String name) {
    return new Finding(path, line, "use a made-up component instead of " + name);
  }

  private static Finding namedClient(String path, int line, String name) {
    return new Finding(path, line, "say \"a client\" instead of " + name);
  }
}
