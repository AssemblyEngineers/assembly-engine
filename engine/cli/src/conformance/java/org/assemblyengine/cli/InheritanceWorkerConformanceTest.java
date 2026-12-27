package org.assemblyengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.ElementValues;
import org.assemblyengine.authoring.SiteSettings;
import org.assemblyengine.canonical.json.CanonicalJson;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.canonical.json.JsonArray;
import org.assemblyengine.canonical.json.JsonInteger;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.canonical.json.JsonObject;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.canonical.json.JsonValue;
import org.assemblyengine.canonical.json.ReadResult;
import org.assemblyengine.engine.Engine;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.plan.InheritanceCase;
import org.assemblyengine.engine.plan.InheritanceCase.View;
import org.assemblyengine.engine.solve.MemberDefaultObservations;
import org.assemblyengine.engine.solve.PeerQueries;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/// Reads the supplied declarations through the actual worker accessors and compares the resulting
/// evidence with the independent fixture, without using the saved rows to construct the design.
class InheritanceWorkerConformanceTest {
  private static final Name WIDTH = new Name("width");
  private static final Name PARTS = new Name("parts");
  private static final JsonArray EMPTY = new JsonArray(List.of());

  @TestFactory
  List<DynamicTest> eachViewReturnsAndRecordsTheSameAnswer() throws IOException {
    var cases = InheritanceCase.cases();
    assertFalse(cases.isEmpty());
    return cases.stream()
        .flatMap(test ->
            test.views().stream()
                .map(view ->
                    DynamicTest.dynamicTest(
                        test.id() + " " + view,
                        () -> {
                          check(test, view, false);
                          check(test, view, true);
                        })))
        .toList();
  }

  /// The before and after readings use distinct settings and element views. Only the first binding
  /// supplies the fixture's saved evidence.
  private static void check(InheritanceCase test, View view, boolean after) {
    var binding = test.binding(after, view);
    var settings = settings(binding);
    var peers = new PeerQueries(binding, "fixture.near", InheritanceCase.target(view));
    var values = values(binding, view, peers);
    var element = view == View.PEER ? values.peer(settings) : values.element(settings);
    var member =
        values.members().stream()
            .filter(m -> m.name().equals(WIDTH) || m.name().equals(PARTS))
            .findFirst()
            .orElseThrow();
    var readings =
        new JsonArray(
            test.reads().stream().map(index -> read(test, element, member, index)).toList());
    assertEquals(
        test.answers(after),
        test.records() || test.reads().isEmpty() ? readings : readings.elements().getFirst());
    if (after) return;
    var observations = new LinkedHashMap<String, JsonValue>();
    observations.put("settingDefaults", settings.observedDefaults());
    settings.observedInheritance().ifPresent(rows -> observations.put("inheritance", rows));
    peers.observation().ifPresent(rows -> observations.put("peers", rows));
    var bytes =
        Engine.solvedContext(
            binding,
            InheritanceCase.target(view),
            "route",
            new JsonObject(observations),
            EditorResult.ProtectionsRead.ASKED,
            peers.viewNames());
    var fields = ((JsonObject) ((ReadResult.Accepted) CanonicalJson.read(bytes)).value()).members();
    assertEquals(test.saved(), fields.getOrDefault("inheritance", JsonNull.NULL));
  }

  /// A named view follows the link in the reader. A peer view is returned by the recorded query.
  private static ElementValues values(
      EditorResult.SolvedBinding binding, View view, PeerQueries peers) {
    var source =
        switch (view) {
          case TARGET -> binding.elements().getFirst();
          case NAMED -> {
            var reader = binding.elements().getLast();
            var name = ((JsonString) reader.members().get("link").value()).value();
            yield binding.elements().stream()
                .filter(e -> e.name().equals(name))
                .findFirst()
                .orElseThrow();
          }
          case PEER -> peers.ask("trace").getFirst();
        };
    var kind =
        binding.metadata().kinds().stream()
            .filter(k -> k.component().equals(source.component()) && k.name().equals(source.kind()))
            .findFirst()
            .orElseThrow();
    return WorkerBinding.peer(kind, source, new byte[32]);
  }

  /// Use the worker's ordinary settings projection, including other registered components.
  private static SiteSettings settings(EditorResult.SolvedBinding binding) {
    var fingerprint = Fingerprint.of(new byte[0]).text();
    var fingerprints =
        binding.uses().stream().collect(Collectors.toMap(id -> id, _ -> fingerprint));
    var load = new EditorResult.RegisteredLoad(fingerprints, binding.uses(), Optional.empty());
    return WorkerBinding.settings(
        binding.metadata(), load, binding.settings(), new MemberDefaultObservations());
  }

  /// The case describes a refusal separately from a record removed before the second read.
  private static JsonValue read(InheritanceCase test, Element element, Member member, int index) {
    if (test.records() && index >= element.count(PARTS)) {
      assertThrows(IllegalArgumentException.class, () -> element.record(PARTS, index));
      return new JsonString("out-of-range");
    }
    try {
      return test.records()
          ? field(element.record(PARTS, index), member.fields().getFirst())
          : scalar(element, member);
    } catch (IllegalArgumentException refused) {
      return JsonNull.NULL;
    }
  }

  private static JsonValue scalar(Element element, Member member) {
    return switch (member.type()) {
      case INTEGER -> new JsonInteger(element.integerOrSetting(member));
      case NUMBER -> pair(element.numberOrSetting(member));
      case CHOICE -> new JsonInteger(element.choiceOrSetting(member));
      case BOX, RESOURCE_ID, ELEMENT, DATA_FILE, POSITIONS, RECORDS, ELEMENTS, INTEGERS, NAME ->
          throw new AssertionError(member);
    };
  }

  private static JsonValue field(RecordValue record, Member member) {
    return switch (member.type()) {
      case INTEGER -> new JsonInteger(record.integerOrSetting(member));
      case NUMBER -> pair(record.numberOrSetting(member));
      case CHOICE -> new JsonInteger(record.choiceOrSetting(member));
      case BOX, RESOURCE_ID, ELEMENT, DATA_FILE, POSITIONS, RECORDS, ELEMENTS, INTEGERS, NAME ->
          throw new AssertionError(member);
    };
  }

  private static JsonArray pair(Rational value) {
    return new JsonArray(
        List.of(new JsonInteger(value.numerator()), new JsonInteger(value.denominator())));
  }

  /// Two record members can have a field of the same name. Both contribute their own path even when
  /// the registered fallback is shared. The field index remains part of that identity.
  @Test
  void distinctRecordsShareOnlyTheDeclaration() throws IOException {
    var original = InheritanceCase.cases().getFirst().binding(false, View.TARGET);
    var settings = settings(original);
    var width = Member.optional(WIDTH, Member.Type.INTEGER);
    var parts = Member.records(PARTS, width);
    var other = Member.records(new Name("other"), width);
    var facts =
        new EditorResult.MemberPresentation(
            new JsonObject(Map.of()),
            Map.of("width", new JsonObject(Map.of("inherits", new JsonString("small")))));
    var records = new JsonArray(List.of(new JsonObject(Map.of())));
    var element =
        new ElementValues(
                "fixture.near",
                new Name("a"),
                List.of(parts, other),
                Map.of("parts", records, "other", records),
                ByteBuffer.wrap(new byte[32]),
                Map.of(),
                Map.of(),
                new EditorResult.Presentation(Map.of("parts", facts, "other", facts), List.of()))
            .element(settings);
    assertEquals(3, element.record(PARTS, 0).integerOrSetting(width));
    assertEquals(3, element.record(other.name(), 0).integerOrSetting(width));
    assertEquals(3, element.record(PARTS, 0).integerOrSetting(width));
    var rows = settings.observedInheritance().orElseThrow();
    assertEquals(
        """
        [[["a","other",0,"width"],"INTEGER",["fixture.near","style","small"],3],\
        [["a","parts",0,"width"],"INTEGER",["fixture.near","style","small"],3]]\
        """,
        new String(CanonicalJson.write(rows), StandardCharsets.UTF_8));
  }

  /// Reuse the number and choice declarations as record fields. The result is the same scalar the
  /// top-level accessor gives, with an indexed address in the saved row.
  @Test
  void exactNumberAndChoiceFieldsUseTheMembersOwnTypeAndOrder() throws IOException {
    for (var test : InheritanceCase.cases()) {
      if (!List.of("fraction", "choice-order").contains(test.id())) continue;
      var binding = test.binding(false, View.TARGET);
      var settings = settings(binding);
      var scalar = values(binding, View.TARGET, new PeerQueries(binding, "fixture.near", "a"));
      var width =
          scalar.members().stream()
              .filter(member -> member.name().equals(WIDTH))
              .findFirst()
              .orElseThrow();
      var facts =
          new EditorResult.MemberPresentation(
              new JsonObject(Map.of()),
              Map.of("width", scalar.presentation().member("width").facts()));
      var element =
          new ElementValues(
                  "fixture.near",
                  new Name("a"),
                  List.of(Member.records(PARTS, width)),
                  Map.of("parts", new JsonArray(List.of(new JsonObject(Map.of())))),
                  ByteBuffer.wrap(new byte[32]),
                  Map.of(),
                  Map.of(),
                  new EditorResult.Presentation(Map.of("parts", facts), List.of()))
              .element(settings);
      assertEquals(test.answers(false), field(element.record(PARTS, 0), width));
      var expected = ((JsonArray) ((JsonArray) test.saved()).elements().getFirst()).elements();
      var path =
          new JsonArray(
              List.of(
                  new JsonString("a"),
                  new JsonString("parts"),
                  new JsonInteger(0),
                  new JsonString("width")));
      var row = new JsonArray(List.of(path, expected.get(1), expected.get(2), expected.get(3)));
      assertEquals(new JsonArray(List.of(row)), settings.observedInheritance().orElseThrow());
    }
  }

  @Test
  void directSettingLookupAndARefusedDeclarationSupplyNoInheritanceRow() throws IOException {
    var original = InheritanceCase.cases().getFirst().binding(false, View.TARGET);
    var settings = settings(original);
    assertEquals(3, settings.setting(new Name("style"), new Name("small")).integerOrDefault());
    var element =
        values(original, View.TARGET, new PeerQueries(original, "fixture.near", "a"))
            .element(settings);
    assertThrows(
        IllegalArgumentException.class,
        () -> element.integerOrSetting(new Member(WIDTH, Member.Type.INTEGER)));
    assertEquals(Optional.empty(), settings.observedInheritance());
    assertEquals(EMPTY, settings.observedDefaults());
  }
}
