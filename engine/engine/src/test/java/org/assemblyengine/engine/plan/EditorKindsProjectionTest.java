package org.assemblyengine.engine.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.editor.EditorQuery;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.language.Kinds;
import org.assemblyengine.engine.language.explain.EditorQueries;
import org.assemblyengine.engine.plan.core.Conditions;
import org.assemblyengine.engine.registry.Loaded;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// What the editor learns of a kind from a load: which members a block may leave out and the words
/// of each choice in the order the component declared them, from the registration through the
/// binding view to the editor's hover and completion.
class EditorKindsProjectionTest {
  private static final String COMPONENT = "example.roads";
  private static final String SITE = "site test { uses = [\"example.roads\"] }";
  private static final Loaded LOADED = loaded();

  private static Loaded loaded() {
    var members =
        List.of(
            new Member(new Name("class"), Member.Type.RESOURCE_ID),
            Member.optional(new Name("solved"), Member.Type.DATA_FILE),
            Member.choice(new Name("mode"), "viaduct", "tunnel", "surface"),
            Member.optional(Member.choice(new Name("grade"), "steep", "flat")));
    var route =
        new Registration(
            "route",
            COMPONENT,
            members,
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var plot =
        new Registration(
            "plot",
            COMPONENT,
            List.of(
                Member.records(
                    new Name("lots"),
                    // Declared out of name order, so a sort of the fields shows.
                    new Member(new Name("floors"), Member.Type.INTEGER),
                    new Member(new Name("area"), Member.Type.BOX),
                    Member.choice(new Name("use"), "shop", "home"))),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    return new Loaded(
        List.of(route, plot),
        List.of(COMPONENT),
        List.of(),
        Conditions.NONE,
        List.of(),
        List.of(),
        Map.of(),
        Map.of(),
        Map.of(),
        Optional.empty(),
        Map.of());
  }

  private static EditorQueries queries(String design) {
    return new EditorQueries(
        new EditorResult(
            List.of(),
            Map.of(
                "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
            List.of(),
            Optional.empty(),
            Optional.of(EditorProjection.metadata(LOADED, List.of())),
            Optional.empty(),
            new EditorResult.Status(
                new EditorResult.Stored.Unselected(),
                new EditorResult.Stored.Unselected(),
                List.of())));
  }

  private static EditorResult.Kind projected() {
    return projected("route");
  }

  private static EditorResult.Kind projected(String name) {
    return EditorProjection.metadata(LOADED, List.of()).kinds().stream()
        .filter(kind -> kind.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void theBindingKeepsAPlaceAlongsideItsExistingReadsAndPresentation() {
    var path = new Name("path");
    var anchor = new Name("anchor");
    var place = new PeerPlace(List.of(path), 1, 2, 3, List.of(), List.of(), List.of(anchor));
    var registration =
        new Registration(
            "trace",
            COMPONENT,
            List.of(
                new Member(path, Member.Type.POSITIONS), new Member(anchor, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfDigest(anchor)),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>(),
            new MemberPresentation.Kind(List.of(), List.of()),
            Optional.of(place));
    var loaded =
        new Loaded(
            List.of(registration),
            List.of(COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());

    var kind = EditorProjection.metadata(loaded, List.of()).kinds().getFirst();
    assertEquals(Optional.of(place), kind.peerPlace());
    assertEquals(
        List.of(new EditorResult.KindRead("anchor", EditorResult.ReadKind.DIGEST, "")),
        kind.reads());
    assertTrue(projected().peerPlace().isEmpty());
    assertTrue(EditorProjection.metadata(loaded.kinds()).kinds().getFirst().peerPlace().isEmpty());
  }

  @Test
  void anElementOrDataFileDefaultIsProjectedAsTheNameOrTheStringDeclared() {
    var style = Member.optional(new Name("style"), Member.Type.ELEMENT);
    var notes = Member.optional(new Name("notes"), Member.Type.DATA_FILE);
    var presentation =
        new MemberPresentation.Kind(
            List.of(
                new MemberPresentation.Declaration(
                    style,
                    MemberPresentation.builder().defaultElement(new Name("plain_style")).build(),
                    List.of()),
                new MemberPresentation.Declaration(
                    notes,
                    MemberPresentation.builder().defaultDataFile("example.roads:notes/a").build(),
                    List.of())),
            List.of());
    var kind =
        new Registration(
            "route",
            COMPONENT,
            List.of(style, notes),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>(),
            presentation);

    var members = EditorPresentation.of(kind).members();

    assertEquals(
        new JsonString("plain_style"), members.get("style").facts().members().get("default"));
    assertEquals(
        new JsonString("example.roads:notes/a"),
        members.get("notes").facts().members().get("default"));
  }

  @Test
  void projectedDeclarationsRetainSolvedAndRawDataFiles() {
    var kind =
        new Registration(
            "route",
            COMPONENT,
            List.of(
                Member.solvedDataFile(new Name("solution")),
                Member.optional(new Name("raw"), Member.Type.DATA_FILE)),
            List.of(),
            List.of(),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var load =
        new Loaded(
            List.of(kind),
            List.of(COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());

    var projected = EditorProjection.metadata(load, List.of()).kinds().getFirst();
    assertEquals(Optional.of(Set.of("solution")), projected.solved());
  }

  @Test
  void theBindingViewAndTheProjectedKindKeepTheFieldsOfARecordsMemberInDeclarationOrder() {
    Kinds.Declared lots = LOADED.kinds().components().get(COMPONENT).get("plot").get("lots");

    assertEquals(Kinds.Type.RECORDS, lots.type());
    assertEquals(
        List.of(
            new Kinds.Field("floors", Kinds.Type.INTEGER, List.of()),
            new Kinds.Field("area", Kinds.Type.BOX, List.of()),
            new Kinds.Field("use", Kinds.Type.CHOICE, List.of("shop", "home"))),
        lots.fields());
    assertEquals(
        Map.of(
            "lots",
            List.of(
                new EditorResult.Field("floors", "INTEGER", List.of()),
                new EditorResult.Field("area", "BOX", List.of()),
                new EditorResult.Field("use", "CHOICE", List.of("shop", "home")))),
        projected("plot").fields());
    assertEquals(Map.of(), projected().fields());
  }

  @Test
  void theHoverAndTheCompletionOfARecordsMemberKnowTheFieldsOfTheLoad() {
    String design = "plot p { lots = [ { floors = 1 use = \"home\" } ] }";
    String inside = "plot p { lots = [ { floors = 1 ";
    String words = "plot p { lots = [ { use = \"";

    var doc = queries(design).hover("a.ae", design.indexOf("lots")).orElseThrow().doc();

    assertEquals("lots: RECORDS (required)", doc.title());
    assertEquals(
        List.of("floors: INTEGER", "area: BOX", "use: CHOICE"), doc.sections().getFirst().items());
    assertEquals(
        List.of("area", "use"),
        queries(inside).completion("a.ae", inside.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
    assertEquals(
        List.of("home", "shop"),
        queries(words).completion("a.ae", words.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  // A load whose component declared a group of settings: the group reaches the editor's metadata
  // with its settings in the order declared, which of them a block may leave out, the words of
  // each choice and the fields of each records setting, and the editor offers it by name.
  @Test
  void theGroupOfSettingsAComponentDeclaredReachesTheEditorThroughTheProjection() {
    var group =
        new SettingsDeclaration(
            new Name("transport"),
            List.of(
                Member.records(
                    new Name("stretches"),
                    new Member(new Name("from"), Member.Type.INTEGER),
                    Member.choice(new Name("kind"), "flat", "steep")),
                Member.required(new Name("lanes"), Member.Type.INTEGER),
                Member.optional(Member.choice(new Name("mode"), "viaduct", "tunnel", "surface"))));
    var withGroup =
        new Loaded(
            LOADED.registrations(),
            LOADED.components(),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(COMPONENT, group),
            Map.of(),
            Optional.empty(),
            Map.of());

    EditorResult.Metadata metadata = EditorProjection.metadata(withGroup, List.of());

    assertEquals(1, metadata.groups().size());
    EditorResult.Group projected = metadata.groups().getFirst();
    assertEquals(COMPONENT, projected.component());
    assertEquals("transport", projected.name());
    assertEquals(List.of("stretches", "lanes", "mode"), List.copyOf(projected.members().keySet()));
    assertEquals(Set.of("mode"), projected.optional());
    assertEquals(Map.of("mode", List.of("viaduct", "tunnel", "surface")), projected.choices());
    assertEquals(
        Map.of(
            "stretches",
            List.of(
                new EditorResult.Field("from", "INTEGER", List.of()),
                new EditorResult.Field("kind", "CHOICE", List.of("flat", "steep")))),
        projected.fields());

    String design = "settings tr";
    var queries =
        new EditorQueries(
            new EditorResult(
                List.of(),
                Map.of(
                    "site.ae", new EditorResult.Source(SITE.getBytes(StandardCharsets.UTF_8)),
                    "a.ae", new EditorResult.Source(design.getBytes(StandardCharsets.UTF_8))),
                List.of(),
                Optional.empty(),
                Optional.of(metadata),
                Optional.empty(),
                new EditorResult.Status(
                    new EditorResult.Stored.Unselected(),
                    new EditorResult.Stored.Unselected(),
                    List.of())));
    assertEquals(
        List.of("transport"),
        queries.completion("a.ae", design.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  @Test
  void theBindingViewKeepsPresenceAndTheChoicesInDeclarationOrder() {
    Map<String, Kinds.Declared> route = LOADED.kinds().components().get(COMPONENT).get("route");

    assertEquals(false, route.get("mode").optional());
    assertEquals(true, route.get("grade").optional());
    assertEquals(true, route.get("solved").optional());
    assertEquals(List.of("viaduct", "tunnel", "surface"), route.get("mode").choices());
    assertEquals(List.of("steep", "flat"), route.get("grade").choices());
  }

  @Test
  void aKindsMembersStayInTheOrderItDeclaresThemInTheBindingViewTheProjectionAndTheHover() {
    // The component declares `class`, `solved`, `mode` and `grade`, which is not name order.
    List<String> declared = List.of("class", "solved", "mode", "grade");

    assertEquals(
        declared, List.copyOf(LOADED.kinds().components().get(COMPONENT).get("route").keySet()));
    assertEquals(declared, List.copyOf(projected().members().keySet()));

    var doc = queries("route r {}").hover("a.ae", 0).orElseThrow().doc();
    List<String> listed =
        doc.sections().getFirst().items().stream()
            .map(item -> item.substring(1, item.indexOf('`', 1)))
            .toList();
    assertEquals(declared, listed);
    assertTrue(
        doc.title().indexOf("class") < doc.title().indexOf("solved")
            && doc.title().indexOf("solved") < doc.title().indexOf("mode")
            && doc.title().indexOf("mode") < doc.title().indexOf("grade"),
        doc.title());
  }

  @Test
  void theProjectedKindNamesItsOptionalMembersAndKeepsTheChoicesInDeclarationOrder() {
    EditorResult.Kind kind = projected();

    assertEquals(Set.of("solved", "grade"), kind.optional());
    assertEquals(
        Map.of("mode", List.of("viaduct", "tunnel", "surface"), "grade", List.of("steep", "flat")),
        kind.choices());
  }

  @Test
  void theHoverOfAMemberGivesItsPresenceAndItsWordsInDeclarationOrder() {
    String design = "route r { mode = \"tunnel\" grade = \"flat\" solved = \"x\" }";
    var queries = queries(design);

    var mode = queries.hover("a.ae", design.indexOf("mode")).orElseThrow().doc();
    var grade = queries.hover("a.ae", design.indexOf("grade")).orElseThrow().doc();
    var solved = queries.hover("a.ae", design.indexOf("solved")).orElseThrow().doc();

    assertEquals("mode: CHOICE (required)", mode.title());
    assertEquals(List.of("viaduct", "tunnel", "surface"), mode.sections().getFirst().items());
    assertEquals("grade: CHOICE (optional)", grade.title());
    assertEquals(List.of("steep", "flat"), grade.sections().getFirst().items());
    assertEquals("solved: DATA_FILE (optional)", solved.title());
  }

  @Test
  void theHoverOfTheKindMarksTheOptionalMembersWithAQuestionMark() {
    var doc = queries("route r {}").hover("a.ae", 0).orElseThrow().doc();

    assertTrue(doc.title().contains("grade?: CHOICE"), doc.title());
    assertTrue(doc.title().contains("solved?: DATA_FILE"), doc.title());
    assertTrue(doc.title().contains("mode: CHOICE"), doc.title());
    assertTrue(doc.title().contains("class: RESOURCE_ID"), doc.title());
  }

  @Test
  void completionOffersTheOptionalMembersAndTheWordsOfAChoiceInCodePointOrder() {
    String members = "route r { class = \"a:b\"\n  ";
    String words = "route r { mode = \"";

    assertEquals(
        List.of(
            new EditorQuery.Completion("grade", EditorQuery.CompletionKind.MEMBER, "CHOICE"),
            new EditorQuery.Completion("mode", EditorQuery.CompletionKind.MEMBER, "CHOICE"),
            new EditorQuery.Completion("solved", EditorQuery.CompletionKind.MEMBER, "DATA_FILE")),
        queries(members).completion("a.ae", members.length()));
    assertEquals(
        List.of("surface", "tunnel", "viaduct"),
        queries(words).completion("a.ae", words.length()).stream()
            .map(EditorQuery.Completion::label)
            .toList());
  }

  @Test
  void theProjectedKindNamesEachSortOfReadAndGivesADigestReadItsOwnKind() {
    var after = new Name("after");
    var tie =
        new Registration(
            "tie",
            COMPONENT,
            List.of(Member.optional(after, Member.Type.ELEMENT)),
            List.of(),
            List.of(
                new Read.OfFeature(after, new Name("level")),
                new Read.OfFacet(after, new RoleName("shapes:frame")),
                new Read.OfComposedFacet(after, new RoleName("shapes:shell")),
                new Read.OfDigest(after)),
            new Lowers.Forms(_ -> List.of()),
            new TreeMap<>());
    var loaded =
        new Loaded(
            List.of(tie),
            List.of(COMPONENT),
            List.of(),
            Conditions.NONE,
            List.of(),
            List.of(),
            Map.of(),
            Map.of(),
            Map.of(),
            Optional.empty(),
            Map.of());

    EditorResult.Kind kind = EditorProjection.metadata(loaded, List.of()).kinds().getFirst();

    // A digest has no feature or role to name, so it carries no target.
    assertEquals(
        List.of(
            new EditorResult.KindRead("after", EditorResult.ReadKind.FEATURE, "level"),
            new EditorResult.KindRead("after", EditorResult.ReadKind.FACET, "shapes:frame"),
            new EditorResult.KindRead(
                "after", EditorResult.ReadKind.COMPOSED_FACET, "shapes:shell"),
            new EditorResult.KindRead("after", EditorResult.ReadKind.DIGEST, "")),
        kind.reads());
  }
}
