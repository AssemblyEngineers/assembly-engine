package org.assemblyengine.engine.plan;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.editor.EditorInputs;

/// A site that locks the component `fixture.presentation`, whose kind `profile` declares every
/// presentation fact and lowers each scalar through the fallback accessors. Its element `unset`
/// leaves every scalar out, and its element `written` writes each one.
public final class PresentedSite {
  /// The stored snapshot and registry the site's compile selects.
  public static final EditorInputs STORED =
      new EditorInputs(
          Optional.of(new DigestPrefix("bda5")), Optional.of(new DigestPrefix("4b69")));

  private static final String COMPONENT = "fixture.presentation";
  private static final List<String> CLASSES =
      List.of("fixture/presentation/Entry.class", "fixture/presentation/Profile.class");

  private PresentedSite() {}

  /// Writes the designs, the component's jar and the lock into the site, and copies the stored
  /// snapshot and registry of the fixtures' `plan-determinism` site.
  public static void install(Path site, Path fixtures) throws IOException {
    Files.writeString(
        site.resolve("site.ae"),
        """
        site presentation {
          language = 1
          dimension = "minecraft:overworld"
          bounds = { min = [0, -1, 0] max = [15, 15, 15] }
          uses = ["fixture.presentation"]
        }
        """,
        StandardCharsets.UTF_8);
    Files.writeString(
        site.resolve("profiles.ae"),
        """
        profile unset {
          rows = [{ area = { min = [0, 0, 0] max = [0, 0, 0] } }]
        }

        profile written {
          height = 12
          grade = 2
          mode = change
          rows = [{ area = { min = [1, 0, 0] max = [1, 0, 0] } rise = 0 slope = 1 edge = closed }]
        }
        """,
        StandardCharsets.UTF_8);

    byte[] jar = jar();
    Fingerprint fingerprint = Fingerprint.of(jar);
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\""
            + COMPONENT
            + "\":\""
            + fingerprint.text()
            + "\"},\"libraries\":{}}\n",
        StandardCharsets.UTF_8);

    Path stored = fixtures.resolve("plan-determinism/site/.ae");
    copy(stored.resolve("snapshots"), site.resolve(".ae/snapshots"));
    copy(stored.resolve("registry"), site.resolve(".ae/registry"));
  }

  // The component's descriptor and classes, as stored entries the loader reads.
  private static byte[] jar() throws IOException {
    String descriptor =
        "{\"id\":\""
            + COMPONENT
            + "\",\"api\":\"0.5.15\",\"requires\":[],\"exports\":[],"
            + "\"entry\":\"fixture.presentation.Entry\"}\n";
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      stored(zip, "component.json", descriptor.getBytes(StandardCharsets.UTF_8));
      for (String name : CLASSES) {
        try (InputStream in = PresentedSite.class.getResourceAsStream("/" + name)) {
          stored(zip, name, Objects.requireNonNull(in, name).readAllBytes());
        }
      }
    }
    return bytes.toByteArray();
  }

  private static void stored(ZipOutputStream zip, String name, byte[] data) throws IOException {
    var crc = new CRC32();
    crc.update(data);

    var entry = new ZipEntry(name);
    entry.setMethod(ZipEntry.STORED);
    entry.setSize(data.length);
    entry.setCompressedSize(data.length);
    entry.setCrc(crc.getValue());

    zip.putNextEntry(entry);
    zip.write(data);
    zip.closeEntry();
  }

  private static void copy(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target, StandardCopyOption.REPLACE_EXISTING);
        }
      }
    }
  }
}
