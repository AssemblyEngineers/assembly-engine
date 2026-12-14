package org.assemblyengine.build;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.gradle.api.DefaultTask;
import org.gradle.api.GradleException;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/// Checks Java comments for citations that cannot stand alone with the source.
public abstract class CommentCitationCheck extends DefaultTask {
  private static final Pattern CITATION =
      Pattern.compile(
          "\\bR-[A-Z]+-[0-9]+\\b|\\bsection\\s+[0-9]+(?:\\.[0-9]+)*\\b|\\b[\\w.-]+/[\\w./-]+\\.md\\b",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern READS =
      Pattern.compile("\\b(?:reads|read by)\\b", Pattern.CASE_INSENSITIVE);

  /// Java source files to inspect.
  @InputFiles
  @PathSensitive(PathSensitivity.RELATIVE)
  public abstract ConfigurableFileCollection getSources();

  /// Inspects the source files.
  @TaskAction
  public void check() throws IOException {
    var files = getSources().getFiles().stream().sorted().toList();
    if (files.isEmpty()) {
      throw new GradleException("commentCitationCheck: no Java source files");
    }

    for (var file : files) {
      String source = Files.readString(file.toPath());
      for (var comment : comments(source)) {
        String text = source.substring(comment.start(), comment.end());
        var match = CITATION.matcher(text);

        while (match.find()) {
          if (match.group().toLowerCase(java.util.Locale.ROOT).endsWith(".md")
              && describesRead(text, match.start(), match.end())) {
            continue;
          }

          if (match.group().toLowerCase(java.util.Locale.ROOT).startsWith("section")
              && text.substring(Math.max(0, match.start() - 16), match.start())
                  .matches("(?s).*\\bRFC\\s+[0-9]+\\s+$")) {
            continue;
          }

          int line =
              (int)
                      source
                          .substring(0, comment.start() + match.start())
                          .chars()
                          .filter(c -> c == '\n')
                          .count()
                  + 1;
          throw new GradleException(file + ":" + line + ": comment cites " + match.group());
        }
      }
    }
  }

  private static boolean describesRead(String comments, int start, int end) {
    int commentStart = 0;
    int commentEnd = comments.length();
    while (end > start && comments.charAt(end - 1) == '.') {
      end--;
    }

    int before = start;
    while (before > commentStart
        && !(comments.charAt(before - 1) == '.'
            && Character.isWhitespace(comments.charAt(before)))) {
      before--;
    }

    int after = end;
    while (after < commentEnd
        && !(comments.charAt(after) == '.'
            && (after + 1 == commentEnd || Character.isWhitespace(comments.charAt(after + 1))))) {
      after++;
    }

    return READS.matcher(comments.substring(before, after)).find();
  }

  /// A bounded comment or a run of directly adjacent line comments.
  private record Comment(int start, int end, boolean line) {}

  private static List<Comment> comments(String source) {
    var result = new ArrayList<Comment>();
    int i = 0;

    while (i < source.length()) {
      if (source.startsWith("//", i)) {
        int end = source.indexOf('\n', i);
        end = end < 0 ? source.length() : end;

        if (!result.isEmpty()) {
          var previous = result.getLast();
          String gap = source.substring(previous.end(), i);

          if (previous.line()
              && gap.startsWith("\n")
              && gap.substring(1).isBlank()
              && !gap.substring(1).contains("\n")) {
            result.set(result.size() - 1, new Comment(previous.start(), end, true));
            i = end;
            continue;
          }
        }

        result.add(new Comment(i, end, true));
        i = end;
      } else if (source.startsWith("/*", i)) {
        // An unfinished comment still needs citation validation.
        int end = source.indexOf("*/", i + 2);
        end = end < 0 ? source.length() : end + 2;
        result.add(new Comment(i, end, false));
        i = end;
      } else if (source.startsWith("\"\"\"", i)) {
        // Skip literals so embedded comment markers are ignored.
        i = skipLiteral(source, i, "\"\"\"");
      } else if (source.charAt(i) == '"' || source.charAt(i) == '\'') {
        i = skipLiteral(source, i, source.substring(i, i + 1));
      } else {
        i++;
      }
    }

    return result;
  }

  private static int skipLiteral(String source, int start, String delimiter) {
    int i = start + delimiter.length();

    while (i < source.length()) {
      if (source.charAt(i) == '\\') {
        i = Math.min(i + 2, source.length());
      } else if (source.startsWith(delimiter, i)) {
        i += delimiter.length();
        break;
      } else {
        i++;
      }
    }

    return i;
  }
}
