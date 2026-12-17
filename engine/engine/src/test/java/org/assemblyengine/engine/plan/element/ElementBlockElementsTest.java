package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.compose.Lowered.Standing;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/// Pins what an element gives for a member the kind declares as a list of element names: the number
/// of names, the name at an index, the value of a read through the name at an index, the argument
/// errors of a call that does not fit the declaration, and the refusal that a read through a list
/// or an element the design left out records before the call throws.
class ElementBlockElementsTest {
  private static final Name ARMS = new Name("arms");
  private static final Name SPUR = new Name("spur");
  private static final Name SIZE = new Name("size");
  private static final Name ROWS = new Name("rows");
  private static final RoleName FRAME = new RoleName("shapes:frame");
  private static final Read ARMS_FRAME = new Read.OfFacet(ARMS, FRAME);
  private static final Read ARMS_COMPOSED = new Read.OfComposedFacet(ARMS, FRAME);
  private static final Read ARMS_SIZE = new Read.OfFeature(ARMS, SIZE);
  private static final Read SPUR_FRAME = new Read.OfFacet(SPUR, FRAME);
  private static final Read SPUR_SIZE = new Read.OfFeature(SPUR, SIZE);
  private static final Read SPUR_COMPOSED = new Read.OfComposedFacet(SPUR, FRAME);
  private static final List<Member> MEMBERS =
      List.of(
          Member.optional(Member.elements(ARMS)),
          Member.optional(SPUR, Member.Type.ELEMENT),
          Member.records(ROWS, new Member(SIZE, Member.Type.INTEGER)));
  private static final List<Read> READS =
      List.of(ARMS_FRAME, ARMS_COMPOSED, ARMS_SIZE, SPUR_FRAME, SPUR_SIZE, SPUR_COMPOSED);

  /// The cells of one road, one cell each so that the facet of a name differs from another's.
  private static SortedMap<Position, SetCell> cells(long x) {
    var cells = new TreeMap<Position, SetCell>();
    cells.put(
        new Position(x, 0, 0),
        new SetCell(
            "minecraft:stone",
            Map.of(),
            java.util.Optional.empty(),
            Standing.STRUCTURE,
            java.util.Optional.empty()));
    return cells;
  }

  /// A block whose list names two roads, each read of the list has a value for each, and the
  /// optional element names a third.
  private static ElementBlock held() {
    var extension =
        new Site.Extension(
            "hub",
            new Place.Position("hub.ae", 1, 7),
            "fixture",
            "junction",
            Map.of(
                "arms", new Site.MemberValue.ElementsValue(List.of("east", "north")),
                "spur", new Site.MemberValue.ElementValue("south")),
            Map.of());
    var reads =
        new ElementBlock.Reads(
            READS,
            Map.of(
                new Read.OfFeature(ARMS, SIZE),
                    List.of(new Value.OfInteger(5), new Value.OfInteger(6)),
                new Read.OfFeature(SPUR, SIZE), List.of(new Value.OfInteger(7))),
            Map.of(
                new Read.OfFacet(ARMS, FRAME), List.of(cells(1), cells(2)),
                new Read.OfFacet(SPUR, FRAME), List.of(cells(3))),
            Map.of(
                new Read.OfComposedFacet(ARMS, FRAME), List.of(cells(4), cells(5)),
                new Read.OfComposedFacet(SPUR, FRAME), List.of(cells(6))),
            new ReadLog());
    return new ElementBlock(
        extension, MEMBERS, reads, Map.of(), new Digests(List.of(extension), Map.of()));
  }

  /// A block of the same kind whose design gave neither the list nor the optional element, so no
  /// read has a value.
  private static ElementBlock left() {
    var extension =
        new Site.Extension(
            "lone", new Place.Position("lone.ae", 1, 7), "fixture", "junction", Map.of(), Map.of());
    var reads = new ElementBlock.Reads(READS, Map.of(), Map.of(), Map.of(), new ReadLog());
    return new ElementBlock(
        extension, MEMBERS, reads, Map.of(), new Digests(List.of(extension), Map.of()));
  }

  /// A block whose design gave an empty list.
  private static ElementBlock empty() {
    var extension =
        new Site.Extension(
            "empty",
            new Place.Position("empty.ae", 1, 7),
            "fixture",
            "junction",
            Map.of("arms", new Site.MemberValue.ElementsValue(List.of())),
            Map.of());
    var reads =
        new ElementBlock.Reads(
            READS,
            Map.of(new Read.OfFeature(ARMS, SIZE), List.of()),
            Map.of(new Read.OfFacet(ARMS, FRAME), List.of()),
            Map.of(new Read.OfComposedFacet(ARMS, FRAME), List.of()),
            new ReadLog());
    return new ElementBlock(
        extension, MEMBERS, reads, Map.of(), new Digests(List.of(extension), Map.of()));
  }

  private static void assertRefuses(ElementBlock block, Executable read) {
    assertFalse(block.reads().log().refused());
    assertThrows(IllegalStateException.class, read);
    assertTrue(block.reads().log().refused());
  }

  private static void assertDoesNotRefuse(
      ElementBlock block, Class<? extends Throwable> thrown, Executable read) {
    assertThrows(thrown, read);
    assertFalse(block.reads().log().refused());
  }

  @Test
  void countIsTheNumberOfNamesTheDesignWroteAndAnEmptyListCountsNone() {
    assertEquals(2, held().count(ARMS));
    assertEquals(0, empty().count(ARMS));
  }

  @Test
  void elementGivesTheNameAtTheIndexInTheOrderTheDesignWroteThem() {
    assertEquals("east", held().element(ARMS, 0).text());
    assertEquals("north", held().element(ARMS, 1).text());
    assertEquals("south", held().element(SPUR).text());
  }

  @Test
  void aReadThroughAListGivesTheValueOfTheNameAtTheIndex() {
    ElementBlock block = held();

    assertEquals(5, ((Value.OfInteger) block.feature(ARMS, 0, SIZE)).integer());
    assertEquals(6, ((Value.OfInteger) block.feature(ARMS, 1, SIZE)).integer());
    assertTrue(block.facet(ARMS, 0, FRAME).sets(new Position(1, 0, 0)));
    assertTrue(block.facet(ARMS, 1, FRAME).sets(new Position(2, 0, 0)));
    assertTrue(block.composedFacet(ARMS, 0, FRAME).sets(new Position(4, 0, 0)));
    assertTrue(block.composedFacet(ARMS, 1, FRAME).sets(new Position(5, 0, 0)));
    assertEquals(7, ((Value.OfInteger) block.feature(SPUR, SIZE)).integer());
    assertTrue(block.facet(SPUR, FRAME).sets(new Position(3, 0, 0)));
    assertTrue(block.composedFacet(SPUR, FRAME).sets(new Position(6, 0, 0)));
    assertFalse(block.reads().log().refused());
  }

  @Test
  void anIndexOutsideTheListIsAnArgumentErrorThatRefusesNothing() {
    ElementBlock block = held();

    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.element(ARMS, 2));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.element(ARMS, -1));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.feature(ARMS, 2, SIZE));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.facet(ARMS, -1, FRAME));
    assertDoesNotRefuse(
        block, IllegalArgumentException.class, () -> block.composedFacet(ARMS, 2, FRAME));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> empty().element(ARMS, 0));
  }

  @Test
  void aCallThatDoesNotFitTheDeclarationIsAnArgumentErrorThatRefusesNothing() {
    ElementBlock block = held();
    ElementBlock absent = left();

    // A list is read with an index, and a single element without one.
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.element(ARMS));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.facet(ARMS, FRAME));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.feature(ARMS, SIZE));
    assertDoesNotRefuse(
        block, IllegalArgumentException.class, () -> block.composedFacet(ARMS, FRAME));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.element(SPUR, 0));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.facet(SPUR, 0, FRAME));
    // A member the kind does not declare, or of another type, and a read it does not declare.
    assertDoesNotRefuse(
        block, IllegalArgumentException.class, () -> block.element(new Name("none"), 0));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.element(ROWS, 0));
    assertDoesNotRefuse(
        block,
        IllegalArgumentException.class,
        () -> block.facet(ARMS, 0, new RoleName("shapes:other")));
    assertDoesNotRefuse(block, IllegalArgumentException.class, () -> block.count(SPUR));
    // The same through members the design left out.
    assertDoesNotRefuse(absent, IllegalArgumentException.class, () -> absent.element(ARMS));
    assertDoesNotRefuse(absent, IllegalArgumentException.class, () -> absent.facet(ARMS, FRAME));
    assertDoesNotRefuse(
        absent,
        IllegalArgumentException.class,
        () -> absent.facet(ARMS, 0, new RoleName("shapes:other")));
    assertDoesNotRefuse(
        absent,
        IllegalArgumentException.class,
        () -> absent.facet(SPUR, new RoleName("shapes:other")));
  }

  @Test
  void aNullNameIsANullPointerThatRefusesNothing() {
    ElementBlock block = left();

    assertDoesNotRefuse(block, NullPointerException.class, () -> block.count(null));
    assertDoesNotRefuse(block, NullPointerException.class, () -> block.element(null, 0));
    assertDoesNotRefuse(block, NullPointerException.class, () -> block.feature(null, 0, SIZE));
    assertDoesNotRefuse(block, NullPointerException.class, () -> block.feature(ARMS, 0, null));
    assertDoesNotRefuse(block, NullPointerException.class, () -> block.facet(ARMS, 0, null));
    assertDoesNotRefuse(
        block, NullPointerException.class, () -> block.composedFacet(ARMS, 0, null));
    assertDoesNotRefuse(block, NullPointerException.class, () -> block.facet(SPUR, null));
  }

  @Test
  void everyReadOfAListTheDesignLeftOutThrowsAndRefusesTheElementBeforeTheIndexIsLookedAt() {
    for (int index : new int[] {0, 7, -1}) {
      ElementBlock block = left();
      assertRefuses(block, () -> block.element(ARMS, index));

      ElementBlock facet = left();
      assertRefuses(facet, () -> facet.facet(ARMS, index, FRAME));

      ElementBlock feature = left();
      assertRefuses(feature, () -> feature.feature(ARMS, index, SIZE));

      ElementBlock composed = left();
      assertRefuses(composed, () -> composed.composedFacet(ARMS, index, FRAME));
    }

    ElementBlock count = left();
    assertRefuses(count, () -> count.count(ARMS));
  }

  @Test
  void everyReadOfAnOptionalElementTheDesignLeftOutThrowsAndRefusesTheElement() {
    ElementBlock element = left();
    assertRefuses(element, () -> element.element(SPUR));

    ElementBlock facet = left();
    assertRefuses(facet, () -> facet.facet(SPUR, FRAME));

    ElementBlock feature = left();
    assertRefuses(feature, () -> feature.feature(SPUR, SIZE));

    ElementBlock composed = left();
    assertRefuses(composed, () -> composed.composedFacet(SPUR, FRAME));
  }

  @Test
  void aReadOfAnAbsentRecordsMemberThrowsAndRefusesNothing() {
    ElementBlock block = left();

    assertDoesNotRefuse(block, IllegalStateException.class, () -> block.count(ROWS));
    assertDoesNotRefuse(block, IllegalStateException.class, () -> block.record(ROWS, 0));
  }

  @Test
  void theFirstReadThatRefusesStandsAndALaterOneChangesNothing() {
    ElementBlock block = left();

    assertThrows(IllegalStateException.class, () -> block.element(SPUR));
    assertThrows(IllegalStateException.class, () -> block.facet(ARMS, 0, FRAME));

    assertTrue(block.reads().log().refused());
    assertFalse(block.reads().log().counts(new Read.OfFacet(ARMS, FRAME), 0));
  }

  /// A block whose design gave the list and left the optional element out.
  private static ElementBlock partly() {
    var extension =
        new Site.Extension(
            "part",
            new Place.Position("part.ae", 1, 7),
            "fixture",
            "junction",
            Map.of("arms", new Site.MemberValue.ElementsValue(List.of("east", "north"))),
            Map.of());
    var reads =
        new ElementBlock.Reads(
            READS,
            Map.of(),
            Map.of(new Read.OfFacet(ARMS, FRAME), List.of(cells(1), cells(2))),
            Map.of(),
            new ReadLog());
    return new ElementBlock(
        extension, MEMBERS, reads, Map.of(), new Digests(List.of(extension), Map.of()));
  }

  @Test
  void everyFacetCountsWhileNoReadHasRefusedTheElement() {
    ElementBlock block = partly();
    ReadLog log = block.reads().log();
    var arms = new Read.OfFacet(ARMS, FRAME);

    block.facet(ARMS, 0, FRAME);

    assertFalse(log.refused());
    assertTrue(log.counts(arms, 0));
    assertTrue(log.counts(arms, 1));
  }

  @Test
  void onceAReadRefusesTheElementOnlyTheFacetsReadBeforeItCountAndTheRefusalIsNotMoved() {
    ElementBlock block = partly();
    ReadLog log = block.reads().log();
    var arms = new Read.OfFacet(ARMS, FRAME);

    block.facet(ARMS, 0, FRAME);
    assertThrows(IllegalStateException.class, () -> block.element(SPUR));
    block.facet(ARMS, 1, FRAME);
    assertThrows(IllegalStateException.class, () -> block.facet(SPUR, FRAME));

    assertTrue(log.refused());
    assertTrue(log.counts(arms, 0));
    assertFalse(log.counts(arms, 1));
    assertFalse(log.counts(new Read.OfFacet(SPUR, FRAME), 0));
  }
}
