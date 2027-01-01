package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.GroupSettings;
import org.assemblyengine.engine.plan.lower.Lowering;
import org.assemblyengine.engine.schema.Tree;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Content;
import org.assemblyengine.sync.protocol.Registry;
import org.assemblyengine.sync.protocol.RegistryFixtures;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/// Registers the recorded components in process and replays the site setting presentation fixtures'
/// registration attempts and the typed reads of each recorded site's elements.
class SiteSettingPresentationConformanceTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "site-setting-presentation");
  private static final String TERRAIN = "fixture.terrain";
  private static final Registry REGISTRY =
      new Registry(
          "1.20.1",
          Map.of("minecraft", "1.20.1"),
          Map.of(
              "minecraft:air", RegistryFixtures.family(new Registry.States(Map.of(), Map.of()))));

  @TestFactory
  Stream<DynamicTest> everyRegistrationAndRead() throws IOException {
    Tree catalog = MemberPresentationFixtures.read(FIXTURES.resolve("base/components.json"));
    List<Path> cases;
    try (var entries = Files.list(FIXTURES)) {
      cases =
          entries
              .filter(Files::isDirectory)
              .filter(path -> !path.getFileName().toString().equals("base"))
              .sorted()
              .toList();
    }
    assertFalse(cases.isEmpty(), "no site setting presentation cases");

    var tests = new ArrayList<DynamicTest>();
    for (Path directory : cases) {
      String name = directory.getFileName().toString();
      if (Files.exists(directory.resolve("registrations.json"))) {
        tests.add(dynamicTest(name + "/registrations", () -> registrations(catalog, directory)));
      } else if (Files.exists(directory.resolve("reads.json"))) {
        tests.add(dynamicTest(name + "/reads", () -> reads(catalog, directory)));
      }
    }
    return tests.stream();
  }

  /// Registers each attempt in order and compares the findings of the refused ones.
  private static void registrations(Tree catalog, Path directory) throws IOException {
    var attempts = MemberPresentationFixtures.read(directory.resolve("registrations.json")).array();
    var actual = new ArrayList<String>();
    for (Tree attempt : attempts) actual.addAll(register(catalog, attempt));

    assertEquals(Files.readAllLines(directory.resolve("findings.txt")), actual);
  }

  /// Registers `fixture.terrain` with one attempt's change, in the attempt's order.
  private static List<String> register(Tree catalog, Tree attempt) {
    var component = new Component(catalog.member(TERRAIN), Optional.of(attempt));
    var recorder = new Recorder(TERRAIN);
    boolean settingsFirst =
        attempt.optional("order").map(Tree::string).orElse("kind-first").equals("settings-first");
    if (settingsFirst) component.settings().ifPresent(recorder::settings);
    component.kinds(_ -> List.of()).forEach(recorder::elementKind);
    if (!settingsFirst) component.settings().ifPresent(recorder::settings);
    recorder.close();

    return recorder.refused().stream()
        .map(refusal ->
            refusal.code().text()
                + " "
                + refusal.cause().text()
                + " "
                + TERRAIN
                + ".jar "
                + refusal.kind())
        .toList();
  }

  /// Binds the recorded site against the components it uses and reads from each element's lowerer.
  private static void reads(Tree catalog, Path directory) throws IOException {
    Map<String, byte[]> files = new TreeMap<>();
    try (var entries = Files.list(directory.resolve("site"))) {
      for (Path file : entries.sorted().toList()) {
        files.put(file.getFileName().toString(), Files.readAllBytes(file));
      }
    }
    var reads = MemberPresentationFixtures.read(directory.resolve("reads.json")).array();
    var expected = object(read(directory.resolve("expected.json")), "reads");
    var actual = new LinkedHashMap<String, JsonValue>();

    var registrations = new ArrayList<Registration>();
    var settings = new TreeMap<String, SettingsDeclaration>();
    var ids = new ArrayList<String>();
    for (String id : uses(files.get("site.ae"))) {
      ids.add(id);
      var component = new Component(catalog.member(id), Optional.empty());
      var recorder = new Recorder(id);
      component.settings().ifPresent(recorder::settings);
      Map<String, Member> declared = component.declarations();
      component
          .kinds(element -> {
            for (Tree read : reads) {
              if (read.member("element").string().equals(element.name().text())) {
                actual.put(read.member("id").string(), outcome(read, element, declared));
              }
            }
            return List.of();
          })
          .forEach(recorder::elementKind);
      recorder.close();
      assertEquals(List.of(), List.copyOf(recorder.refused()), id);
      recorder.group().ifPresent(group -> settings.put(id, group));
      recorder
          .accepted()
          .forEach((name, kind) ->
              registrations.add(
                  new Registration(
                      name,
                      id,
                      kind.members(),
                      kind.features(),
                      kind.reads(),
                      guarded(kind.lowers()),
                      recorder.roles(),
                      kind.presentation())));
    }

    var loaded =
        new Loaded(
            registrations,
            ids,
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            settings,
            Map.of(),
            Optional.empty(),
            Map.of(),
            Optional.empty(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty());
    var bound = SiteCheck.inspect(files, loaded.kinds(), files::containsKey);
    assertEquals(List.of(), bound.findings(), directory.toString());
    Site site = bound.boundSite().orElseThrow();
    var inputs =
        new Lowering.Inputs(
            site,
            snapshot(),
            REGISTRY,
            Map.of(),
            Map.of(),
            Map.of(),
            new GroupSettings(settings, site.settings()));
    Lowering.lower(registrations, inputs);

    assertEquals(expected, new JsonObject(actual), directory.toString());
  }

  private static Lowers guarded(Lowers lowers) {
    return lowers instanceof Lowers.Forms forms
        ? new Lowers.Forms(TestGuards.lowerer(forms.lowerer()), forms.requiresEmptyForms())
        : lowers;
  }

  /// Performs one recorded read, giving its value or the exception it throws.
  private static JsonValue outcome(Tree read, Element element, Map<String, Member> declared) {
    String accessor = read.member("accessor").string();
    Supplier<Object> call =
        read.optional("setting").isPresent()
            ? () -> settingRead(element, new Name(read.member("setting").string()), accessor)
            : () -> memberRead(element, declared.get(read.member("member").string()), accessor);
    try {
      Object value = call.get();
      JsonValue json =
          value instanceof Rational(long numerator, long denominator)
              ? new JsonString(denominator == 1 ? numerator + "" : numerator + "/" + denominator)
              : new JsonInteger(((Number) value).longValue());
      return new JsonObject(Map.of("value", json));
    } catch (IllegalArgumentException refused) {
      return new JsonObject(Map.of("throws", new JsonString("IllegalArgumentException")));
    }
  }

  private static Object settingRead(Element element, Name name, String accessor) {
    var setting = element.setting(name);
    return switch (accessor) {
      case "integerOrDefault" -> setting.integerOrDefault();
      case "numberOrDefault" -> setting.numberOrDefault();
      case "choiceOrDefault" -> setting.choiceOrDefault();
      default -> throw new AssertionError("unknown setting accessor " + accessor);
    };
  }

  private static Object memberRead(Element element, Member member, String accessor) {
    return switch (accessor) {
      case "integerOrSetting" -> element.integerOrSetting(member);
      case "numberOrSetting" -> element.numberOrSetting(member);
      case "choiceOrSetting" -> element.choiceOrSetting(member);
      default -> throw new AssertionError("unknown member accessor " + accessor);
    };
  }

  private static List<String> uses(byte[] site) {
    String text = new String(site, java.nio.charset.StandardCharsets.UTF_8);
    var matcher = java.util.regex.Pattern.compile("uses = \\[([^\\]]*)\\]").matcher(text);
    assertEquals(true, matcher.find(), "site.ae declares its uses");
    var ids = new ArrayList<String>();
    var words = java.util.regex.Pattern.compile("\"([^\"]+)\"").matcher(matcher.group(1));
    while (words.find()) ids.add(words.group(1));
    return ids;
  }

  /// A recorded component's kinds and group of settings, with an attempt's presentation applied.
  private record Component(Tree declaration, Optional<Tree> attempt) {
    Optional<SettingsDeclaration> settings() {
      return declaration
          .optional("settings")
          .map(group -> {
            var members = members(group);
            var presentation = presentation(group, members, "settings");
            return new SettingsDeclaration(new Name(group.member("group").string()), members)
                .withPresentation(presentation);
          });
    }

    List<ElementKind> kinds(org.assemblyengine.extension.api.lowering.Lowerer lowerer) {
      var kinds = new ArrayList<ElementKind>();
      for (String name : declaration.entries().keySet()) {
        if (name.equals("settings")) continue;
        Tree kind = declaration.member(name);
        var members = members(kind);
        kinds.add(
            new ElementKind(new Name(name), members, List.of(), List.of(), lowerer)
                .withPresentation(presentation(kind, members, name)));
      }
      return kinds;
    }

    /// Every member the component's kinds declare, by name.
    Map<String, Member> declarations() {
      var declared = new LinkedHashMap<String, Member>();
      for (String name : declaration.entries().keySet()) {
        if (name.equals("settings")) continue;
        members(declaration.member(name))
            .forEach(member -> declared.put(member.name().text(), member));
      }
      return declared;
    }

    private static List<Member> members(Tree declaration) {
      return declaration.member("members").array().stream()
          .map(MemberPresentationFixtures::declaration)
          .toList();
    }

    /// The declared presentation, with the attempt's entries in place of those it names.
    private org.assemblyengine.extension.api.MemberPresentation.Kind presentation(
        Tree declaration, List<Member> members, String target) {
      var entries = new LinkedHashMap<String, JsonValue>();
      var groups = new ArrayList<JsonValue>();
      declaration
          .optional("presentation")
          .ifPresent(presentation -> {
            presentation
                .optional("members")
                .ifPresent(list ->
                    list.array()
                        .forEach(
                            entry -> entries.put(entry.member("name").string(), entry.value())));
            presentation
                .optional("groups")
                .ifPresent(list -> list.array().forEach(group -> groups.add(group.value())));
          });
      boolean targeted =
          attempt
              .map(value ->
                  value.optional("settings").isPresent()
                      ? target.equals("settings")
                      : value.optional("kind").map(Tree::string).orElse("").equals(target))
              .orElse(false);
      if (targeted) {
        Tree change = attempt.orElseThrow();
        change
            .optional("members")
            .ifPresent(list ->
                list.array()
                    .forEach(entry -> {
                      entries.remove(entry.member("name").string());
                      entries.put(entry.member("name").string(), entry.value());
                    }));
        change
            .optional("groups")
            .ifPresent(list -> {
              groups.clear();
              list.array().forEach(group -> groups.add(group.value()));
            });
      }
      var input =
          new JsonObject(
              Map.of(
                  "members",
                  new JsonArray(List.copyOf(entries.values())),
                  "groups",
                  new JsonArray(groups)));
      return MemberPresentationFixtures.presentation(tree(input), members);
    }
  }

  private static Tree tree(JsonValue value) {
    return Tree.of(
        value, org.assemblyengine.engine.core.Cause.INVALID_MEMBER_PRESENTATION, "fixture");
  }

  private static JsonValue read(Path path) throws IOException {
    ReadResult result = CanonicalJson.readValue(Files.readAllBytes(path));
    return assertInstanceOf(ReadResult.Accepted.class, result, path::toString).value();
  }

  private static JsonObject object(JsonValue value, String key) {
    return assertInstanceOf(
        JsonObject.class, assertInstanceOf(JsonObject.class, value).members().get(key), key);
  }

  private static StoredSnapshot snapshot() {
    var air = new Content.Plain("minecraft:air", Map.of());
    var runs = List.of(new SnapshotChunk.Run(0, 16 * 16 * 32));
    var chunk = new SnapshotChunk.Ok(new ChunkPos(0, 0), List.of(air), runs);
    return new StoredSnapshot(
        "minecraft:overworld", 0, -16, 32, new Snapshot.Area(0, 0, 1, 1), List.of(chunk));
  }
}
