package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import fixture.bell.Bell;
import fixture.bell.Unknown;
import fixture.echo.Echo;
import fixture.music.Music;
import fixture.silent.Silent;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.extension.api.Aspect;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.ReferencePlace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Build the jars separately so the claimant can see the ID only through a declared export.
class AspectRegistrationTest {
  private static final Path FIXTURES =
      Path.of(System.getProperty("assembly.fixtureRoot"), "aspects");
  private static final String MUSIC = "sample.music";
  private static final String BELL = "sample.bell";
  private static final String ECHO = "sample.echo";
  private static final String SILENT = "sample.silent";

  @TempDir Path site;
  private final Map<String, Fingerprint> components = new TreeMap<>();

  @Test
  void alternateRegistrationPathsKeepClaimsAndClosingEndsDeclaration() {
    var recorder = new Recorder("bell");
    var id = new Aspect.Id(BELL, new Name("located"));
    var at = new Name("at");
    var members = List.of(Member.required(at, Member.Type.POSITIONS));
    var placed = ElementKind.dataOnly(new Name("placed"), members).withAspects(id);
    var other = ElementKind.dataOnly(new Name("other"), members).withAspects(id);
    recorder.elementKind(
        placed, new PeerPlace(List.of(at), 0, 0, 0, List.of(), List.of(), List.of()));
    recorder.elementKindWithReferencePlace(
        other,
        new ReferencePlace(
            "sample.place.1",
            List.of(ReferencePlace.Path.value("at", Member.Type.POSITIONS)),
            ignored -> Optional.empty()));
    var definition = new Aspect(id, List.of(new Aspect.Need(at, Member.Type.POSITIONS)));
    recorder.aspect(definition);
    recorder.close();
    assertEquals(List.of(id), recorder.accepted().get("placed").aspects());
    assertEquals(List.of(id), recorder.accepted().get("other").aspects());
    assertThrows(IllegalStateException.class, () -> recorder.aspect(definition));
  }

  @Test
  void checksClaimsAfterRegistrationAndKeepsThemInCapturedGenerations() throws IOException {
    install(BELL, Bell.class, List.of(MUSIC), "");
    install(ECHO, Echo.class, List.of(), "");
    install(MUSIC, Music.class, List.of(), "1.0.0");
    var loaded = (Loaded) assertInstanceOf(Outcome.Done.class, load()).value();
    var expected = Files.readAllLines(FIXTURES.resolve("claims.txt"));
    assertEquals(expected, claims(loaded));
    var jars = new TreeMap<String, EditorResult.Source>();
    loaded.jarBytes().forEach((path, bytes) -> jars.put(path, new EditorResult.Source(bytes)));
    var fingerprints = new TreeMap<String, String>();
    components.forEach((id, fingerprint) -> fingerprints.put(id, fingerprint.text()));
    var capture =
        new EditorResult.RegisteredLoad(
            fingerprints, List.of(), loaded.lockBytes(), Optional.of(jars), Optional.of(Map.of()));
    var replay = ComponentRegistry.capturedGeneration(capture, Map.of()).orElseThrow().loaded();
    assertEquals(expected, claims(replay));
  }

  @Test
  void identifiesMissingAndMistypedMembersAndRepeatedClaimsAtTheClaimant() throws IOException {
    install(MUSIC, Music.class, List.of(), "1.0.0");
    install(BELL, fixture.bell.Faults.class, List.of(MUSIC), "");
    assertRefused(BELL, "claims-refused.txt");
    install(BELL, fixture.bell.Reversed.class, List.of(MUSIC), "", fixture.bell.Faults.class);
    assertRefused(BELL, "claims-refused.txt");
  }

  @Test
  void reportsBadDefinitionsOnceAtTheirSourceEvenWhenClaimed() throws IOException {
    install(MUSIC, fixture.music.Faults.class, List.of(), "");
    assertRefused(MUSIC, "definitions-refused.txt");
  }

  @Test
  void everyAlternativeNeedsADefinitionAndADirectRequirement() throws IOException {
    install(MUSIC, Music.class, List.of(), "1.0.0");
    install(ECHO, Echo.class, List.of(MUSIC), "1.2.3");
    install(BELL, fixture.bell.Needs.class, List.of(ECHO), "", "0.5.34");
    assertRefused(BELL, "../field-aspects/refused.txt");
  }

  @Test
  void anEarlierLevelCannotDeclareAspectRequirements() throws IOException {
    install(BELL, fixture.bell.Needs.class, List.of(), "", "0.5.33");
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, load());
    assertEquals("unsupported_api", refused.findings().getFirst().cause().text());
  }

  @Test
  void distinguishesAChainOfRequirementsFromMissingDefinitions() throws IOException {
    install(MUSIC, Music.class, List.of(), "1.0.0");
    install(ECHO, Echo.class, List.of(MUSIC), "1.2.3");
    install(SILENT, Silent.class, List.of(), "unreleased");
    install(BELL, Unknown.class, List.of(ECHO, SILENT), "");
    assertRefused(BELL, "unknown.txt");
  }

  private static List<String> claims(Loaded loaded) {
    return loaded.registrations().stream()
        .map(kind -> {
          var line = new StringBuilder(kind.name());
          for (var id : kind.aspects()) {
            line.append(" ").append(id.component()).append(":").append(id.name().text());
          }
          return line.toString();
        })
        .toList();
  }

  private void assertRefused(String id, String file) throws IOException {
    Outcome.Refused<?> refused = assertInstanceOf(Outcome.Refused.class, load());
    var lines =
        refused.findings().stream()
            .map(finding -> {
              assertEquals(new Place.WholeFile(Jar.path(components.get(id))), finding.place());
              return finding.code().text() + " " + finding.cause().text() + " " + finding.message();
            })
            .toList();
    assertEquals(Files.readAllLines(FIXTURES.resolve(file)), lines);
  }

  private Outcome<Loaded> load() throws IOException {
    var entries =
        components.entrySet().stream()
            .map(entry -> "\"%s\":\"%s\"".formatted(entry.getKey(), entry.getValue().text()))
            .toList();
    Files.writeString(
        site.resolve(Lock.FILE),
        "{\"components\":{" + String.join(",", entries) + "},\"libraries\":{}}");
    return ComponentRegistry.load(site);
  }

  private void install(
      String id, Class<?> entry, List<String> requires, String release, Class<?>... helpers)
      throws IOException {
    install(id, entry, requires, release, "0.5.32", helpers);
  }

  private void install(
      String id,
      Class<?> entry,
      List<String> requires,
      String release,
      String api,
      Class<?>... helpers)
      throws IOException {
    String descriptor =
        """
        {"id":"%s","api":"%s","requires":[%s],"exports":["%s"],"entry":"%s"}
        """
            .formatted(
                id,
                api,
                String.join(",", requires.stream().map(s -> "\"" + s + "\"").toList()),
                entry.getPackageName(),
                entry.getName());
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      write(zip, "component.json", descriptor.getBytes(StandardCharsets.UTF_8));
      if (!release.isEmpty()) {
        String manifest =
            "Manifest-Version: 1.0\r\nImplementation-Version: " + release + "\r\n\r\n";
        write(zip, "META-INF/MANIFEST.MF", manifest.getBytes(StandardCharsets.UTF_8));
      }
      writeClass(zip, entry);
      for (var helper : helpers) writeClass(zip, helper);
    }
    var fingerprint = Fingerprint.of(bytes.toByteArray());
    Path jar = site.resolve(Jar.path(fingerprint));
    Files.createDirectories(jar.getParent());
    Files.write(jar, bytes.toByteArray());
    components.put(id, fingerprint);
  }

  private static void writeClass(ZipOutputStream zip, Class<?> type) throws IOException {
    String path = type.getName().replace('.', '/') + ".class";
    try (var source = type.getResourceAsStream("/" + path)) {
      write(zip, path, Objects.requireNonNull(source).readAllBytes());
    }
  }

  private static void write(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
    var entry = new ZipEntry(name);
    entry.setTime(0);
    zip.putNextEntry(entry);
    zip.write(bytes);
    zip.closeEntry();
  }
}
