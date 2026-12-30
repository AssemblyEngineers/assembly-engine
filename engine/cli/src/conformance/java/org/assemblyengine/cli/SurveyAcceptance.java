package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.canonical.json.Fingerprint;
import tools.jackson.databind.JsonNode;

/// A client that accepts the offer of a survey, as a reference for the conformance run: it checks
/// the guard of every entry before it writes a file, and then writes them all, with one undo.
final class SurveyAcceptance {
  private SurveyAcceptance() {}

  /// What accepting an offer changed, for one undo step.
  record Undo(Map<Path, byte[]> replaced, List<Path> created) {
    /// Restores every destination, and removes the folders that the new files left empty.
    void run(Path site) throws IOException {
      for (var file : replaced.entrySet()) Files.write(file.getKey(), file.getValue());
      for (Path file : created) {
        Files.delete(file);
        for (Path folder = file.getParent(); !folder.equals(site); folder = folder.getParent()) {
          try (var entries = Files.list(folder)) {
            if (entries.findAny().isPresent()) break;
          }
          Files.delete(folder);
        }
      }
    }
  }

  /// Why the offer is refused, or nothing: the first guard that does not hold, in the offer's
  /// order.
  static Optional<String> refusal(JsonNode result) throws IOException {
    if (result.path("edit").isNull()) return Optional.of("no_offer");
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      switch (change.path("kind").stringValue()) {
        case "surveyGuard" -> {
          // The client checks the complete result with the Engine before committing.
        }
        case "dataFile" -> {
          byte[] staged = Files.readAllBytes(path(change, "oldUri"));
          if (!Fingerprint.of(staged).text().equals(change.path("fingerprint").stringValue())) {
            return Optional.of("staged_modified");
          }
          if (Files.exists(path(change, "newUri"), LinkOption.NOFOLLOW_LINKS)) {
            return Optional.of("destination_exists");
          }
        }
        case "designFile" -> {
          Path file = path(change, "uri");
          JsonNode fingerprint = change.path("fingerprint");
          boolean unchanged =
              fingerprint.isNull()
                  ? Files.notExists(file, LinkOption.NOFOLLOW_LINKS)
                  : Files.exists(file)
                      && Fingerprint.of(Files.readAllBytes(file))
                          .text()
                          .equals(fingerprint.stringValue());
          if (!unchanged) return Optional.of("design_modified");
        }
        default -> {
          return Optional.of("unknown_change");
        }
      }
    }
    return Optional.empty();
  }

  /// Writes every entry of an offer that nothing refuses.
  static Undo commit(JsonNode result) throws IOException {
    var writes = new LinkedHashMap<Path, byte[]>();
    for (JsonNode change : result.path("edit").path("documentChanges")) {
      if (change.path("kind").stringValue().equals("surveyGuard")) continue;
      if (change.path("kind").stringValue().equals("dataFile")) {
        writes.put(path(change, "newUri"), Files.readAllBytes(path(change, "oldUri")));
        continue;
      }
      Path file = path(change, "uri");
      String before = Files.exists(file) ? Files.readString(file) : "";
      writes.put(
          file,
          StaleAcceptance.applied(before, change.path("edits")).getBytes(StandardCharsets.UTF_8));
    }

    var replaced = new LinkedHashMap<Path, byte[]>();
    var created = new ArrayList<Path>();
    for (var write : writes.entrySet()) {
      Path destination = write.getKey();
      if (Files.exists(destination)) {
        replaced.put(destination, Files.readAllBytes(destination));
      } else {
        created.add(destination);
      }
      Files.createDirectories(destination.getParent());
      Files.write(destination, write.getValue());
    }
    return new Undo(replaced, created);
  }

  private static Path path(JsonNode change, String member) {
    return Path.of(URI.create(change.path(member).stringValue()));
  }
}
