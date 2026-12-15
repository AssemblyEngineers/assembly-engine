package org.assemblyengine.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.spi.ToolProvider;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonBoolean;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;

/// Turns the authored fixture declarations into locked jars that call the extension API.
final class MemberPresentationFixture {
  private static final LocalDateTime ARCHIVE_TIME = LocalDateTime.of(2000, 1, 1, 0, 0);

  private MemberPresentationFixture() {}

  static Map<String, byte[]> compile(Path base, Path scratch) throws IOException {
    return compile(base, scratch, "0.5.23");
  }

  /// Compiles every catalog component into a jar that declares the given extension API level.
  static Map<String, byte[]> compile(Path base, Path scratch, String api) throws IOException {
    var catalog = object(read(base.resolve("components.json")));
    var jars = new LinkedHashMap<String, byte[]>();
    for (var component : catalog.members().entrySet()) {
      String id = component.getKey();
      if (!id.equals("kernel")) {
        jars.put(id, compileComponent(scratch.resolve(id), id, object(component.getValue()), api));
      }
    }
    return Map.copyOf(jars);
  }

  static void lock(Path site, Map<String, byte[]> jars, List<String> ids, JsonObject libraries)
      throws IOException {
    Path components = Files.createDirectories(site.resolve(".ae/components"));
    var fingerprints = new LinkedHashMap<String, JsonValue>();
    for (String id : ids) {
      byte[] jar = jars.get(id);
      Fingerprint digest = Fingerprint.of(jar);
      Files.write(components.resolve(digest.digits() + ".jar"), jar);
      fingerprints.put(id, new JsonString(digest.text()));
    }
    var lock =
        new JsonObject(Map.of("components", new JsonObject(fingerprints), "libraries", libraries));
    Files.write(site.resolve("ae.lock"), CanonicalJson.write(lock));
  }

  /// Installs a library using the fingerprints of its exact descriptor and design bytes.
  static String installLibrary(Path site, Path descriptor, Path design) throws IOException {
    var files = new LinkedHashMap<String, byte[]>();
    files.put("library.json", Files.readAllBytes(descriptor));
    files.put("profiles.ae", Files.readAllBytes(design));
    var manifest = new ArrayList<JsonValue>();
    for (var file : files.entrySet()) {
      String fingerprint = Fingerprint.of(file.getValue()).text();
      manifest.add(
          new JsonArray(List.of(new JsonString(file.getKey()), new JsonString(fingerprint))));
    }

    Fingerprint fingerprint = Fingerprint.of(new JsonArray(manifest));
    Path library =
        Files.createDirectories(site.resolve(".ae/libraries").resolve(fingerprint.digits()));
    for (var file : files.entrySet()) {
      Files.write(library.resolve(file.getKey()), file.getValue());
    }
    return fingerprint.text();
  }

  private static byte[] compileComponent(Path scratch, String id, JsonObject kinds, String level)
      throws IOException {
    String packageName = "conformance." + id;
    var java = Files.createDirectories(scratch).resolve("Entry.java");
    Files.writeString(java, source(packageName, kinds));
    var output = Files.createDirectory(scratch.resolve("classes"));
    Path engine = Path.of(System.getProperty("assembly.engineDir"));
    Path api = engine.resolve("extension-api/build/libs/extension-api.jar");
    var diagnostics = new StringWriter();

    try (var log = new PrintWriter(diagnostics)) {
      var javac = ToolProvider.findFirst("javac").orElseThrow();
      int status =
          javac.run(
              log,
              log,
              "-encoding",
              "UTF-8",
              "-classpath",
              api.toString(),
              "-d",
              output.toString(),
              java.toString());
      assertEquals(0, status, diagnostics::toString);
    }
    return archive(output, id, packageName + ".Entry", level);
  }

  private static byte[] archive(Path output, String id, String entry, String api)
      throws IOException {
    var empty = new JsonArray(List.of());
    var descriptor =
        new JsonObject(
            Map.of(
                "id",
                new JsonString(id),
                "api",
                new JsonString(api),
                "entry",
                new JsonString(entry),
                "requires",
                empty,
                "exports",
                empty));
    var bytes = new ByteArrayOutputStream();
    try (var jar = new ZipOutputStream(bytes);
        var paths = Files.walk(output)) {
      zip(jar, "component.json", CanonicalJson.write(descriptor));
      for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
        String name = output.relativize(path).toString().replace(File.separatorChar, '/');
        zip(jar, name, Files.readAllBytes(path));
      }
    }
    return bytes.toByteArray();
  }

  private static void zip(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTimeLocal(ARCHIVE_TIME);
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }

  private static String source(String packageName, JsonObject kinds) {
    var registrations = new StringBuilder();
    var part = new StringBuilder();
    kinds
        .members()
        .forEach((name, value) ->
            registrations.append(
                name.equals("settings") ? settings(object(value)) : kind(name, object(value))));
    if (kinds.members().values().stream()
        .map(MemberPresentationFixture::object)
        .anyMatch(kind -> enabled(kind, "part"))) {
      part.append(
          """
          private static final class Parts implements PartLowerer {
            @Override public Map<Position, Part> lower(Element element) { return Map.of(); }
          }
          """);
    }
    return """
    package %s;

    import java.util.List;
    import java.util.Map;
    import java.util.Optional;
    import org.assemblyengine.extension.api.*;
    import org.assemblyengine.extension.api.lowering.Part;
    import org.assemblyengine.extension.api.lowering.PartLowerer;
    import org.assemblyengine.extension.api.space.Position;

    public final class Entry implements Component {
      @Override public void register(Registry registry) {
    %s  }
    %s}
    """
        .formatted(packageName, registrations, part);
  }

  private static String kind(String name, JsonObject kind) {
    var code = new StringBuilder("{\n");
    var members = new StringJoiner(", ", "List.of(", ")");
    for (JsonValue definition : children(kind, "members")) {
      members.add(member(code, object(definition), "m_"));
    }

    String registration = enabled(kind, "part") ? "partKind" : "elementKind";
    String args = name(name) + ", " + members;
    String instance =
        enabled(kind, "part")
            ? "new PartKind(" + args + ", new Parts())"
            : "ElementKind.dataOnly(" + args + ")";
    if (kind.members().get("presentation") instanceof JsonObject presentation) {
      instance += ".withPresentation(" + presentation(presentation, "m_") + ")";
    }
    return code.append("registry.")
        .append(registration)
        .append('(')
        .append(instance)
        .append(");\n}\n")
        .toString();
  }

  private static String member(StringBuilder code, JsonObject definition, String prefix) {
    String name = text(definition, "name");
    String local = prefix + name;
    String type = text(definition, "type");
    String expression =
        switch (type) {
          case "RECORDS" -> {
            var args = new StringJoiner(", ").add(name(name));
            for (JsonValue field : children(definition, "fields")) {
              args.add(member(code, object(field), fieldPrefix(local)));
            }
            yield "Member.records(" + args + ")";
          }
          case "CHOICE" -> {
            var args = new StringJoiner(", ").add(name(name));
            children(definition, "words").stream()
                .map(MemberPresentationFixture::literal)
                .forEach(args::add);
            yield "Member.choice(" + args + ")";
          }
          default -> "Member.required(" + name(name) + ", Member.Type." + type + ")";
        };
    if (enabled(definition, "optional")) {
      expression = "Member.optional(" + expression + ")";
    }
    code.append("var ").append(local).append(" = ").append(expression).append(";\n");
    return local;
  }

  /// Registers a group of settings and its presentation, as a component's `settings` call does.
  private static String settings(JsonObject group) {
    var code = new StringBuilder("{\n");
    var members = new StringJoiner(", ", "List.of(", ")");
    for (JsonValue definition : children(group, "members")) {
      members.add(member(code, object(definition), "s_"));
    }
    String declaration =
        "new SettingsDeclaration(" + name(text(group, "group")) + ", " + members + ")";
    if (group.members().get("presentation") instanceof JsonObject presentation) {
      declaration += ".withPresentation(" + presentation(presentation, "s_") + ")";
    }
    return code.append("registry.settings(").append(declaration).append(");\n}\n").toString();
  }

  private static String presentation(JsonObject presentation, String prefix) {
    var members = new StringJoiner(", ", "List.of(", ")");
    for (JsonValue value : children(presentation, "members")) {
      members.add(declaration(object(value), prefix));
    }
    var groups = new StringJoiner(", ", "List.of(", ")");
    for (JsonValue value : children(presentation, "groups")) {
      JsonObject group = object(value);
      groups.add(
          "new MemberPresentation.Group("
              + name(text(group, "id"))
              + ", "
              + literal(group.members().get("label"))
              + ")");
    }
    return "new MemberPresentation.Kind(" + members + ", " + groups + ")";
  }

  private static String declaration(JsonObject entry, String prefix) {
    String local = prefix + text(entry, "name");
    var fields = new StringJoiner(", ", "List.of(", ")");
    for (JsonValue value : children(entry, "fields")) {
      fields.add(declaration(object(value), fieldPrefix(local)));
    }
    var builder = new StringBuilder("MemberPresentation.builder()");
    if (entry.members().get("facts") instanceof JsonObject facts) {
      facts.members().forEach((key, value) -> builder.append(fact(key, value)));
    }
    return "new MemberPresentation.Declaration("
        + local
        + ", "
        + builder
        + ".build(), "
        + fields
        + ")";
  }

  /// Separates Java locals by declaration scope with a character no design name can contain.
  private static String fieldPrefix(String local) {
    return local + "$";
  }

  private static String fact(String key, JsonValue value) {
    return switch (key) {
      case "label", "singular", "description", "unit" -> "." + key + "(" + literal(value) + ")";
      case "group" -> ".group(" + name(string(value)) + ")";
      case "default" -> ".defaultValue(" + scalar(value) + ")";
      case "minimum", "maximum" -> "." + key + "(" + scalar(value) + ")";
      case "choices" -> {
        var choices = new StringBuilder();
        for (JsonValue choice : assertInstanceOf(JsonArray.class, value).elements()) {
          choices.append(choice(object(choice)));
        }
        yield choices.toString();
      }
      case "appliesWhen", "closedWhen" -> {
        var condition = object(value);
        var args = new StringJoiner(", ").add(name(text(condition, "member")));
        children(condition, "words").stream()
            .map(MemberPresentationFixture::literal)
            .forEach(args::add);
        yield "." + key + "(" + args + ")";
      }
      case "coordinate" -> {
        assertEquals(new JsonString("y"), value);
        yield ".coordinate(MemberPresentation.Coordinate.Y)";
      }
      case "inherits" -> ".inherits(" + name(string(value)) + ")";
      case "footprint" -> {
        assertEquals(JsonBoolean.TRUE, value);
        yield ".footprint()";
      }
      default -> throw new IllegalArgumentException("Unknown fixture presentation fact: " + key);
    };
  }

  private static String choice(JsonObject choice) {
    return ".choice(new MemberPresentation.Choice("
        + literal(choice.members().get("word"))
        + ", "
        + optionalText(choice, "label")
        + ", "
        + optionalText(choice, "description")
        + "))";
  }

  private static String optionalText(JsonObject object, String key) {
    return object.members().containsKey(key)
        ? "Optional.of(" + literal(object.members().get(key)) + ")"
        : "Optional.empty()";
  }

  private static String scalar(JsonValue value) {
    if (value instanceof JsonInteger(long number)) {
      return number + "L";
    }
    String text = string(value);
    if (text.matches("-?[0-9]+(/[0-9]+)?")) {
      String[] terms = text.split("/", -1);
      String denominator = terms.length == 1 ? "1" : terms[1];
      return "new Rational(" + terms[0] + "L, " + denominator + "L)";
    }
    return literal(value);
  }

  private static String name(String value) {
    return "new Name(" + literal(new JsonString(value)) + ")";
  }

  private static String literal(JsonValue value) {
    return new String(CanonicalJson.write(value), StandardCharsets.UTF_8);
  }

  private static boolean enabled(JsonObject object, String key) {
    return JsonBoolean.TRUE.equals(object.members().get(key));
  }

  static JsonValue read(Path path) throws IOException {
    var result = CanonicalJson.readValue(Files.readAllBytes(path));
    return assertInstanceOf(ReadResult.Accepted.class, result, path::toString).value();
  }

  static JsonObject object(JsonValue value) {
    return assertInstanceOf(JsonObject.class, value);
  }

  static JsonObject object(JsonObject value, String key) {
    return object(value.members().get(key));
  }

  static String string(JsonValue value) {
    return assertInstanceOf(JsonString.class, value).value();
  }

  static String text(JsonObject value, String key) {
    return string(value.members().get(key));
  }

  static List<JsonValue> array(JsonObject value, String key) {
    return assertInstanceOf(JsonArray.class, value.members().get(key), key).elements();
  }

  private static List<JsonValue> children(JsonObject value, String key) {
    return value.members().containsKey(key) ? array(value, key) : List.of();
  }
}
