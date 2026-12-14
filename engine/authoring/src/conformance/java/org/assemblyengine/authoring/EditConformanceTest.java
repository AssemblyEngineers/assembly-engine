package org.assemblyengine.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Runs the calls of `tuned-syntax/edit/edit.txt` through the factories of [Edit], each line a call
/// and the text of its edit, or the exception it throws.
class EditConformanceTest {
  private static final Path CASE =
      Path.of(System.getProperty("assembly.fixtureRoot"), "tuned-syntax", "edit");

  @TestFactory
  Stream<DynamicTest> everyCallOfTheCase() throws IOException {
    List<String> lines = Files.readAllLines(CASE.resolve("edit.txt"), StandardCharsets.UTF_8);
    assertFalse(lines.isEmpty(), "the edit case holds no call");

    return lines.stream().map(line -> dynamicTest(line, () -> check(line)));
  }

  private static void check(String line) {
    int bar = line.indexOf(" | ");
    String call = line.substring(0, bar);
    String expected = line.substring(bar + 3);

    assertEquals(expected, answer(call), line);
  }

  private static String answer(String call) {
    List<String> fields = split(call);
    try {
      return switch (fields.getFirst()) {
        case "level" ->
            AuthoringLevel.MAJOR + "." + AuthoringLevel.MINOR + "." + AuthoringLevel.PATCH;
        case "word" -> Edit.word(name(fields.get(1)), name(fields.get(2))).text();
        case "words" -> Edit.words(name(fields.get(1)), names(fields.get(2))).text();
        case "string" -> Edit.string(name(fields.get(1)), text(fields.get(2))).text();
        default -> throw new AssertionError(call);
      };
    } catch (NullPointerException | IllegalArgumentException thrown) {
      return thrown.getClass().getSimpleName();
    }
  }

  /// The fields of a call: the first word, then each argument, a string argument taking the rest of
  /// the line when it holds spaces.
  private static List<String> split(String call) {
    var fields = new ArrayList<String>();
    int first = call.indexOf(' ');
    if (first < 0) {
      return List.of(call);
    }
    fields.add(call.substring(0, first));
    int second = call.indexOf(' ', first + 1);
    fields.add(call.substring(first + 1, second));
    fields.add(call.substring(second + 1));
    return fields;
  }

  /// A name argument, where `null` is a null argument.
  private static Name name(String field) {
    return field.equals("null") ? null : new Name(field);
  }

  /// A list argument, `null` or `[a,b]` where an item may be `null`.
  private static List<Name> names(String field) {
    if (field.equals("null")) {
      return null;
    }
    String inner = field.substring(1, field.length() - 1);
    var names = new ArrayList<Name>();
    if (!inner.isEmpty()) {
      for (String item : inner.split(",", -1)) {
        names.add(name(item));
      }
    }
    return names;
  }

  /// A string argument as JSON, or `null`.
  private static String text(String field) {
    if (field.equals("null")) {
      return null;
    }
    var out = new StringBuilder();
    for (int i = 1; i < field.length() - 1; i++) {
      char c = field.charAt(i);
      if (c != '\\') {
        out.append(c);
        continue;
      }
      char next = field.charAt(++i);
      switch (next) {
        case 'n' -> out.append('\n');
        case 'u' -> {
          out.append((char) Integer.parseInt(field.substring(i + 1, i + 5), 16));
          i += 4;
        }
        default -> out.append(next);
      }
    }
    return out.toString();
  }
}
