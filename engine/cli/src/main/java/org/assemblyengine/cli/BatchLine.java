package org.assemblyengine.cli;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;

/// A complete UTF-8 input line. A malformed line has no identity, even if it contains an ID.
sealed interface BatchLine {
  /// A line that could not be decoded exactly.
  record Invalid() implements BatchLine {}

  /// Interrupt the solve that currently owns this ID.
  record Cancel(String id) implements BatchLine {}

  /// One command and the site on which to run it.
  record Request(String id, Path site, List<String> arguments) implements BatchLine {
    /// Skip the JSON options to find the command before the invocation checks its arguments.
    String command() {
      return arguments.stream()
          .dropWhile(word -> word.equals(Ae.JSON) || word.equals(Ae.FIX_CONFIDENCE))
          .findFirst()
          .orElse("");
    }
  }

  /// Accept any JSON layout, but require strict UTF-8 and an unambiguous set of members.
  static BatchLine read(byte[] line) {
    if (!(CanonicalJson.readValue(line) instanceof ReadResult.Accepted(JsonObject object))) {
      return new Invalid();
    }
    var members = object.members();
    if (members.size() == 1 && members.get("cancel") instanceof JsonString id && valid(id)) {
      return new Cancel(id.value());
    }
    if (!members.keySet().equals(Set.of("id", "site", "args"))
        || !(members.get("id") instanceof JsonString id)
        || !valid(id)
        || !(members.get("site") instanceof JsonString site)
        || !(members.get("args") instanceof JsonArray args)) {
      return new Invalid();
    }
    try {
      Path path = Path.of(site.value());
      if (!path.isAbsolute()) return new Invalid();
      var arguments = new ArrayList<String>();
      for (var value : args.elements()) {
        if (!(value instanceof JsonString arg) || arg.value().indexOf(0) >= 0) return new Invalid();
        arguments.add(arg.value());
      }
      return new Request(id.value(), path, List.copyOf(arguments));
    } catch (InvalidPathException invalid) {
      return new Invalid();
    }
  }

  private static boolean valid(JsonString id) {
    return !id.value().isEmpty() && id.value().indexOf(0) < 0;
  }
}
