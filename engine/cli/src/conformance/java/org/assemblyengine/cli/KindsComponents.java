package org.assemblyengine.cli;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;

/// Writes the lock and the components of a site from the `kinds.txt` of a fixture case: one test
/// component for each `component` line, built when the test runs, that registers the kinds, the
/// settings group and the members the lines give and lowers nothing. A `libraries.txt` locks the
/// libraries whose files the case holds, each under the digest its files have.
final class KindsComponents {
  private static final String API = "0.5.17";
  private static final String PACKAGE = "fixture.gen.";
  private static final String NEWLINE = "\n";
  private static final long DOS_EPOCH = 315532800000L;

  private KindsComponents() {}

  /// What the writing left in the site, to take out again before the files are compared.
  ///
  /// @param libraries the directory of each library as the case names it, by the directory it is
  ///   now in
  record Written(Map<Path, Path> libraries) {}

  /// Writes `.ae-world/components`, the libraries' directories and `world.lock` into a copy of a
  /// case's site.
  static Written write(Path site, Path kinds, Path libraries) throws IOException {
    var jars = new TreeMap<String, String>();
    Path components = Files.createDirectories(site.resolve(".ae-world/components"));
    for (var component : components(Files.readAllLines(kinds, StandardCharsets.UTF_8)).entrySet()) {
      byte[] jar = jar(component.getKey(), component.getValue());
      String digest = sha256(jar);
      Files.write(components.resolve(digest + ".jar"), jar);
      jars.put(component.getKey(), digest);
    }

    var moved = new LinkedHashMap<Path, Path>();
    var locked = new TreeMap<String, String>();
    if (libraries != null) {
      for (String line : Files.readAllLines(libraries, StandardCharsets.UTF_8)) {
        List<String> fields = List.of(line.split(" "));
        Path named = site.resolve(".ae-world/libraries").resolve(fields.get(1));
        Files.writeString(
            named.resolve("library.json"),
            "{\"uses\": ["
                + fields.subList(2, fields.size()).stream()
                    .map(id -> "\"" + id + "\"")
                    .collect(Collectors.joining(", "))
                + "]}\n",
            StandardCharsets.UTF_8);
        String digest = fingerprint(named);
        Path real = site.resolve(".ae-world/libraries").resolve(digest);
        Files.move(named, real);
        moved.put(real, named);
        locked.put(fields.get(0), "sha256:" + digest);
      }
    }

    Files.writeString(site.resolve("world.lock"), lock(jars, locked), StandardCharsets.UTF_8);
    return new Written(moved);
  }

  /// Takes out what [#write] left in the site, so that what is left is the case's own files.
  static void remove(Path site, Written written) throws IOException {
    CaseFiles.delete(site.resolve(".ae-world/components"));
    Files.deleteIfExists(site.resolve("world.lock"));
    for (var library : written.libraries().entrySet()) {
      Files.deleteIfExists(library.getKey().resolve("library.json"));
      Files.move(library.getKey(), library.getValue());
    }
  }

  private static String lock(Map<String, String> components, Map<String, String> libraries) {
    return "{\n  \"components\": {\n"
        + entries(components)
        + "  },\n  \"libraries\": {\n"
        + entries(libraries)
        + "  }\n}\n";
  }

  private static String entries(Map<String, String> digests) {
    var joined = new ArrayList<String>();
    digests.forEach((id, digest) ->
        joined.add(
            "    \""
                + id
                + "\": \""
                + (digest.startsWith("sha256:") ? "" : "sha256:")
                + digest
                + "\""));
    return String.join(",\n", joined) + (joined.isEmpty() ? "" : NEWLINE);
  }

  // The kinds ---------------------------------------------------------------------------------

  /// The source of the entry of each component, by the component's id.
  private static Map<String, String> components(List<String> lines) {
    var result = new LinkedHashMap<String, String>();
    declarations(lines)
        .forEach((component, declarations) -> {
          String registrations =
              declarations.stream().map(Declaration::registration).collect(Collectors.joining());
          result.put(component, entry(pack(component), registrations));
        });
    return result;
  }

  /// Fixture order determines registration order and is part of the generated jar's identity.
  private static Map<String, List<Declaration>> declarations(List<String> lines) {
    var components = new LinkedHashMap<String, List<Declaration>>();
    List<Declaration> current = new ArrayList<>();
    Declaration owner = null;
    for (String line : lines) {
      List<String> fields = List.of(line.split(" "));
      switch (fields.getFirst()) {
        case "component" ->
            current = components.computeIfAbsent(fields.get(1), _ -> new ArrayList<>());
        case "kind" -> {
          var kind = fields.size() > 2 ? Registration.PART : Registration.ELEMENT;
          owner = new Declaration(fields.get(1), kind, new ArrayList<>());
          current.add(owner);
        }
        case "group" -> {
          owner = new Declaration(fields.get(1), Registration.SETTINGS, new ArrayList<>());
          current.add(owner);
        }
        case "member", "field" -> {
          if (owner == null) {
            throw new IllegalArgumentException("no kind or settings group for " + line);
          }
          if (fields.getFirst().equals("member")) {
            owner.members().add(new Declared(fields.subList(1, fields.size()), new ArrayList<>()));
          } else {
            owner.addField(fields.get(1), fields.subList(2, fields.size()));
          }
        }
        default -> {
          // A read, a feature or a lowerer belongs to a case of the language fixtures.
        }
      }
    }

    return components;
  }

  /// The registry entry and constructor used for a fixture declaration.
  private enum Registration {
    ELEMENT,
    PART,
    SETTINGS
  }

  /// One registration with members and fields in the order the fixture declares them.
  private record Declaration(String name, Registration kind, List<Declared> members) {
    void addField(String memberName, List<String> field) {
      members.stream()
          .filter(member -> member.name().equals(memberName))
          .findFirst()
          .orElseThrow(
              () -> new IllegalArgumentException("unknown member " + name + "." + memberName))
          .nested()
          .add(new Declared(field, new ArrayList<>()));
    }

    String registration() {
      String arguments =
          "new Name(\""
              + name
              + "\"), List.of("
              + members.stream().map(KindsComponents::member).collect(Collectors.joining(", "))
              + ")";
      return switch (kind) {
        case ELEMENT -> "    registry.elementKind(ElementKind.dataOnly(" + arguments + "));\n";
        case PART -> "    registry.partKind(new PartKind(" + arguments + ", new NoParts()));\n";
        case SETTINGS -> "    registry.settings(new SettingsDeclaration(" + arguments + "));\n";
      };
    }
  }

  /// A member or a field as `name type presence [words]` writes it, with its fields.
  private record Declared(List<String> fields, List<Declared> nested) {
    String name() {
      return fields.get(0);
    }

    String type() {
      return fields.get(1);
    }

    boolean optional() {
      return fields.get(2).equals("optional");
    }

    List<String> words() {
      return fields.subList(3, fields.size());
    }
  }

  private static String member(Declared declared) {
    String name = "new Name(\"" + declared.name() + "\")";
    String made =
        switch (declared.type()) {
          case "CHOICE" ->
              "Member.choice("
                  + name
                  + declared.words().stream()
                      .map(word -> ", \"" + word + "\"")
                      .collect(Collectors.joining())
                  + ")";
          case "RECORDS" ->
              "Member.records("
                  + name
                  + declared.nested().stream()
                      .map(field -> ", " + member(field))
                      .collect(Collectors.joining())
                  + ")";
          case "ELEMENTS" -> "Member.elements(" + name + ")";
          case "SOLVED" -> "Member.solvedDataFile(" + name + ")";
          case "NUMBER" -> "Member.number(" + name + ")";
          default -> "Member.required(" + name + ", Member.Type." + declared.type() + ")";
        };
    return declared.optional() ? "Member.optional(" + made + ")" : made;
  }

  /// The package of a component's classes, which is its own so that no two components share a
  /// class.
  private static String pack(String id) {
    return PACKAGE + id.replace('.', '_').replace('-', '_');
  }

  private static String entry(String pack, String registrations) {
    return """
    package %s;

    import java.util.List;
    import java.util.Map;
    import org.assemblyengine.extension.api.Component;
    import org.assemblyengine.extension.api.ElementKind;
    import org.assemblyengine.extension.api.Member;
    import org.assemblyengine.extension.api.Name;
    import org.assemblyengine.extension.api.PartKind;
    import org.assemblyengine.extension.api.Registry;
    import org.assemblyengine.extension.api.SettingsDeclaration;
    import org.assemblyengine.extension.api.Element;
    import org.assemblyengine.extension.api.lowering.Part;
    import org.assemblyengine.extension.api.lowering.PartLowerer;
    import org.assemblyengine.extension.api.space.Position;

    public final class Entry implements Component {
      @Override
      public void register(Registry registry) {
    %s  }

      public static final class NoParts implements PartLowerer {
        @Override
        public Map<Position, Part> lower(Element element) {
          return Map.of();
        }
      }
    }
    """
        .formatted(pack, registrations);
  }

  // The jar -----------------------------------------------------------------------------------

  /// The jar of a component: its descriptor and the classes of its source, every entry stored and
  /// dated as the fixtures' jars are, so that the same kinds give the same bytes.
  private static byte[] jar(String id, String source) throws IOException {
    Path classes = Files.createTempDirectory("kinds-classes");
    try {
      var compiler = ToolProvider.getSystemJavaCompiler();
      JavaFileObject unit =
          new SimpleJavaFileObject(
              URI.create("string:///" + pack(id).replace('.', '/') + "/Entry.java"),
              JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
              return source;
            }
          };
      var task =
          compiler.getTask(
              null,
              null,
              null,
              List.of(
                  "--release",
                  "25",
                  "-g:none",
                  "-proc:none",
                  "-classpath",
                  System.getProperty("java.class.path"),
                  "-d",
                  classes.toString()),
              null,
              List.of(unit));
      if (!task.call()) {
        throw new IllegalStateException("the test component of " + id + " does not compile");
      }

      var entries = new TreeMap<String, byte[]>();
      entries.put(
          "component.json",
          ("{\n  \"id\": \""
                  + id
                  + "\",\n  \"api\": \""
                  + API
                  + "\",\n  \"requires\": [],\n  \"exports\": [],\n  \"entry\": \""
                  + pack(id)
                  + ".Entry\"\n}\n")
              .getBytes(StandardCharsets.UTF_8));
      try (Stream<Path> walk = Files.walk(classes)) {
        for (Path file : walk.filter(Files::isRegularFile).sorted().toList()) {
          entries.put(
              classes.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
        }
      }

      var out = new ByteArrayOutputStream();
      try (var zip = new ZipOutputStream(out)) {
        for (var entry : entries.entrySet()) {
          var stored = new ZipEntry(entry.getKey());
          var crc = new CRC32();
          crc.update(entry.getValue());
          stored.setMethod(ZipEntry.STORED);
          stored.setSize(entry.getValue().length);
          stored.setCompressedSize(entry.getValue().length);
          stored.setCrc(crc.getValue());
          stored.setTime(DOS_EPOCH);
          zip.putNextEntry(stored);
          zip.write(entry.getValue());
          zip.closeEntry();
        }
      }
      return out.toByteArray();
    } finally {
      CaseFiles.delete(classes);
    }
  }

  // The digests -------------------------------------------------------------------------------

  private static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  /// The fingerprint of a library's directory, as the components contract gives it.
  private static String fingerprint(Path directory) throws IOException {
    var pairs = new ArrayList<JsonValue>();
    var files =
        new TreeMap<String, Path>(org.assemblyengine.canonical.json.CodePointOrder.INSTANCE);
    try (Stream<Path> walk = Files.walk(directory)) {
      for (Path file : walk.filter(Files::isRegularFile).toList()) {
        files.put(directory.relativize(file).toString().replace('\\', '/'), file);
      }
    } catch (UncheckedIOException failure) {
      throw failure.getCause();
    }
    files.forEach((path, file) -> {
      try {
        pairs.add(
            new JsonArray(
                List.of(
                    new JsonString(path),
                    new JsonString(Fingerprint.of(Files.readAllBytes(file)).text()))));
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
    });
    return Fingerprint.of(new JsonArray(pairs)).digits();
  }
}
