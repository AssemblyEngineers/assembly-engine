package org.assemblyengine.engine.registry;

import fixture.sockets.first.First;
import fixture.sockets.music.Music;
import fixture.sockets.music.Music.OtherTone;
import fixture.sockets.music.Music.Tone;
import fixture.sockets.second.Second;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.store.RegistryFiles;

/// Builds the component archives from the fixture classes for a site or a world.
public final class SocketSite {
  public static final String OWNER = "sample.music";
  private final RegistryFiles files;
  private final Map<String, Fingerprint> components = new TreeMap<>();

  /// Starts a new lock for the given site or world store.
  public SocketSite(RegistryFiles files) {
    this.files = files;
  }

  /// Installs the opener and its two exported interfaces.
  public void music() throws IOException {
    add(
        OWNER,
        Music.class,
        List.of(),
        List.of(Tone.class.getPackageName()),
        Tone.class,
        OtherTone.class);
  }

  /// Changing only the providers' IDs moves their callbacks across the opener.
  public void trio(String first, String second) throws IOException {
    music();
    add(first, First.class, List.of(OWNER), List.of());
    add(second, Second.class, List.of(OWNER), List.of());
    lock();
  }

  /// Installs the entry and its helpers at the first API level supporting sockets.
  public void add(
      String id, Class<?> entry, List<String> requires, List<String> exports, Class<?>... helpers)
      throws IOException {
    addAtLevel("0.5.38", id, entry, requires, exports, helpers);
  }

  /// Writes a component archive at the declared API level and records its fingerprint.
  public void addAtLevel(
      String level,
      String id,
      Class<?> entry,
      List<String> requires,
      List<String> exports,
      Class<?>... helpers)
      throws IOException {
    var descriptor =
        """
        {"id":"%s","api":"%s","requires":[%s],"exports":[%s],"entry":"%s"}
        """
            .formatted(id, level, quoted(requires), quoted(exports), entry.getName());
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      String manifest = "Manifest-Version: 1.0\r\nImplementation-Version: 1.0.0\r\n\r\n";
      write(zip, "META-INF/MANIFEST.MF", manifest.getBytes(StandardCharsets.UTF_8));
      write(zip, "component.json", descriptor.getBytes(StandardCharsets.UTF_8));
      writeClass(zip, entry);
      for (Class<?> helper : helpers) writeClass(zip, helper);
    }
    var fingerprint = Fingerprint.of(bytes.toByteArray());
    var path = files.root().resolve(files.jar(fingerprint));
    Files.createDirectories(path.getParent());
    Files.write(path, bytes.toByteArray());
    components.put(id, fingerprint);
  }

  /// Replaces the lock with the components installed by this builder.
  public void lock() throws IOException {
    var entries =
        components.entrySet().stream()
            .map(entry -> "\"%s\":\"%s\"".formatted(entry.getKey(), entry.getValue().text()))
            .toList();
    Files.writeString(
        files.root().resolve(files.lock()),
        "{\"components\":{" + String.join(",", entries) + "},\"libraries\":{}}");
  }

  private static String quoted(List<String> names) {
    return String.join(",", names.stream().map(name -> "\"" + name + "\"").toList());
  }

  /// Includes the compiled class bytes so the component loader defines its own copy.
  private static void writeClass(ZipOutputStream zip, Class<?> type) throws IOException {
    String path = type.getName().replace('.', '/') + ".class";
    try (var source = type.getResourceAsStream("/" + path)) {
      write(zip, path, Objects.requireNonNull(source, path).readAllBytes());
    }
  }

  /// Fixes the entry timestamp so identical inputs give identical archives.
  private static void write(ZipOutputStream zip, String name, byte[] data) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTime(0);
    zip.putNextEntry(entry);
    zip.write(data);
    zip.closeEntry();
  }
}
