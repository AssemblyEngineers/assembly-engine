package org.assemblyengine.cli;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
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

  /// What the offers checked so far leave: the store files they move, by component, and the text of
  /// the design files they edit.
  private record Left(Map<String, Map<String, byte[]>> stores, Map<Path, byte[]> designs) {
    Left() {
      this(new LinkedHashMap<>(), new LinkedHashMap<>());
    }

    /// The bytes of a design file once the earlier offers are applied, or none when there is no
    /// file.
    Optional<byte[]> design(Path file) throws IOException {
      byte[] held = designs.get(file);
      if (held != null) return Optional.of(held);
      return Files.exists(file) ? Optional.of(Files.readAllBytes(file)) : Optional.empty();
    }
  }

  /// The first refusal the checks give over the whole set, in solve order.
  static Optional<Refusal> refusal(Path site, List<Offer> set) throws IOException {
    var left = new Left();
    for (Offer offer : set) {
      var reason = check(site, offer.result().path("edit").path("documentChanges"), left);
      if (reason.isPresent())
        return Optional.of(new Refusal(reason.orElseThrow(), offer.element()));
    }
    return Optional.empty();
  }

  /// The checks of one offer, which also add what it moves and edits to what later offers see.
  private static Optional<String> check(Path site, JsonNode changes, Left left) throws IOException {
    if (changes.isMissingNode()) return Optional.of("no_offer");
    JsonNode solved = changes.get(0);
    JsonNode store = null;
    var files = new ArrayList<JsonNode>();
    for (int index = 1; index < changes.size(); index++) {
      JsonNode change = changes.get(index);
      switch (text(change, "kind")) {
        case "solverStore" -> store = change;
        case "designFile" -> files.add(change);
        default -> {
          return Optional.of("unknown_change");
        }
      }
    }

    Path design = path(solved.path("designUri").stringValue());
    if (!Fingerprint.of(left.design(design).orElseThrow())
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

    if (store != null) {
      String component = text(store, "directory").substring("data/stores/".length());
      String actual =
          SolverStore.fingerprint(site, component, left.stores().getOrDefault(component, Map.of()));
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
    var refusal = checkStore(store, left);
    return refusal.isPresent() ? refusal : checkDesigns(files, left);
  }

  private static Optional<String> checkStore(JsonNode store, Left left) throws IOException {
    if (store == null) return Optional.empty();
    var moved =
        left.stores()
            .computeIfAbsent(
                text(store, "directory").substring("data/stores/".length()),
                _ -> new LinkedHashMap<>());
    for (JsonNode move : store.path("files")) {
      byte[] bytes = Files.readAllBytes(path(text(move, "oldUri")));
      if (!Fingerprint.of(bytes).text().equals(text(move, "fingerprint"))) {
        return Optional.of("staged_modified");
      }
      moved.put(text(move, "path"), bytes);
    }
    return Optional.empty();
  }

  /// Holds each design file to its guard and applies its edits to what the next offer sees.
  private static Optional<String> checkDesigns(List<JsonNode> files, Left left) throws IOException {
    for (JsonNode change : files) {
      Path file = path(text(change, "uri"));
      var held = left.design(file);
      JsonNode fingerprint = change.path("fingerprint");
      boolean unchanged =
          fingerprint.isNull()
              ? held.isEmpty()
              : held.isPresent()
                  && Fingerprint.of(held.orElseThrow()).text().equals(fingerprint.stringValue());
      if (!unchanged) return Optional.of("design_modified");
      var before = new String(held.orElse(new byte[0]), StandardCharsets.UTF_8);
      left.designs()
          .put(file, applied(before, change.path("edits")).getBytes(StandardCharsets.UTF_8));
    }
    return Optional.empty();
  }

  /// The text with ascending edits that do not overlap applied, their positions counted in UTF-16
  /// code units.
  static String applied(String text, JsonNode edits) {
    var result = new StringBuilder();
    int end = 0;
    for (JsonNode edit : edits) {
      int start = offset(text, edit.path("range").path("start"));
      if (start < end) throw new AssertionError("edits overlap or are out of order: " + edits);
      result.append(text, end, start).append(text(edit, "newText"));
      end = offset(text, edit.path("range").path("end"));
    }
    return result.append(text.substring(end)).toString();
  }

  private static int offset(String text, JsonNode position) {
    int offset = 0;
    for (int line = 0; line < position.path("line").intValue(); line++) {
      offset = text.indexOf('\n', offset) + 1;
      if (offset == 0) throw new AssertionError("a position past the last line: " + position);
    }
    return offset + position.path("character").intValue();
  }

  /// Replaces every destination of the set at once. A store file moved by several offers, or a
  /// design file several edit, is written once, with what the last of them leaves.
  static Undo commit(List<Offer> set) throws IOException {
    var writes = new LinkedHashMap<Path, byte[]>();
    var left = new Left();
    for (Offer offer : set) {
      JsonNode changes = offer.result().path("edit").path("documentChanges");
      writes.put(
          path(text(changes.get(0), "newUri")),
          Files.readAllBytes(path(text(changes.get(0), "oldUri"))));
      var files = new ArrayList<JsonNode>();
      for (int index = 1; index < changes.size(); index++) {
        JsonNode change = changes.get(index);
        if (text(change, "kind").equals("designFile")) {
          files.add(change);
          continue;
        }
        for (JsonNode move : change.path("files")) {
          writes.put(path(text(move, "newUri")), Files.readAllBytes(path(text(move, "oldUri"))));
        }
      }
      if (checkDesigns(files, left).isPresent()) {
        throw new AssertionError("a set is committed only once its checks pass");
      }
    }
    writes.putAll(left.designs());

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
