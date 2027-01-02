package org.assemblyengine.engine.registry;

import static org.assemblyengine.engine.registry.SocketSite.OWNER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.sockets.cases.Cases;
import fixture.sockets.duplicate.Duplicate;
import fixture.sockets.failure.Failure;
import fixture.sockets.first.First;
import fixture.sockets.inherited.Inherited;
import fixture.sockets.music.Music;
import fixture.sockets.music.Music.OtherTone;
import fixture.sockets.music.Music.Tone;
import fixture.sockets.other.Other;
import fixture.sockets.second.Second;
import fixture.sockets.third.Third;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.store.RegistryFiles;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// Loads the fixtures through separate component loaders and checks their handover to lowering.
class SocketRegistrationConformanceTest {
  private static final List<String> EXPORTED = List.of(Tone.class.getPackageName());
  private static final List<String> DIRECT = List.of(OWNER);
  @TempDir Path root;

  @Test
  void bothOrdersPublishWordsByCodePointAndCallTheMatchingProvider() throws Exception {
    site().trio("sample.first", "sample.second");
    assertEquals(List.of("a2 at 0", "a_1 at 1"), notes(load()));
    site().trio("sample.zulu", "sample.alpha");
    assertEquals(List.of("a2 at 0", "a_1 at 1"), notes(load()));
  }

  @Test
  void aProviderWithAnExtraApiInterfaceAnswersThroughThePublicSocketType() throws Exception {
    var site = site();
    site.add(
        OWNER,
        Inherited.class,
        List.of(),
        List.of(Inherited.class.getPackageName()),
        Inherited.BASE,
        Inherited.Tone.class,
        Inherited.Provider.class);
    site.lock();
    assertEquals(List.of(), kind(load(), "solo").lower(null));
  }

  @Test
  void aProviderFailureIdentifiesTheWordAndPreservesTheCause() throws IOException {
    var site = site();
    site.music();
    site.add("sample.voices", Failure.class, DIRECT, List.of());
    site.lock();
    var loaded = load();
    var fault = assertThrows(EngineFault.class, () -> notes(loaded));
    for (String term : List.of("sample.voices", OWNER, "tone", "sharp")) {
      assertTrue(fault.getMessage().contains(term), fault.getMessage());
    }
    assertInstanceOf(IllegalArgumentException.class, fault.getCause());
  }

  @Test
  void reloadingWithoutAProviderLeavesTheFirstViewIntact() throws Exception {
    site().trio("sample.first", "sample.second");
    Loaded both = load();
    var remaining = site();
    remaining.music();
    remaining.add("sample.first", First.class, DIRECT, List.of());
    remaining.lock();
    assertEquals(List.of("a_1 at 1"), notes(load()));
    assertEquals(List.of("a2 at 0", "a_1 at 1"), notes(both));
    var empty = site();
    empty.music();
    empty.lock();
    assertEquals(List.of(), notes(load()));
  }

  @Test
  void unrelatedOwnersShareTheSocketNameAndWordWithoutSharingTheView() throws Exception {
    var site = site();
    site.music();
    site.add("sample.first", First.class, DIRECT, List.of());
    site.add(
        "sample.other",
        Other.class,
        List.of(),
        List.of(Other.class.getPackageName()),
        Other.Note.class,
        Other.Quiet.class);
    site.lock();
    Loaded loaded = load();
    assertEquals(List.of("a_1 at 1"), notes(loaded));
    assertEquals(List.of(), kind(loaded, "echo").lower(null));
  }

  @Test
  void anOwnerCanOfferAndTheRegistryClosesAfterRegistration() throws Exception {
    var site = site();
    site.add(OWNER, Cases.Self.class, List.of(), EXPORTED, Tone.class);
    site.lock();
    assertEquals(List.of(), kind(load(), "solo").lower(null));
  }

  @Test
  void nullArgumentsFailImmediatelyWithoutRecordingAnything() throws IOException {
    var site = site();
    site.music();
    site.add("sample.voices", Cases.Nulls.class, DIRECT, List.of());
    site.lock();
    assertEquals(1, load().registrations().size());
  }

  @Test
  void onlyTheOwnerCanOpenEvenWithADirectRequirement() throws IOException {
    assertProviderRefused(Cases.WrongOpener.class, "socket_owner", "sample.music", "tone");
  }

  @Test
  void aTransitiveRequirementLetsTheProviderSeeTheInterfaceButCannotAuthorizeTheOffer()
      throws IOException {
    var site = site();
    site.music();
    site.add("sample.first", First.class, DIRECT, List.of());
    site.add("sample.second", Second.class, List.of("sample.first"), List.of());
    site.lock();
    assertFinding(
        refused().getFirst(),
        "socket_requirement",
        "sample.second",
        "sample.music",
        "tone",
        "require");
  }

  @Test
  void theOwnerMustOpenTheNamedSocket() throws IOException {
    assertProviderRefused(
        Cases.Unopened.class, "socket_missing", "sample.voices", "soft", "sample.music", "missing");
  }

  @Test
  void anOwnerCannotOpenTwiceOrChangeTheInterface() throws IOException {
    assertOwnerRefused(Cases.DuplicateOpening.class, "socket_duplicate", OWNER, "tone", "twice");
    assertOwnerRefused(Cases.ConflictingTypes.class, "socket_type", OWNER, "tone", "interface");
  }

  @Test
  void anOfferMustUseTheExactInterfaceAndAnInstanceOfIt() throws IOException {
    assertProviderRefused(
        Cases.WrongInterface.class,
        "socket_type",
        "sample.voices",
        "soft",
        "sample.music",
        "tone",
        "interface");
    assertProviderRefused(Cases.WrongValue.class, "socket_type", "sample.voices", "soft", "Tone");
  }

  @Test
  void theOwnerMustExportAPublicInterface() throws IOException {
    var site = site();
    site.add(OWNER, Music.class, List.of(), List.of(), Tone.class);
    site.lock();
    assertFinding(refused().getFirst(), "socket_type", OWNER, "tone", "Tone");
    var concrete = site();
    var exported = List.of(Cases.class.getPackageName());
    concrete.add(OWNER, Cases.NotAnInterface.class, List.of(), exported);
    concrete.lock();
    assertFinding(refused().getFirst(), "socket_type", OWNER, "tone", "interface");
    var hidden = site();
    hidden.add(OWNER, Cases.NonPublic.class, List.of(), exported, Cases.NonPublic.TYPE);
    hidden.lock();
    assertFinding(refused().getFirst(), "socket_type", OWNER, "tone", "Hidden");
    assertOwnerRefused(Cases.ForeignType.class, "socket_type", OWNER, "tone", "Component");
    var sealed = site();
    sealed.add(OWNER, Cases.ClosedSocket.class, List.of(), exported, Cases.Closed.class);
    sealed.lock();
    assertFinding(refused().getFirst(), "socket_type", OWNER, "tone", "Closed", "non-sealed");
  }

  @Test
  void aMissingInterfaceDependencyRefusesTheLoadInsteadOfEscapingProxyCreation()
      throws IOException {
    var site = site();
    site.add(
        OWNER,
        Cases.IncompleteSocket.class,
        List.of(),
        List.of(Cases.class.getPackageName()),
        Cases.IncompleteTone.class);
    site.lock();
    var findings = refused();
    assertEquals(1, findings.size());
    assertFinding(findings.getFirst(), "socket_type", OWNER, "tone", "soft", "IncompleteTone");
  }

  @Test
  void aComponentClaimingAnOlderApiCannotUseSockets() throws IOException {
    var site = site();
    site.addAtLevel("0.5.37", OWNER, Music.class, List.of(), EXPORTED, Tone.class);
    site.lock();
    assertUnsupportedApi();
  }

  @Test
  void anUnsupportedLevelStopsTheLoadBeforeRegistration() throws IOException {
    var site = site();
    site.addAtLevel("0.5.9999", OWNER, Cases.MustNotRun.class, List.of(), List.of());
    site.lock();
    assertUnsupportedApi();
  }

  private void assertUnsupportedApi() throws IOException {
    var finding = refused().getFirst();
    assertEquals("AE8006", finding.code().text());
    assertEquals("unsupported_api", finding.cause().text());
  }

  @Test
  void neitherLookupCanReadDuringRegistrationWhetherOrNotTheComponentCatchesTheException()
      throws IOException {
    assertOwnerRefused(Cases.EarlyWords.class, "socket_early", OWNER, "tone", "registration");
    assertOwnerRefused(Cases.EarlyFind.class, "socket_early", OWNER, "tone", "registration");
    assertOwnerRefused(Cases.UncaughtRead.class, "socket_early", OWNER, "tone", "registration");
  }

  @Test
  void aRepeatedWordNamesItsSingleProviderOnce() throws IOException {
    var site = site();
    site.music();
    site.add("sample.voices", Cases.Repeat.class, DIRECT, List.of());
    site.lock();
    var findings = refused();
    assertEquals(1, findings.size());
    var finding = findings.getFirst();
    assertFinding(finding, "socket_word", "sample.voices", "soft", "tone", "twice");
    assertEquals(1, finding.message().split("sample[.]voices", -1).length - 1);
  }

  @Test
  void conflictsNameEveryProviderInComponentOrderAndSortByWord() throws IOException {
    var site = site();
    site.music();
    site.add("sample.zulu", Duplicate.class, DIRECT, List.of());
    site.add("sample.third", Third.class, DIRECT, List.of());
    site.add("sample.first", First.class, DIRECT, List.of());
    site.add("sample.alpha", Cases.Repeat.class, DIRECT, List.of());
    site.lock();
    var findings = refused();
    assertEquals(2, findings.size());
    assertFinding(findings.getFirst(), "socket_word", "a_1", OWNER, "tone");
    assertFinding(findings.getLast(), "socket_word", "soft", OWNER, "tone");
    assertProviders(findings.getFirst(), "sample.first", "sample.third", "sample.zulu");
    assertProviders(findings.getLast(), "sample.alpha", "sample.zulu");
  }

  private SocketSite site() {
    return new SocketSite(RegistryFiles.original(root));
  }

  private Loaded load() throws IOException {
    var result = ComponentRegistry.load(root);
    return assertInstanceOf(
        Loaded.class, assertInstanceOf(Outcome.Done.class, result, result.toString()).value());
  }

  private List<Finding> refused() throws IOException {
    var result = ComponentRegistry.load(root);
    assertInstanceOf(Outcome.Refused.class, result, result.toString());
    return ((Outcome.Refused<Loaded>) result).findings();
  }

  private static Registration kind(Loaded loaded, String name) {
    return loaded.registrations().stream()
        .filter(kind -> kind.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /// The chord lowerer ignores its element and returns the offered words in iteration order.
  private static List<String> notes(Loaded loaded) throws LoweringRefusal {
    return kind(loaded, "chord").lower(null).stream()
        .map(form -> assertInstanceOf(Form.Solid.class, form))
        .map(solid -> solid.part().tag() + " at " + solid.box().min().x())
        .toList();
  }

  /// Installs a single provider against a valid opener and checks the sole refusal.
  private void assertProviderRefused(Class<?> entry, String cause, String... expected)
      throws IOException {
    var site = site();
    site.music();
    site.add("sample.voices", entry, DIRECT, List.of());
    site.lock();
    var findings = refused();
    assertEquals(1, findings.size());
    assertFinding(findings.getFirst(), cause, expected);
  }

  /// Checks an opening in isolation, with both candidate interfaces available.
  private void assertOwnerRefused(Class<?> entry, String cause, String... expected)
      throws IOException {
    var site = site();
    site.add(OWNER, entry, List.of(), EXPORTED, Tone.class, OtherTone.class);
    site.lock();
    var findings = refused();
    assertEquals(1, findings.size());
    assertFinding(findings.getFirst(), cause, expected);
  }

  /// Checks the catalog identity and the details needed to identify the offending declaration.
  private static void assertFinding(Finding finding, String cause, String... terms) {
    assertEquals("AE8008", finding.code().text(), finding.message());
    assertEquals(cause, finding.cause().text(), finding.message());
    String message = finding.message();
    for (String term : terms) {
      assertTrue(message.contains(term), message);
    }
  }

  /// Checks that the message lists every conflicting provider in component order.
  private static void assertProviders(Finding finding, String... providers) {
    String message = finding.message();
    int previous = -1;
    for (String provider : providers) {
      int index = message.indexOf(provider);
      assertTrue(index > previous, message);
      previous = index;
    }
  }
}
