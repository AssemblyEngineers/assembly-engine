package org.assemblyengine.engine.registry;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.lang.reflect.UndeclaredThrowableException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.command.DigestPrefix;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorInputs;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.TestSites;
import org.assemblyengine.engine.layout.WorldFormat;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.plan.element.Digests;
import org.assemblyengine.engine.plan.element.ElementBlock;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.engine.registry.choicefeature.Entry;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.PositionedRule.Problem;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the conformance fixtures leave out of the component load: a lock that locks nothing, a
/// library reached through a link, the findings of a component and a library together, and the
/// order in which components register.
class ComponentRegistryTest {
  private static final byte[] LIBRARY_FILE = "{\"uses\": []}\n".getBytes(StandardCharsets.UTF_8);
  private static final String ABSENT =
      "sha256:0000000000000000000000000000000000000000000000000000000000000000";

  @TempDir Path site;

  // A load with no finding and no component gives no registration.
  @Test
  void aLockOfNothingLoadsNothing() throws IOException {
    lock("{\"components\": {}, \"libraries\": {}}");

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    assertEquals(List.of(), loaded.registrations());
  }

  @Test
  void aLoadRetainsItsLockBytesAfterTheFileChanges() throws IOException {
    String original = "{\"components\": {}, \"libraries\": {}}";
    lock(original);
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    lock("{}");
    byte[] first = loaded.lockBytes().orElseThrow();
    assertArrayEquals(original.getBytes(StandardCharsets.UTF_8), first);
    first[0] = 'x';
    assertArrayEquals(original.getBytes(StandardCharsets.UTF_8), loaded.lockBytes().orElseThrow());
  }

  @Test
  void aLoadRecordsAnAbsentLock() throws IOException {
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    assertEquals(Optional.empty(), loaded.lockBytes());
  }

  // The library's own path follows a link, and the rule that a library holds regular files applies
  // only inside it.
  @Test
  void aLibraryReachedThroughALinkIsRead() throws IOException {
    Fingerprint fingerprint = libraryFingerprint();
    Path real = Files.createDirectories(site.resolve("elsewhere"));
    Files.write(real.resolve("library.json"), LIBRARY_FILE);
    Path libraries = Files.createDirectories(site.resolve(".ae").resolve("libraries"));
    Files.createSymbolicLink(libraries.resolve(fingerprint.digits()), real);
    lock("{\"components\": {}, \"libraries\": {\"example.beams\": \"" + fingerprint + "\"}}");

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    assertEquals(List.of(), loaded.registrations());
    String path = ".ae/libraries/" + fingerprint.digits();
    assertEquals(Map.of(path, List.of()), loaded.libraries());
    assertEquals(Optional.of(List.of(path)), LockedLibraries.paths(site));
  }

  @Test
  void finalWorldCheckRejectsChangedLibraryDataWithAnUnchangedDescriptor() throws Exception {
    var files =
        new RegistryFiles(site, "world.lock", ".ae-world", List.of(WorldFormat.PUBLISHED_VALUES));
    byte[] data = {1};
    var manifest = new java.util.TreeMap<String, Fingerprint>();
    manifest.put("library.json", Fingerprint.of(LIBRARY_FILE));
    manifest.put("data", Fingerprint.of(data));
    var fingerprint = Library.fingerprint(manifest);
    var path = files.library(fingerprint);
    var directory = Files.createDirectories(site.resolve(path));
    Files.write(directory.resolve("library.json"), LIBRARY_FILE);
    Files.write(directory.resolve("data"), data);
    var lock =
        Files.writeString(
            site.resolve("world.lock"),
            "{\"components\":{},\"libraries\":{\"example.beams\":\"" + fingerprint + "\"}}");
    var library =
        new EditorResult.LibraryCapture(
            Map.of(
                "library.json",
                manifest.get("library.json").text(),
                "data",
                manifest.get("data").text()),
            new EditorResult.Source(LIBRARY_FILE));
    var capture =
        new EditorResult.RegisteredLoad(
            Map.of(),
            List.of(),
            Optional.of(Files.readAllBytes(lock)),
            Optional.of(Map.of()),
            Optional.of(Map.of(path, library)));
    assertTrue(ComponentRegistry.matchesSite(files, capture));
    Files.write(directory.resolve("data"), new byte[] {2});
    assertFalse(ComponentRegistry.matchesSite(files, capture));
  }

  @Test
  void retainedLibraryIsReconstructedWithoutItsDirectoryAndRejectsTampering() throws Exception {
    Fingerprint fingerprint = libraryFingerprint();
    String path = LockedLibraries.path(fingerprint);
    Path directory = Files.createDirectories(site.resolve(path));
    Files.write(directory.resolve("library.json"), LIBRARY_FILE);
    lock("{\"components\": {}, \"libraries\": {\"example.beams\": \"" + fingerprint + "\"}}");
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();
    var capture =
        new EditorResult.RegisteredLoad(
            Map.of(),
            List.of(),
            loaded.lockBytes(),
            Optional.of(Map.of()),
            Optional.of(loaded.capturedLibraries()));
    var library = capture.libraries().orElseThrow().get(path);

    Files.writeString(directory.resolve("library.json"), "changed");
    assertTrue(ComponentRegistry.capturedGeneration(capture, loaded.libraries()).isPresent());
    var descriptorChanged =
        new EditorResult.LibraryCapture(
            library.manifest(), new EditorResult.Source(new byte[] {0}));
    var manifestChanged =
        new EditorResult.LibraryCapture(
            Map.of("library.json", Fingerprint.of(new byte[] {0}).text()), library.descriptor());
    assertTrue(
        ComponentRegistry.capturedGeneration(
                withLibraries(capture, Map.of(path, descriptorChanged)), loaded.libraries())
            .isEmpty());
    assertTrue(
        ComponentRegistry.capturedGeneration(
                withLibraries(capture, Map.of(path, manifestChanged)), loaded.libraries())
            .isEmpty());
    assertTrue(
        ComponentRegistry.capturedGeneration(capture, Map.of(path, List.of("example.other")))
            .isEmpty());
    assertTrue(
        ComponentRegistry.capturedGeneration(withLibraries(capture, Map.of()), loaded.libraries())
            .isEmpty());
    assertTrue(
        ComponentRegistry.capturedGeneration(
                withLibraries(capture, Map.of(path, library, "extra", library)), loaded.libraries())
            .isEmpty());
    assertTrue(
        ComponentRegistry.capturedGeneration(
                new EditorResult.RegisteredLoad(
                    Map.of(), List.of(), loaded.lockBytes(), Optional.of(Map.of())),
                loaded.libraries())
            .isEmpty());
  }

  private static EditorResult.RegisteredLoad withLibraries(
      EditorResult.RegisteredLoad capture, Map<String, EditorResult.LibraryCapture> libraries) {
    return new EditorResult.RegisteredLoad(
        capture.fingerprints(),
        capture.uses(),
        capture.lockBytes(),
        capture.jars(),
        Optional.of(libraries));
  }

  // A library that keeps its rules enters the load with the components its `uses` lists, and two
  // ids locked at one fingerprint give its directory once.
  @Test
  void aKeptLibraryGivesItsUses() throws IOException {
    Path declared =
        Path.of(System.getProperty("assembly.fixtureRoot"), "components", "library-uses");
    Path copy = site.resolve("copy");
    copyTree(declared, copy);
    String digest = "9cb59a5c12786e3610c6476ab023fd3c895e59fd3c9c82d2ed391c9246cb327e";
    String lock = Files.readString(copy.resolve("ae.lock"), StandardCharsets.UTF_8);
    Files.writeString(
        copy.resolve("ae.lock"),
        lock.replace(
            "\"fixture.beams\": \"sha256:" + digest + "\"",
            "\"fixture.beams\": \"sha256:"
                + digest
                + "\", \"fixture.copy\": \"sha256:"
                + digest
                + "\""),
        StandardCharsets.UTF_8);

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(copy)).value();

    String path = ".ae/libraries/" + digest;
    assertEquals(Map.of(path, List.of("fixture.alpha")), loaded.libraries());
    assertEquals(Map.of(path, List.of("fixture.alpha")), loaded.kinds().libraries());
    assertEquals(Optional.of(List.of(path)), LockedLibraries.paths(copy));

    Files.writeString(copy.resolve("ae.lock"), "{", StandardCharsets.UTF_8);

    assertEquals(Optional.empty(), LockedLibraries.paths(copy));
  }

  // Every finding of the lock, the components and the libraries together, in order of code.
  @Test
  void aRefusedComponentAndARefusedLibraryAreBothReported() throws IOException {
    lock(
        "{\"libraries\": {\"example.beams\": \""
            + ABSENT
            + "\"}, \"components\": {\"example.arches\": \""
            + ABSENT
            + "\"}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of(
            "AE8006 missing .ae/components/" + new Fingerprint(ABSENT).digits() + ".jar",
            "AE8007 missing .ae/libraries/" + new Fingerprint(ABSENT).digits()),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
  }

  @Test
  void missingPreparedArchiveRefusesTheActualLoadAndRestorationLoadsAgain() throws IOException {
    Path prepared = Path.of(System.getProperty("assembly.fixtureRoot"), "components", "registered");
    copyTree(prepared, site);
    var control = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();
    List<String> registrations =
        control.registrations().stream().map(r -> r.name() + " " + r.component()).toList();
    Path jar;
    try (var paths = Files.list(site.resolve(".ae/components"))) {
      jar =
          paths.filter(path -> path.toString().endsWith(".jar")).sorted().findFirst().orElseThrow();
    }
    Path evidence = Path.of("build/reports/fixture-jar-controls/runtime-missing-output");
    Files.createDirectories(evidence);
    Files.copy(jar, evidence.resolve("control.jar"), StandardCopyOption.REPLACE_EXISTING);

    Files.writeString(
        evidence.resolve("control-registrations.txt"),
        registrations.toString(),
        StandardCharsets.UTF_8);
    byte[] original = Files.readAllBytes(jar);
    Files.delete(jar);

    var outcome = ComponentRegistry.load(site);
    Files.writeString(
        evidence.resolve("mutant-outcome.txt"), outcome.toString(), StandardCharsets.UTF_8);
    if (!(outcome instanceof Outcome.Refused<Loaded> refused)) {
      throw new AssertionError(outcome);
    }
    String relative = ".ae/components/" + jar.getFileName();
    assertEquals(
        List.of("AE8006 missing " + relative),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());

    Files.write(jar, original);
    var restored = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();
    List<String> again =
        restored.registrations().stream().map(r -> r.name() + " " + r.component()).toList();
    Files.write(evidence.resolve("restored.jar"), Files.readAllBytes(jar));
    Files.writeString(
        evidence.resolve("restored-registrations.txt"), again.toString(), StandardCharsets.UTF_8);
    Files.writeString(
        evidence.resolve("hashes.txt"),
        "control="
            + Fingerprint.of(original).text()
            + "\nrestored="
            + Fingerprint.of(Files.readAllBytes(jar)).text()
            + "\nmutant=absent\n",
        StandardCharsets.UTF_8);
    assertTrue(!registrations.isEmpty());
    assertEquals(
        Files.readAllLines(prepared.resolve("registrations.txt"), StandardCharsets.UTF_8),
        registrations);
    assertEquals(registrations, again);
    assertArrayEquals(original, Files.readAllBytes(jar));
  }

  // A kind that breaks a rule about the shape of a member is a finding of that rule's own code at
  // the jar of its component, and the load goes on to report it instead of ending in a fault.
  @Test
  void aKindWhoseFeatureIsAChoiceIsRefusedAtItsJarWithTheCodeForTheShapeOfAMember()
      throws IOException {
    Fingerprint fingerprint = install("example.choice_feature", "0.5.3", Entry.class);
    lock(
        "{\"components\": {\"example.choice_feature\": \""
            + fingerprint
            + "\"}, \"libraries\": {}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of("AE8014 choice_feature .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals("route", ((Finding.Named) refused.findings().getFirst()).name());
  }

  @Test
  void aRequiredDataFileFeatureRefusesTheComponentAtItsJar() throws IOException {
    Fingerprint fingerprint =
        install(
            "example.data_file_feature",
            org.assemblyengine.engine.registry.datafilefeature.Entry.class);
    lock(
        "{\"components\": {\"example.data_file_feature\": \""
            + fingerprint
            + "\"}, \"libraries\": {}}");

    Outcome.Refused<?> refused =
        assertInstanceOf(Outcome.Refused.class, ComponentRegistry.load(site));

    assertEquals(
        List.of("AE8014 data_file_feature .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals(
        "route", assertInstanceOf(Finding.Named.class, refused.findings().getFirst()).name());
  }

  @Test
  void malformedPresentationProducesNamedFindingsInAllCompiles() throws Exception {
    Fingerprint fingerprint =
        install(
            "example.bad_presentation",
            "0.5.15",
            org.assemblyengine.engine.registry.presentation.Entry.class);
    lock(
        "{\"components\":{\"example.bad_presentation\":\"" + fingerprint + "\"},\"libraries\":{}}");

    var registration = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);
    var editor = new Engine(site);
    var findingPath = new Place.WholeFile(".ae/components/" + fingerprint.digits() + ".jar");
    Set<Finding> expected = new HashSet<>();
    addPresentationFindings(
        expected,
        findingPath,
        Cause.INVALID_MEMBER_PRESENTATION,
        "blank_label.value",
        "multiline_label.value",
        "non_scalar.value",
        "long_label.value",
        "long_singular.rows",
        "long_description.value",
        "long_unit.value",
        "line_separator.value",
        "paragraph_separator.value",
        "field_text.rows.value",
        "group_text.shape",
        "choice_label.value",
        "choice_description.value",
        "wrong_member.value",
        "repeated_member.value",
        "field_on_scalar.value.value",
        "wrong_field.rows.value",
        "repeated_field.rows.value",
        "nested_field.rows.value",
        "repeated_group.shape",
        "unknown_group.value",
        "unit_on_choice.value",
        "singular_on_scalar.value",
        "bound_on_choice.value",
        "wrong_minimum.value",
        "wrong_maximum.value",
        "inverted_integers.value",
        "inverted_numbers.value",
        "choices_on_integer.value",
        "unknown_word.value",
        "repeated_word.value",
        "no_choice_text.value");
    addPresentationFindings(
        expected,
        findingPath,
        Cause.INVALID_MEMBER_DEFAULT,
        "required_default.value",
        "box_default.value",
        "integer_default.value",
        "number_default.value",
        "choice_default.value",
        "unknown_default.value");

    assertEquals(expected, Set.copyOf(registration.findings()));
    assertEquals(expected, editorFindings(editor.compileForEditor(EditorInputs.NONE, Map.of())));

    Path stored = Path.of(System.getProperty("assembly.fixtureRoot"), "plan-determinism/site/.ae");
    copyTree(stored.resolve("snapshots"), site.resolve(".ae/snapshots"));
    copyTree(stored.resolve("registry"), site.resolve(".ae/registry"));
    var snapshot = new DigestPrefix("bda5");
    var registry = new DigestPrefix("4b69");
    var selected = new EditorInputs(Optional.of(snapshot), Optional.of(registry));

    assertEquals(expected, editorFindings(editor.compileForEditor(selected, Map.of())));
    var plan = (Outcome.Refused<?>) editor.plan(snapshot, registry);
    assertEquals(expected, Set.copyOf(plan.findings()));
  }

  private static void addPresentationFindings(
      Set<Finding> expected, Place path, Cause cause, String... names) {
    for (String name : names) {
      expected.add(new Finding.Named(Code.MEMBER_SHAPE, cause, path, name));
    }
  }

  private static Set<Finding> editorFindings(EditorResult result) {
    return result.findings().stream()
        .map(EditorResult.Diagnostic::finding)
        .collect(Collectors.toSet());
  }

  // A records member with a field that holds a data file is a field of a type no record can hold.
  @Test
  void aKindWhoseRecordsMemberHasADataFileFieldIsRefusedAtItsJar() throws IOException {
    Fingerprint fingerprint =
        install(
            "example.records_field",
            "0.5.5",
            org.assemblyengine.engine.registry.recordsfield.Entry.class);
    lock(
        "{\"components\": {\"example.records_field\": \""
            + fingerprint
            + "\"}, \"libraries\": {}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of("AE8014 field_type .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals("route", ((Finding.Named) refused.findings().getFirst()).name());
  }

  // A feature of type NUMBER is a finding of its own code at its jar.
  @Test
  void aKindWhoseFeatureIsANumberIsRefusedAtItsJarWithTheCodeForANumberFeature()
      throws IOException {
    Fingerprint fingerprint =
        install(
            "example.number_feature",
            "0.5.6",
            org.assemblyengine.engine.registry.numberfeature.Entry.class);
    lock(
        "{\"components\": {\"example.number_feature\": \""
            + fingerprint
            + "\"}, \"libraries\": {}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of("AE8015 number_feature .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals("route", ((Finding.Named) refused.findings().getFirst()).name());
  }

  // A kind whose records hold an optional number, choice and element name and a required number
  // loads at the level that adds them. A design that leaves the optional fields out and one that
  // writes each bind against it, and its lowerer, which throws an error when a read answers
  // otherwise than the design wrote, reads each record as the design left it.
  @Test
  void aKindWhoseRecordsHoldOptionalNumberAndElementFieldsLoadsBindsAndReadsThem()
      throws Exception {
    Fingerprint fingerprint =
        install(
            "example.record_fields",
            "0.5.12",
            org.assemblyengine.engine.registry.recordfields.Entry.class);
    lock(
        "{\"components\": {\"example.record_fields\": \""
            + fingerprint
            + "\"}, \"libraries\": {}}");
    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();
    Registration terrace = loaded.registrations().getFirst();
    String box = "box = { min = [0, 0, 0] max = [2, 3, 4] }";
    String design =
        "terrace bare { rows = [{ "
            + box
            + " step = 4 }] }\n"
            + "terrace explicit { rows = [{ "
            + box
            + " step = 4 width = 16.500 shape = contour slope = 2/6 face = west }] }\n";
    Map<String, byte[]> files =
        Map.of(
            "site.ae",
            ("site test { language = 1 dimension = \"minecraft:overworld\" "
                    + "bounds = { min = [0, 0, 0] max = [10, 10, 10] } "
                    + "uses = [\"example.record_fields\"] }\n")
                .getBytes(StandardCharsets.UTF_8),
            "design.ae",
            design.getBytes(StandardCharsets.UTF_8));

    var compiled = (Outcome.Done<Site>) TestSites.compile(files, loaded.kinds());

    assertEquals(2, compiled.value().extensions().size());
    for (Site.Extension extension : compiled.value().extensions()) {
      var block =
          new ElementBlock(
              extension,
              terrace.members(),
              new ElementBlock.Reads(List.of(), Map.of(), Map.of(), Map.of(), new ReadLog()),
              Map.of(),
              new Digests(compiled.value().extensions(), Map.of()));
      assertEquals(List.of(), terrace.lower(block), extension.name());
    }
  }

  // A second settings call is a finding at the jar that names the group of that call, and the
  // first group, which the registry would accept alone, is not registered either.
  @Test
  void aSecondSettingsCallIsRefusedAtItsJarNamingItsGroup() throws IOException {
    Fingerprint fingerprint =
        install(
            "example.two_groups",
            "0.5.9",
            org.assemblyengine.engine.registry.settingsduplicate.Entry.class);
    lock("{\"components\": {\"example.two_groups\": \"" + fingerprint + "\"}, \"libraries\": {}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of("AE8016 duplicate_group .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals("roads", ((Finding.Named) refused.findings().getFirst()).name());
  }

  // A setting that names a data file is a finding of its own code at the jar, naming the group.
  @Test
  void aGroupWhoseSettingNamesADataFileIsRefusedAtItsJar() throws IOException {
    Fingerprint fingerprint =
        install(
            "example.data_group",
            "0.5.9",
            org.assemblyengine.engine.registry.settingsfile.Entry.class);
    lock("{\"components\": {\"example.data_group\": \"" + fingerprint + "\"}, \"libraries\": {}}");

    var refused = (Outcome.Refused<Loaded>) ComponentRegistry.load(site);

    assertEquals(
        List.of("AE8016 data_file_setting .ae/components/" + fingerprint.digits() + ".jar"),
        refused.findings().stream().map(ComponentRegistryTest::line).toList());
    assertEquals("transport", ((Finding.Named) refused.findings().getFirst()).name());
  }

  // The component of the `conditions-declared` fixture declares two seam conditions and two
  // support conditions on one kind, and the load gives every one, in the order declared.
  @Test
  void aLoadGivesEveryConditionAComponentDeclared() throws IOException {
    Path declared =
        Path.of(System.getProperty("assembly.fixtureRoot"), "components", "conditions-declared");
    String id = "fixture.conditions_declared";

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(declared)).value();

    assertEquals(
        new Conditions(
            List.of(
                new Conditions.Seam(id, "beam", sorted("arch"), sorted("minecraft:stone")),
                new Conditions.Seam(id, "beam", sorted(), sorted("minecraft:dirt"))),
            List.of(
                new Conditions.Support(
                    id,
                    "beam",
                    "conditions_declared:frame",
                    Registry.Direction.DOWN,
                    sorted("minecraft:stone"),
                    false),
                new Conditions.Support(
                    id,
                    "beam",
                    "conditions_declared:frame",
                    Registry.Direction.NORTH,
                    sorted(),
                    true))),
        loaded.conditions());
  }

  // The component of the `rules-declared` fixture registers two rules for `beam`, in the order
  // `low` and `high`, and one for `arch`; the load gives them by kind and then name.
  @Test
  void aLoadGivesEveryRuleAComponentRegisteredInCodePointOrder() throws IOException {
    Path declared =
        Path.of(System.getProperty("assembly.fixtureRoot"), "components", "rules-declared");
    String id = "fixture.rules_declared";

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(declared)).value();

    assertEquals(
        List.of(id + " arch low 8", id + " beam high 16", id + " beam low 1"),
        loaded.rules().stream()
            .map(rule ->
                rule.component() + " " + rule.kind() + " " + rule.name() + " " + rule.margin())
            .toList());

    loaded.rules().forEach(rule -> assertEquals(List.of(), rule.members()));
  }

  // Two components each declare a seam condition. The load registers the components in code point
  // order of their ids, so the conditions come in that order whatever order the lock lists them.
  @Test
  void aLoadOfTwoComponentsRegistersThemInCodePointOrderOfTheirIds() throws IOException {
    Fingerprint first =
        install("example.first", org.assemblyengine.engine.registry.loadorder.first.Entry.class);
    Fingerprint second =
        install("example.second", org.assemblyengine.engine.registry.loadorder.second.Entry.class);
    lock(
        "{\"components\": {\"example.second\": \""
            + second
            + "\", \"example.first\": \""
            + first
            + "\"}, \"libraries\": {}}");

    var loaded = ((Outcome.Done<Loaded>) ComponentRegistry.load(site)).value();

    assertEquals(List.of("example.first", "example.second"), loaded.components());

    assertEquals(
        List.of(
            new Conditions.Seam("example.first", "beam", sorted(), sorted("minecraft:stone")),
            new Conditions.Seam("example.second", "arch", sorted(), sorted("minecraft:dirt"))),
        loaded.conditions().seams());
  }

  // The rule, the report contributor and the part lowerer that a component registers reach the plan
  // behind the guard: the element, the view and the facet they read each answer `equals` as a proxy
  // does, not as the engine's own object, which says it equals nothing.
  @Test
  void aComponentsCodeReachesWhatTheEngineGivesItBehindTheGuard()
      throws IOException, LoweringRefusal {
    Loaded loaded = loadedGuarded();
    Element element = engineObject(Element.class, 0);

    Rule rule = ruleNamed(loaded, "probe");
    assertEquals(List.of("equal", "equal"), rule.check(element, engineObject(WorldView.class, 0)));

    // The proxy of a rule that names cells guards it the same way.
    PositionedRule positioned =
        assertInstanceOf(PositionedRule.class, ruleNamed(loaded, "positioned"));
    assertEquals(
        List.of(new Problem("equal", List.of()), new Problem("equal", List.of())),
        positioned.problems(element, engineObject(WorldView.class, 0)));

    ReportContributor contributor = loaded.reports().getFirst().contributor();
    assertEquals(
        new Report.Str("equal equal"),
        contributor.contribute(element, engineObject(Facet.class, 0)));

    assertEquals("equal", piece(loaded).parts(element).values().iterator().next().tag());
  }

  // A checked exception that the class file of a component throws although its method declares
  // none ends the call as the cause of an `UndeclaredThrowableException`, for each of the four.
  @Test
  void aCheckedExceptionFromAComponentsCodeEndsTheCallInAnUndeclaredThrowable() throws IOException {
    Loaded loaded = loadedGuarded();
    Element element = engineObject(Element.class, 1);

    Rule rule = ruleNamed(loaded, "probe");
    assertCause(
        "thrown by the rule",
        assertThrows(
            UndeclaredThrowableException.class,
            () -> rule.check(element, engineObject(WorldView.class, 1))));

    PositionedRule positioned =
        assertInstanceOf(PositionedRule.class, ruleNamed(loaded, "positioned"));
    assertCause(
        "thrown by the positioned rule",
        assertThrows(
            UndeclaredThrowableException.class,
            () -> positioned.problems(element, engineObject(WorldView.class, 1))));

    ReportContributor contributor = loaded.reports().getFirst().contributor();
    assertCause(
        "thrown by the contributor",
        assertThrows(
            UndeclaredThrowableException.class,
            () -> contributor.contribute(element, engineObject(Facet.class, 1))));

    Registration piece = piece(loaded);
    assertCause(
        "thrown by the part lowerer",
        assertThrows(UndeclaredThrowableException.class, () -> piece.parts(element)));
  }

  private static void assertCause(String message, UndeclaredThrowableException thrown) {
    assertEquals(Exception.class, thrown.getCause().getClass());
    assertEquals(message, thrown.getCause().getMessage());
  }

  private static Rule ruleNamed(Loaded loaded, String name) {
    return loaded.rules().stream()
        .filter(registered -> registered.name().equals(name))
        .findFirst()
        .orElseThrow()
        .rule();
  }

  private static Registration piece(Loaded loaded) {
    return loaded.registrations().stream()
        .filter(registration -> registration.name().equals("piece"))
        .findFirst()
        .orElseThrow();
  }

  // The engine's object of an API interface, which says it equals nothing and reads `mode` as the
  // integer of every member.
  private static <T> T engineObject(Class<T> type, long mode) {
    return type.cast(
        Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] {type},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "equals" -> false;
                  case "integer" -> mode;
                  default -> throw new AssertionError(method);
                }));
  }

  // The load of a site that locks the component of the `guarded` package.
  private Loaded loadedGuarded() throws IOException {
    Fingerprint fingerprint =
        install(
            "example.guarded",
            org.assemblyengine.engine.registry.guarded.Entry.class,
            org.assemblyengine.engine.registry.guarded.Positioned.class);
    lock("{\"components\": {\"example.guarded\": \"" + fingerprint + "\"}, \"libraries\": {}}");

    Outcome<Loaded> outcome = ComponentRegistry.load(site);
    assertEquals(
        List.of(), outcome instanceof Outcome.Refused<Loaded> r ? r.findings() : List.of());
    return ((Outcome.Done<Loaded>) outcome).value();
  }

  // Writes the jar of a component whose classes are the entry and any others, built against the
  // level 0.5.0, with stored entries as the loader reads them, and gives the fingerprint the lock
  // names the jar by.
  private Fingerprint install(String id, Class<?> entry, Class<?>... others) throws IOException {
    return install(id, "0.5.0", entry, others);
  }

  // The same for a component built against another level of the API.
  private Fingerprint install(String id, String api, Class<?> entry, Class<?>... others)
      throws IOException {
    String binaryName = entry.getName();

    byte[] descriptor =
        ("{\"id\": \""
                + id
                + "\", \"api\": \""
                + api
                + "\", \"requires\": [], \"exports\": [], \"entry\": \""
                + binaryName
                + "\"}\n")
            .getBytes(StandardCharsets.UTF_8);

    var jar = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(jar)) {
      stored(zip, "component.json", descriptor);
      stored(zip, binaryName.replace('.', '/') + ".class", classFile(entry));
      for (Class<?> other : others) {
        stored(zip, other.getName().replace('.', '/') + ".class", classFile(other));
      }
    }

    byte[] bytes = jar.toByteArray();
    Fingerprint fingerprint = Fingerprint.of(bytes);

    Path components = Files.createDirectories(site.resolve(".ae").resolve("components"));
    Files.write(components.resolve(fingerprint.digits() + ".jar"), bytes);
    return fingerprint;
  }

  private static byte[] classFile(Class<?> type) throws IOException {
    try (var in = type.getResourceAsStream(type.getSimpleName() + ".class")) {
      return Objects.requireNonNull(in, "the class is on the test classpath").readAllBytes();
    }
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

  private static SortedSet<String> sorted(String... values) {
    return new TreeSet<>(List.of(values));
  }

  private static void copyTree(Path from, Path to) throws IOException {
    try (Stream<Path> paths = Files.walk(from)) {
      for (Path path : paths.sorted().toList()) {
        Path target = to.resolve(from.relativize(path).toString());
        if (Files.isDirectory(path)) {
          Files.createDirectories(target);
        } else {
          Files.copy(path, target);
        }
      }
    }
  }

  private void lock(String text) throws IOException {
    Files.writeString(site.resolve("ae.lock"), text, StandardCharsets.UTF_8);
  }

  /// The fingerprint of a library that holds `library.json` alone.
  private static Fingerprint libraryFingerprint() {
    return Fingerprint.of(
        new JsonArray(
            List.of(
                new JsonArray(
                    List.of(
                        new JsonString("library.json"),
                        new JsonString(Fingerprint.of(LIBRARY_FILE).text()))))));
  }

  private static String line(Finding finding) {
    var file = assertInstanceOf(Place.WholeFile.class, finding.place());
    return finding.code().text() + " " + finding.cause().text() + " " + file.path();
  }
}
