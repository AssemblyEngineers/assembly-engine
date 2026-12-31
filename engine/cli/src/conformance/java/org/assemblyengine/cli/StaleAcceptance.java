package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;

/// A client that accepts the review set of a run whole, as a reference for the conformance run: it
/// checks every offer of the set in solve order before it changes a file, refuses the set with the
/// first refusal, and otherwise commits every replacement together with one undo that restores
/// them.
final class StaleAcceptance {
  private StaleAcceptance() {}

  /// A set refused at the offer of an element.
  record Refusal(String reason, String element) {}

  /// What accepting a set changed, for one undo step.
  record Undo(Map<Path, byte[]> replaced, Set<Path> created, List<Path> directories) {
    /// Restores every destination to what it was before the acceptance.
    void run() throws IOException {
      for (var file : replaced.entrySet()) Files.write(file.getKey(), file.getValue());
      for (Path file : created) Files.deleteIfExists(file);
      for (Path directory : directories) Files.delete(directory);
    }
  }

  /// One saved result of the set, with the element it solved.
  record Offer(String element, JsonNode result) {}

  /// The old reader checks only the original three kinds. A world client must recognize both
  /// trailing entries, check every copy of the final table and submit the unmodified set.
  record WorldReview(Path site, List<Offer> offers, List<Offer> edits, String table) {
    static WorldReview read(Path directoryRoot, List<Offer> offers) throws IOException {
      Path site = directoryRoot.toRealPath();
      assertEquals("unknown_change", refusal(site, offers).orElseThrow().reason());
      var edits = new ArrayList<Offer>();
      var proof = new ArrayList<JsonValue>();
      Path target = site.resolve(StaleBindings.TABLE);
      var expected = StaleBindings.current(target);
      expected.omitMissing(site);
      String prior =
          Files.exists(target) ? Fingerprint.of(Files.readAllBytes(target)).text() : null;
      byte[] table = null;
      String fingerprint =
          text(SolveGuardConformanceTest.guard(offers.getFirst().result()), "fingerprint");
      for (Offer offer : offers) {
        JsonNode result = offer.result().deepCopy();
        assertEquals(fingerprint, text(SolveGuardConformanceTest.guard(result), "fingerprint"));
        var changes = (ArrayNode) result.path("edit").path("documentChanges");
        changes.remove(changes.size() - 1);
        var directory = site.resolve(".ae-world/jobs").resolve(text(result, "job"));
        var evidence = Fingerprint.of(Files.readAllBytes(directory.resolve("evidence.json")));
        var edit =
            (ReadResult.Accepted)
                CanonicalJson.read(result.path("edit").toString().getBytes(StandardCharsets.UTF_8));
        proof.add(
            new JsonObject(
                Map.of(
                    "job", new JsonString(text(result, "job")),
                    "edit", edit.value(),
                    "evidence", new JsonString(evidence.text()))));
        var binding = changes.remove(changes.size() - 1);
        assertEquals("solutionBindings", text(binding, "kind"));
        assertEquals(5, binding.size());
        Path staged = directory.resolve("bindings.json");
        assertEquals(staged.toUri().toString(), text(binding, "oldUri"));
        assertEquals(target.toUri().toString(), text(binding, "newUri"));
        assertEquals(prior, binding.path("previousFingerprint").stringValue());
        assertTrue(binding.has("previousFingerprint"));
        byte[] bytes = Files.readAllBytes(staged);
        assertEquals(Fingerprint.of(bytes).text(), text(binding, "fingerprint"));
        if (table != null) assertArrayEquals(table, bytes);
        table = bytes;
        for (var change : changes) {
          if (!"solvedFile".equals(text(change, "kind"))) continue;
          String prefix = offer.element() + ".";
          Path destination = path(text(change, "newUri"));
          assertEquals(site.resolve("bay/data/solved"), destination.getParent());
          String filename = destination.getFileName().toString();
          assertTrue(filename.startsWith(prefix), filename);
          expected.bind(
              offer.element(),
              filename.substring(prefix.length()),
              Files.readAllBytes(path(text(change, "oldUri"))));
        }
        edits.add(new Offer(offer.element(), result));
      }
      assertArrayEquals(expected.bytes(), table);
      var schema = SolveConformanceTest.schema("solution-bindings.schema.json");
      var errors = schema.validate(new ObjectMapper().readTree(table));
      assertTrue(errors.isEmpty(), errors::toString);
      assertEquals(Fingerprint.of(new JsonArray(proof)).text(), fingerprint);
      return new WorldReview(
          site, List.copyOf(offers), edits, new String(table, StandardCharsets.UTF_8));
    }

    Optional<Refusal> check() throws IOException {
      return check(SolveGuardConformanceTest.selectors(site));
    }

    Optional<Refusal> check(List<String> selectors) throws IOException {
      var refused = refusal(site, edits);
      SolveGuardConformanceTest.check(
          site,
          offers.stream().map(Offer::result).toList(),
          new ObjectMapper().createObjectNode(),
          refused.isEmpty(),
          selectors);
      return refused;
    }

    Undo commit() throws IOException {
      return commit(SolveGuardConformanceTest.selectors(site));
    }

    Undo commit(List<String> selectors) throws IOException {
      if (check(selectors).isPresent()) throw new AssertionError("refused world review");
      return StaleAcceptance.commit(
          edits, Map.of(site.resolve(StaleBindings.TABLE), table.getBytes(StandardCharsets.UTF_8)));
    }
  }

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

  /// The entries of one offer by their kind, the solved files in the order of the offer.
  private record Entries(List<JsonNode> solved, List<JsonNode> stores, List<JsonNode> designs) {
    /// Sorts the entries, and refuses a kind that the client does not know and entries that are not
    /// in the order of an offer: the solved files, at most one store, the design files.
    static Optional<Entries> of(JsonNode changes) {
      var entries = new Entries(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
      for (JsonNode change : changes) {
        switch (text(change, "kind")) {
          case "solvedFile" -> entries.solved().add(change);
          case "solverStore" -> entries.stores().add(change);
          case "designFile" -> entries.designs().add(change);
          default -> {
            return Optional.empty();
          }
        }
      }
      return Optional.of(entries);
    }

    boolean inOrder(JsonNode changes) {
      var expected = new ArrayList<>(solved);
      expected.addAll(stores);
      expected.addAll(designs);
      var given = new ArrayList<JsonNode>();
      changes.forEach(given::add);
      return !solved.isEmpty() && stores.size() <= 1 && given.equals(expected) && membersInOrder();
    }

    /// The first member's file is staged as `solution`, which tells it apart. The others follow in
    /// code point order of their members, each staged under its member's name.
    private boolean membersInOrder() {
      String previous = "";
      for (int index = 0; index < solved.size(); index++) {
        String destination = text(solved.get(index), "newUri");
        String member = destination.substring(destination.lastIndexOf('.') + 1);
        String source = text(solved.get(index), "oldUri");
        if (!source.endsWith(index == 0 ? "/solution" : "/solution." + member)) return false;
        if (index > 0 && member.compareTo(previous) <= 0) return false;
        previous = index == 0 ? "" : member;
      }
      return true;
    }
  }

  /// The checks of one offer, which also add what it moves and edits to what later offers see.
  private static Optional<String> check(Path site, JsonNode changes, Left left) throws IOException {
    if (changes.isMissingNode()) return Optional.of("no_offer");
    var sorted = Entries.of(changes);
    if (sorted.isEmpty()) return Optional.of("unknown_change");
    var entries = sorted.orElseThrow();
    if (!entries.inOrder(changes)) return Optional.of("wrong_order");

    JsonNode first = entries.solved().getFirst();
    for (JsonNode solved : entries.solved()) {
      var refusal = checkSolved(solved, first, left);
      if (refusal.isPresent()) return refusal;
    }
    for (JsonNode store : entries.stores()) {
      var refusal = checkGuard(site, store, first, left);
      if (refusal.isPresent()) return refusal;
    }
    for (JsonNode solved : entries.solved()) {
      if (!Fingerprint.of(Files.readAllBytes(path(text(solved, "oldUri"))))
          .text()
          .equals(text(solved, "solutionFingerprint"))) {
        return Optional.of("staged_modified");
      }
    }
    for (JsonNode store : entries.stores()) {
      var refusal = checkStore(store, left);
      if (refusal.isPresent()) return refusal;
    }
    return checkDesigns(entries.designs(), left);
  }

  /// The guards of one solved file: the design text, which is that of the whole offer, and what is
  /// at its destination.
  private static Optional<String> checkSolved(JsonNode solved, JsonNode first, Left left)
      throws IOException {
    for (String guard : List.of("designUri", "version", "designFingerprint")) {
      if (!solved.path(guard).equals(first.path(guard))) return Optional.of("guard_mismatch");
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
    return unchanged ? Optional.empty() : Optional.of("destination_modified");
  }

  /// The store's own guard, and its tie to the design and to the first solved file.
  private static Optional<String> checkGuard(Path site, JsonNode store, JsonNode first, Left left)
      throws IOException {
    String directory = text(store, "directory");
    String component = pathComponent(store);
    Path root = directory.startsWith("bay/") ? site.resolve("bay") : site;
    String actual =
        SolverStore.fingerprint(root, component, left.stores().getOrDefault(component, Map.of()));
    if (!actual.equals(text(store, "fingerprint"))) return Optional.of("store_modified");
    return text(store, "designFingerprint").equals(text(first, "designFingerprint"))
            && text(store, "solutionFingerprint").equals(text(first, "solutionFingerprint"))
        ? Optional.empty()
        : Optional.of("guard_mismatch");
  }

  private static Optional<String> checkStore(JsonNode store, Left left) throws IOException {
    var moved = left.stores().computeIfAbsent(pathComponent(store), _ -> new LinkedHashMap<>());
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
    return commit(set, Map.of());
  }

  private static Undo commit(List<Offer> set, Map<Path, byte[]> extra) throws IOException {
    var writes = new LinkedHashMap<Path, byte[]>();
    var left = new Left();
    for (Offer offer : set) {
      var entries = Entries.of(offer.result().path("edit").path("documentChanges")).orElseThrow();
      for (JsonNode solved : entries.solved()) {
        writes.put(path(text(solved, "newUri")), Files.readAllBytes(path(text(solved, "oldUri"))));
      }
      for (JsonNode store : entries.stores()) {
        for (JsonNode move : store.path("files")) {
          writes.put(path(text(move, "newUri")), Files.readAllBytes(path(text(move, "oldUri"))));
        }
      }
      if (checkDesigns(entries.designs(), left).isPresent()) {
        throw new AssertionError("a set is committed only once its checks pass");
      }
    }
    writes.putAll(left.designs());
    writes.putAll(extra);

    var replaced = new LinkedHashMap<Path, byte[]>();
    var created = new LinkedHashSet<Path>();
    var directories = new LinkedHashSet<Path>();
    for (Path destination : writes.keySet()) {
      if (Files.exists(destination)) {
        replaced.put(destination, Files.readAllBytes(destination));
      } else {
        created.add(destination);
        for (Path parent = destination.getParent();
            Files.notExists(parent);
            parent = parent.getParent()) {
          directories.add(parent);
        }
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
    // Empty store owner directories affect the next offer's fingerprint.
    var remove =
        directories.stream()
            .sorted(java.util.Comparator.comparingInt(Path::getNameCount).reversed())
            .toList();
    return new Undo(replaced, created, remove);
  }

  private static String text(JsonNode node, String member) {
    return node.path(member).stringValue();
  }

  private static String pathComponent(JsonNode store) {
    String directory = text(store, "directory");
    return directory.substring(directory.lastIndexOf('/') + 1);
  }

  private static Path path(String uri) {
    return Path.of(URI.create(uri));
  }
}
