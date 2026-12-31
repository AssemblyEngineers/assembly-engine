package org.assemblyengine.engine.conversion.evidence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.ReadResult;

/// An abandoned empty ledger owns no jobs. Registered jobs still need terminal results.
final class LegacyJobs {
  static final String ROOT = ".ae/jobs";

  private LegacyJobs() {}

  /// Verify the set of registered directories without taking ownership of a previous session.
  static boolean settled(Path root, List<ArchiveEntry> entries, List<String> gaps)
      throws IOException {
    var registered = new LinkedHashSet<String>();
    var jobs = new LinkedHashSet<String>();
    for (var entry : entries) {
      if (!entry.path().startsWith(ROOT + "/")) continue;
      String name = entry.path().substring(ROOT.length() + 1);
      if (name.contains("/")) continue;
      if (LockedInput.ledger(name) && entry.fingerprint().isPresent()) {
        if (entry.size() == 0) continue;
        if (!register(root.resolve(entry.path()), registered, gaps)) return false;
      } else if (name.matches("[0-9a-f]{64}") && entry.fingerprint().isEmpty()) {
        jobs.add(name);
      } else {
        return false;
      }
    }
    if (!registered.containsAll(jobs) || jobs.size() + gaps.size() != registered.size())
      return false;
    for (String id : jobs) {
      if (!terminal(root.resolve(ROOT).resolve(id), id)) return false;
    }
    return true;
  }

  /// Ledger IDs are newline-terminated, unique and registered before the job directory is created.
  private static boolean register(Path ledger, Set<String> registered, List<String> gaps)
      throws IOException {
    String text;
    try (var input = LockedInput.open(ledger)) {
      text = new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    }
    if (!text.endsWith("\n")) return false;
    var ids = List.of(text.substring(0, text.length() - 1).split("\n", -1));
    var missing = new java.util.ArrayList<String>();
    for (String id : ids) {
      if (!id.matches("[0-9a-f]{64}") || !registered.add(id)) return false;
      if (Files.notExists(ledger.resolveSibling(id), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
        missing.add(ROOT + "/" + id);
      }
    }
    if (!missing.isEmpty()) {
      // A refused multi-solve retains the last result and removes all of its earlier jobs.
      if (missing.size() != ids.size() - 1
          || !refused(ledger.resolveSibling(ids.getLast()).resolve("result.json"))) return false;
      gaps.addAll(missing);
    }
    return true;
  }

  /// A missing prefix can only be explained by a retained terminal refusal.
  private static boolean refused(Path result) throws IOException {
    if (!Files.isRegularFile(result, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
    byte[] bytes = Files.readAllBytes(result);
    if (bytes.length == 0
        || !(CanonicalJson.read(Arrays.copyOf(bytes, bytes.length - 1))
            instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)) {
      return false;
    }
    return new JsonString("stopped").equals(object.members().get("outcome"))
        || new JsonString("failed").equals(object.members().get("outcome"));
  }

  /// A standalone worker stores one canonical result and a final newline before releasing the job.
  private static boolean terminal(Path directory, String id) throws IOException {
    Path result = directory.resolve("result.json");
    if (!Files.isRegularFile(result, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
    byte[] bytes = Files.readAllBytes(result);
    if (bytes.length == 0
        || bytes[bytes.length - 1] != '\n'
        || !(CanonicalJson.read(Arrays.copyOf(bytes, bytes.length - 1))
            instanceof ReadResult.Accepted accepted)
        || !(accepted.value() instanceof JsonObject object)
        || !new JsonString(id).equals(object.members().get("job"))
        || !(object.members().get("outcome") instanceof JsonString outcome)
        || !(object.members().get("files") instanceof JsonArray files)) {
      return false;
    }
    if (!Set.of("done", "stopped", "failed").contains(outcome.value())) return false;
    for (var item : files.elements()) {
      if (!(item instanceof JsonString file) || !file.value().startsWith(ROOT + "/" + id + "/"))
        return false;
      ArchiveEntry.checkPath(file.value());
      String relative = file.value().substring(ROOT.length() + id.length() + 2);
      if (!Files.isRegularFile(
          directory.resolve(relative), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return false;
    }
    return true;
  }
}
