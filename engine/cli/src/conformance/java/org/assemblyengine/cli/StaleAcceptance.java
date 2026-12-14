package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.canonical.json.Fingerprint;
import tools.jackson.databind.JsonNode;

/// A client that accepts the review set of a run whole, as a reference for the conformance run: it
/// checks every offer of the set in solve order before it changes a file, refuses the set with the
/// first refusal, and otherwise commits every replacement together with one undo that restores
/// them.
final class StaleAcceptance {
  private StaleAcceptance() {}

  /// A set refused at the offer of an element.
  record Refusal(String reason, String element) {}

  /// What accepting a set changed, for one undo step.
  record Undo(Map<Path, byte[]> replaced, Set<Path> created) {
    /// Restores every destination to what it was before the acceptance.
    void run() throws IOException {
      for (var file : replaced.entrySet()) Files.write(file.getKey(), file.getValue());
      for (Path file : created) Files.deleteIfExists(file);
    }
  }

  /// One saved result of the set, with the element it solved.
  record Offer(String element, JsonNode result) {}

  /// The first refusal the checks give over the whole set, in solve order.
  static Optional<Refusal> refusal(Path site, List<Offer> set) throws IOException {
    var staged = new LinkedHashMap<String, Map<String, byte[]>>();
    for (Offer offer : set) {
      var reason = check(site, offer.result().path("edit").path("documentChanges"), staged);
      if (reason.isPresent())
        return Optional.of(new Refusal(reason.orElseThrow(), offer.element()));
    }
    return Optional.empty();
  }

  /// The checks of one offer, which also add the store files it moves to what later offers see.
  private static Optional<String> check(
      Path site, JsonNode changes, Map<String, Map<String, byte[]>> staged) throws IOException {
    JsonNode solved = changes.get(0);
    Path design = path(solved.path("designUri").stringValue());
    if (!Fingerprint.of(Files.readAllBytes(design))
        .text()
        .equals(text(solved, "designFingerprint"))) {
      return Optional.of("design_modified");
    }

    Path destination = path(text(solved, "newUri"));
    JsonNode previous = solved.path("previousFingerprint");
    boolean unchanged =
        previous.isNull()
            ? Files.notExists(destination)
            : Files.exists(destination)
                && Fingerprint.of(Files.readAllBytes(destination))
                    .text()
                    .equals(previous.stringValue());
    if (!unchanged) return Optional.of("destination_modified");

    JsonNode store = changes.size() > 1 ? changes.get(1) : null;
    if (store != null) {
      String component = text(store, "directory").substring("data/stores/".length());
      String actual =
          SolverStore.fingerprint(site, component, staged.getOrDefault(component, Map.of()));
      if (!actual.equals(text(store, "fingerprint"))) return Optional.of("store_modified");
      if (!text(store, "designFingerprint").equals(text(solved, "designFingerprint"))
          || !text(store, "solutionFingerprint").equals(text(solved, "solutionFingerprint"))) {
        return Optional.of("guard_mismatch");
      }
    }

    if (!Fingerprint.of(Files.readAllBytes(path(text(solved, "oldUri"))))
        .text()
        .equals(text(solved, "solutionFingerprint"))) {
      return Optional.of("staged_modified");
    }
    if (store != null) {
      var moved =
          staged.computeIfAbsent(
              text(store, "directory").substring("data/stores/".length()),
              _ -> new LinkedHashMap<>());
      for (JsonNode move : store.path("files")) {
        byte[] bytes = Files.readAllBytes(path(text(move, "oldUri")));
        if (!Fingerprint.of(bytes).text().equals(text(move, "fingerprint"))) {
          return Optional.of("staged_modified");
        }
        moved.put(text(move, "path"), bytes);
      }
    }
    return Optional.empty();
  }

  /// Replaces every destination of the set at once. A store file moved by several offers is written
  /// once, with the staged bytes of the last offer that moves it.
  static Undo commit(List<Offer> set) throws IOException {
    var writes = new LinkedHashMap<Path, byte[]>();
    for (Offer offer : set) {
      JsonNode changes = offer.result().path("edit").path("documentChanges");
      writes.put(
          path(text(changes.get(0), "newUri")),
          Files.readAllBytes(path(text(changes.get(0), "oldUri"))));
      if (changes.size() > 1) {
        for (JsonNode move : changes.get(1).path("files")) {
          writes.put(path(text(move, "newUri")), Files.readAllBytes(path(text(move, "oldUri"))));
        }
      }
    }

    var replaced = new LinkedHashMap<Path, byte[]>();
    var created = new LinkedHashSet<Path>();
    for (Path destination : writes.keySet()) {
      if (Files.exists(destination)) {
        replaced.put(destination, Files.readAllBytes(destination));
      } else {
        created.add(destination);
      }
    }
    var staged = new ArrayList<Path>();
    for (var write : writes.entrySet()) {
      Files.createDirectories(write.getKey().getParent());
      Path temporary = Files.createTempFile(write.getKey().getParent(), "accept", ".tmp");
      Files.write(temporary, write.getValue());
      staged.add(temporary);
    }
    int index = 0;
    for (Path destination : writes.keySet()) {
      Files.move(staged.get(index++), destination, StandardCopyOption.REPLACE_EXISTING);
    }
    return new Undo(replaced, created);
  }

  private static String text(JsonNode node, String member) {
    return node.path(member).stringValue();
  }

  private static Path path(String uri) {
    return Path.of(URI.create(uri));
  }
}
