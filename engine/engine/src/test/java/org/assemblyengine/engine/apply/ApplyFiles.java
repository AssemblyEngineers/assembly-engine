package org.assemblyengine.engine.apply;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.plan.directory.PlanReader;
import org.assemblyengine.engine.plan.directory.PlanReading;
import org.assemblyengine.engine.store.StoreReader;
import org.assemblyengine.engine.store.StoredKind;

/// Files belonging to one apply test's temporary site.
record ApplyFiles(Path site) {
  /// Writes a file of the site, in which `{site}` stands for the site's directory as it is written
  /// in a JSON string.
  void write(String path, String content) throws IOException {
    Path file = site.resolve(path);
    String folder = JsonPaths.inString(site.toString());

    Files.createDirectories(file.getParent());
    Files.writeString(file, content.replace("{site}", folder), StandardCharsets.UTF_8);
  }

  String store(StoredKind kind, byte[] bytes) throws IOException {
    String digest = StoreReader.digest(bytes);
    Path file = site.resolve(kind.path(digest));

    Files.createDirectories(file.getParent());
    Files.write(file, bytes);

    return digest;
  }

  // The names and contents of the files under the site, so a test can tell that a run changed none.
  Map<String, String> files() throws IOException {
    try (var paths = Files.walk(site)) {
      var files = new TreeMap<String, String>();

      for (Path path : paths.filter(Files::isRegularFile).toList()) {
        files.put(
            site.relativize(path).toString(), Fingerprint.of(Files.readAllBytes(path)).text());
      }

      return files;
    }
  }

  // Writes the receipt of a stage as an earlier apply left it, done or failed, with the request
  // that stage sends.
  PlanReading.Accepted readPlan(String id) throws IOException {
    return switch (PlanReader.read(site, id)) {
      case org.assemblyengine.engine.reader.Reading.Accepted(var value) -> value;
      case org.assemblyengine.engine.reader.Reading.Refused(var refusal) ->
          throw new AssertionError(refusal);
    };
  }

  String receipt(String id) throws IOException {
    return Files.readString(
        site.resolve("receipts/" + id + "/receipt.json"), StandardCharsets.UTF_8);
  }
}
