package org.assemblyengine.engine.plan.lower;

import static org.assemblyengine.sync.protocol.RegistryFixtures.family;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.JsonNull;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.solve.CapturedWorld;
import org.assemblyengine.engine.solve.LoweredBlockObservations;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.assemblyengine.sync.protocol.Registry;
import org.junit.jupiter.api.Test;

/// Checks what the kit fixtures are too small to show: the edges of each slope band, a rise no path
/// has, the length of a refusal, and a site with no registry.
class KitViewTest {
  @Test
  void aMissingRegistryRefusesBothSurfaceQueriesAndRecordsItsAbsence() {
    var kit =
        read(
            """
            kit sample {
              version = 2
              roles = { top = "t:flat" plain = "t:a" }
              legend = {}
              surfaces = { top = [ { block = "t:gentle" height = 1/2 } ] }
            }
            """);
    var evidence = new LoweredBlockObservations(new NoRegistry());
    var reads = new ArrayList<String>();
    var view = new KitView(kit, null, evidence::turned, () -> reads.add("kit"));
    assertEquals(List.of(new Name("top")), view.surfaces());
    assertEquals(List.of(), reads);
    assertTrue(view.hasSurface(new Name("top")));
    assertFalse(view.hasSurface(new Name("plain")));
    assertFalse(view.hasSurface(new Name("missing")));
    assertEquals(List.of("kit", "kit", "kit"), reads);
    assertEquals(Optional.empty(), evidence.observation());
    assertThrows(IllegalStateException.class, () -> view.surface(new Name("top")));
    assertEquals(Optional.of(JsonNull.NULL), evidence.observation());
    assertThrows(IllegalStateException.class, () -> view.wholeSurface(new Name("plain")));
    assertEquals(List.of("kit", "kit", "kit", "kit", "kit"), reads);
  }

  @Test
  void surfaceEvidenceIsRecordedOnlyOnAccess() {
    var observed = new ArrayList<String>();
    var kit =
        read(
            """
            kit sample {
              version = 2
              roles = { top = "t:flat" plain = "t:a" }
              legend = { t = top }
              surfaces = {
                top = [
                  { block = "t:gentle" height = 1/2 },
                  { block = "t:steep" height = 1/8 }
                ]
              }
            }
            """);
    var view = new KitView(kit, registry(), observed::add);
    Name top = new Name("top");
    Name plain = new Name("plain");
    assertEquals(List.of(top, plain), view.roles());
    assertEquals(List.of(top), view.surfaces());
    assertEquals(new BlockState("t:flat", Map.of()), view.role(top));
    assertEquals(new BlockState("t:a", Map.of()), view.role(plain));
    assertEquals(List.of(), observed);
    assertThrows(IllegalStateException.class, () -> view.surface(plain));
    assertThrows(IllegalStateException.class, () -> view.wholeSurface(top));
    var answer = view.surface(top).nearest(new Rational(3, 2));
    assertEquals(view.role(top), answer.fullBlock());
    assertEquals(new BlockState("t:gentle", Map.of()), answer.top().orElseThrow().block());
    assertEquals(List.of("t:steep", "t:gentle", "t:flat"), observed);
    assertEquals(2, view.wholeSurface(plain).nearest(new Rational(3, 2)).fullCount());
    assertEquals(List.of("t:steep", "t:gentle", "t:flat", "t:a"), observed);
  }

  private static final Role SHELL =
      new Role(new RoleName("test:shell"), SpatialClass.BODY, Scope.UNSCOPED);
  private static final KitPainter TAGGED =
      (paint, block) -> Optional.of(Part.of(SHELL, paint.text(), block));

  // Each brace block has its own facing, so the block a band gives can be told from the others.
  private static final String KIT =
      """
      kit k {
        version = 1
        roles = {
          a = "t:a"
          b = "t:a"
          stair = "t:stair[facing=east]"
        }
        legend = { p = a q = b s = x t = y u = z }
      }

      brace slant {
        flat = "t:flat[facing=east]"
        gentle = "t:gentle[facing=east]"
        diagonal = "t:diagonal[facing=east]"
        steep = "t:steep[facing=east]"
      }

      brace x {
        flat = "t:flat[facing=east]"
        gentle = "t:gentle[facing=east]"
        diagonal = "t:diagonal[facing=east]"
        steep = "t:steep[facing=east]"
      }

      brace y {
        flat = "t:a"
        gentle = "t:a"
        diagonal = "t:a"
        steep = "t:a"
      }

      brace z {
        flat = "t:fixed"
        gentle = "t:fixed"
        diagonal = "t:fixed"
        steep = "t:fixed"
      }

      section cell {
        bay = 1
        at = [0, 0]
        rows = [
          "s"
        ]
      }

      section column {
        bay = 1
        at = [0, 4]
        rows = [
          "pp",
          "p.",
          "qp",
          "pp",
          "pp"
        ]
      }

      section stuck {
        bay = 1
        at = [0, 0]
        rows = [
          "u"
        ]
      }

      part peg {
        cells = [
          { at = [0, 0, 1] role = a },
          { at = [1, 0, 0] role = b },
          { at = [0, 1, 0] role = stair },
          { at = [0, 0, 0] role = a }
        ]
      }
      """;

  @Test
  void aSlopeTakesTheBandOfItsRiseOverItsRun() throws LoweringRefusal {
    assertEquals("t:flat", banded(0, 4));
    assertEquals("t:flat", banded(0, 0));
    assertEquals("t:gentle", banded(1, 4));
    assertEquals("t:diagonal", banded(2, 4));
    assertEquals("t:diagonal", banded(8, 4));
    assertEquals("t:steep", banded(9, 4));
    assertEquals("t:steep", banded(1, 0));
    assertEquals("t:steep", banded(Long.MIN_VALUE, Long.MAX_VALUE / 4));
  }

  @Test
  void aBraceIsTurnedTheWayItsSlopeClimbs() throws LoweringRefusal {
    Map<Side, Side> back =
        Map.of(
            Side.NORTH, Side.SOUTH,
            Side.EAST, Side.WEST,
            Side.SOUTH, Side.NORTH,
            Side.WEST, Side.EAST);
    for (var heading : back.entrySet()) {
      assertEquals(heading.getKey(), facing(cell(heading.getKey(), 1, 4)));
      assertEquals(heading.getKey(), facing(cell(heading.getKey(), 0, 4)));
      assertEquals(heading.getValue(), facing(cell(heading.getKey(), -1, 4)));
    }
  }

  @Test
  void aSurfaceRoleKeepsItsFullBlockOnEachOrientedLine() throws LoweringRefusal {
    String original = KIT.replace("p = a", "p = stair");
    String extended =
        original.replace(
            "version = 1",
            """
            version = 2
              surfaces = { stair = [ { block = "t:flat" height = 1/2 } ] }\
            """);
    var ordinary = view(read(original));
    var surface = view(read(extended));
    var column = new Name("column");
    for (Side direction : List.of(Side.NORTH, Side.EAST, Side.SOUTH, Side.WEST)) {
      assertEquals(
          ordinary.section(column, direction, 0, 1, TAGGED),
          surface.section(column, direction, 0, 1, TAGGED));
    }
    assertEquals(
        ordinary.role(new Name("stair")),
        surface.surface(new Name("stair")).variants().getLast().block());
  }

  @Test
  void aSectionIsAskedUpEachColumnAndRunsWherePartsAreEqual() throws LoweringRefusal {
    var asked = new ArrayList<String>();
    List<Section> sections =
        view()
            .section(
                new Name("column"),
                Side.EAST,
                0,
                1,
                (paint, block) -> {
                  asked.add(paint.text());
                  return TAGGED.paint(paint, block);
                });

    assertEquals(List.of("a", "a", "b", "a", "a", "a", "a", "a", "a"), asked);
    Part a = Part.of(SHELL, "a", new BlockState("t:a", Map.of()));
    Part b = Part.of(SHELL, "b", new BlockState("t:a", Map.of()));
    assertEquals(
        List.of(
            Section.run(0, 0, 1, a),
            Section.run(0, 2, 2, b),
            Section.run(0, 3, 4, a),
            Section.run(1, 0, 2, a),
            Section.run(1, 4, 4, a)),
        sections);
  }

  @Test
  void aPaintLeftOutBreaksARun() throws LoweringRefusal {
    List<Section> sections =
        view()
            .section(
                new Name("column"),
                Side.EAST,
                0,
                1,
                (paint, block) ->
                    paint.text().equals("b") ? Optional.empty() : TAGGED.paint(paint, block));

    Part a = Part.of(SHELL, "a", new BlockState("t:a", Map.of()));
    assertEquals(
        List.of(
            Section.run(0, 0, 1, a),
            Section.run(0, 3, 4, a),
            Section.run(1, 0, 2, a),
            Section.run(1, 4, 4, a)),
        sections);
  }

  @Test
  void aPartIsPaintedInTheOrderOfItsOffsetsAndCannotBeChanged() {
    var asked = new ArrayList<String>();
    Map<Position, Part> part =
        view()
            .part(
                new Name("peg"),
                (paint, block) -> {
                  asked.add(paint.text() + " " + block.properties());
                  return paint.text().equals("b") ? Optional.empty() : TAGGED.paint(paint, block);
                });

    // By y, then z, then x, with the blocks as the file writes them.
    assertEquals(List.of("a {}", "b {}", "a {}", "stair {facing=east}"), asked);
    assertEquals(
        List.of(new Position(0, 0, 0), new Position(0, 0, 1), new Position(0, 1, 0)),
        List.copyOf(part.keySet()));
    assertThrows(UnsupportedOperationException.class, part::clear);
  }

  @Test
  void aBraceIsPaintedInTheOrderOfItsBandsAsTheFileWritesIt() {
    var asked = new ArrayList<String>();
    Brace.Parts parts =
        view()
            .brace(
                new Name("slant"),
                (paint, block) -> {
                  asked.add(paint.text() + " " + block.block() + " " + block.properties());
                  return TAGGED.paint(paint, block);
                });

    assertEquals(
        List.of(
            "slant t:flat {facing=east}",
            "slant t:gentle {facing=east}",
            "slant t:diagonal {facing=east}",
            "slant t:steep {facing=east}"),
        asked);
    assertEquals("t:steep", parts.steep().content().block());
  }

  @Test
  void aBracePainterMayNotLeaveOutASlope() {
    var refused =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                view()
                    .brace(
                        new Name("slant"),
                        (paint, block) ->
                            block.block().equals("t:diagonal")
                                ? Optional.empty()
                                : TAGGED.paint(paint, block)));

    assertEquals(
        "a brace has a part for every slope, and the painter left out t:diagonal of slant",
        refused.getMessage());
  }

  @Test
  void aNameTheKitLacksIsNamedWithItsKindAndTheKit() {
    var view = view();
    var lost = new Name("lost");
    assertFalse(view.hasRole(lost));
    assertFalse(view.hasBrace(lost));
    assertFalse(view.hasSection(lost));
    assertFalse(view.hasPart(lost));

    assertEquals("the kit k has no role lost", missing(() -> view.role(lost)));
    assertEquals("the kit k has no brace lost", missing(() -> view.brace(lost, TAGGED)));
    assertEquals(
        "the kit k has no section lost",
        missing(() -> {
          try {
            view.section(lost, Side.EAST, 0, 1, TAGGED);
          } catch (LoweringRefusal refusal) {
            throw new AssertionError(refusal);
          }
        }));
    assertEquals("the kit k has no part lost", missing(() -> view.part(lost, TAGGED)));
    assertEquals("the kit k has no part lost", missing(() -> view.hasElse(lost)));
    assertEquals("the kit k has no part lost", missing(() -> view.elsePart(lost)));
    assertEquals(
        "the part peg of the kit k has no else part",
        missing(() -> view.elsePart(new Name("peg"))));
  }

  @Test
  void aSectionTakesNoVerticalHeadingAndNoRunBelowZero() {
    var view = view();
    for (Side side : List.of(Side.UP, Side.DOWN)) {
      assertThrows(
          IllegalArgumentException.class,
          () -> view.section(new Name("column"), side, 0, 1, TAGGED));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> view.section(new Name("column"), Side.EAST, 0, -1, TAGGED));
  }

  @Test
  void aNullArgumentIsRefused() {
    var view = view();
    var column = new Name("column");

    assertThrows(NullPointerException.class, () -> view.hasRole(null));
    assertThrows(NullPointerException.class, () -> view.hasSurface(null));
    assertThrows(NullPointerException.class, () -> view.role(null));
    assertThrows(NullPointerException.class, () -> view.brace(new Name("slant"), null));
    assertThrows(NullPointerException.class, () -> view.part(new Name("peg"), null));
    assertThrows(NullPointerException.class, () -> view.section(column, Side.EAST, 0, 1, null));
    assertThrows(NullPointerException.class, () -> view.section(null, Side.EAST, 0, 1, TAGGED));
    assertThrows(NullPointerException.class, () -> view.section(column, null, 0, 1, TAGGED));
    assertThrows(
        NullPointerException.class,
        () -> view.section(column, Side.EAST, 0, 1, (paint, block) -> null));
  }

  @Test
  void aSiteWithNoRegistryGivesOnlyBlocksThatStayAsWritten() throws LoweringRefusal {
    var turned = new ArrayList<String>();
    var view = new KitView(kit("k"), null, turned::add);

    assertEquals(
        "t:flat",
        view.section(new Name("cell"), Side.EAST, 0, 1, TAGGED)
            .getFirst()
            .part()
            .content()
            .block());
    assertEquals(List.of(), turned);

    assertThrows(
        IllegalStateException.class,
        () -> view.section(new Name("cell"), Side.SOUTH, 0, 1, TAGGED));
    assertEquals(List.of("t:flat"), turned);
  }

  @Test
  void aSolveWithNoRegistryRecordsThatThereWasNone() {
    var observations = new LoweredBlockObservations(new NoRegistry());
    var view = new KitView(kit("k"), null, observations::turned);

    assertThrows(
        IllegalStateException.class,
        () -> view.section(new Name("cell"), Side.SOUTH, 0, 1, TAGGED));

    assertEquals(Optional.of(JsonNull.NULL), observations.observation());
  }

  @Test
  void eachBlockTheViewTurnsIsToldAndNoOther() throws LoweringRefusal {
    var turned = new ArrayList<String>();
    var view = new KitView(kit("k"), registry(), turned::add);

    view.role(new Name("stair"));
    view.brace(new Name("slant"), TAGGED);
    view.part(new Name("peg"), TAGGED);
    view.section(new Name("column"), Side.EAST, 0, 1, TAGGED);
    assertEquals(List.of(), turned);

    // A falling brace on an east path is turned to face west.
    view.section(new Name("cell"), Side.EAST, -1, 4, TAGGED);
    assertEquals(List.of("t:gentle"), turned);

    turned.clear();
    assertThrows(
        LoweringRefusal.class, () -> view.section(new Name("stuck"), Side.SOUTH, 0, 1, TAGGED));
    assertEquals(List.of("t:fixed"), turned);
  }

  @Test
  void aBlockThatCannotBeTurnedWorksEastExceptInABraceOnAFallingSlope() throws LoweringRefusal {
    var view = view();
    var stuck = new Name("stuck");

    assertEquals(1, view.section(stuck, Side.EAST, 1, 4, TAGGED).size());
    var refused =
        assertThrows(LoweringRefusal.class, () -> view.section(stuck, Side.EAST, -1, 4, TAGGED));
    assertEquals(
        "cannot turn to west the block t:fixed of the section stuck", refused.getMessage());
  }

  @Test
  void aRefusalThatNamesALongSectionIsCutToTheLengthAMessageMayHave() {
    String section = "s".repeat(300);
    var view = view(read(KIT.replace("section stuck", "section " + section)));

    var refused =
        assertThrows(
            LoweringRefusal.class, () -> view.section(new Name(section), Side.SOUTH, 0, 1, TAGGED));

    assertEquals(200, refused.getMessage().length());
    assertEquals(
        "cannot turn to south the block t:fixed of the section s",
        refused.getMessage().substring(0, 55));
  }

  /// A captured world with no registry, which no cell of is read.
  private static final class NoRegistry implements CapturedWorld {
    @Override
    public String block(int x, int y, int z) {
      throw CapturedWorld.unknown(x, y, z);
    }

    @Override
    public Optional<CapturedWorld.State> state(int x, int y, int z) {
      return Optional.empty();
    }

    @Override
    public Optional<Boolean> entity(int x, int y, int z) {
      return Optional.empty();
    }

    @Override
    public Optional<String> biome(int x, int y, int z) {
      return Optional.empty();
    }
  }

  private static String missing(Runnable asked) {
    return assertThrows(IllegalStateException.class, asked::run).getMessage();
  }

  private static String banded(long rise, long run) throws LoweringRefusal {
    return view()
        .section(new Name("cell"), Side.EAST, rise, run, TAGGED)
        .getFirst()
        .part()
        .content()
        .block();
  }

  private static BlockState cell(Side heading, long rise, long run) throws LoweringRefusal {
    return view().section(new Name("cell"), heading, rise, run, TAGGED).getFirst().part().content();
  }

  private static Side facing(BlockState block) {
    return switch (block.properties().get("facing")) {
      case "north" -> Side.NORTH;
      case "east" -> Side.EAST;
      case "south" -> Side.SOUTH;
      default -> Side.WEST;
    };
  }

  private static KitView view() {
    return view(kit("k"));
  }

  private static KitView view(Kit kit) {
    return new KitView(kit, registry(), _ -> {});
  }

  private static Kit kit(String name) {
    return read(KIT.replace("kit k {", "kit " + name + " {"));
  }

  private static Kit read(String text) {
    var read = KitReader.read("kit.aekit", text.getBytes(StandardCharsets.UTF_8), null, null);
    return (Kit) assertInstanceOf(Outcome.Done.class, read, read::toString).value();
  }

  private static Registry registry() {
    var blocks = new TreeMap<String, Registry.Family>();
    var facing =
        new Registry.States(
            Map.of("facing", List.of("north", "east", "south", "west")), Map.of("facing", "east"));
    for (String block : List.of("t:flat", "t:gentle", "t:diagonal", "t:steep", "t:stair")) {
      blocks.put(block, family(facing));
    }
    blocks.put("t:a", family(new Registry.States(Map.of(), Map.of())));
    // A facing that holds some of the horizontal directions cannot be turned.
    blocks.put(
        "t:fixed",
        family(
            new Registry.States(
                Map.of("facing", List.of("north", "south")), Map.of("facing", "north"))));
    return new Registry("1.20.1", Map.of("minecraft", "1.20.1"), blocks);
  }
}
