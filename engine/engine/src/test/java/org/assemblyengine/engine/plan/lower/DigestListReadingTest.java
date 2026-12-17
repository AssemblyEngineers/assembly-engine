package org.assemblyengine.engine.plan.lower;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.PlanData;
import org.assemblyengine.engine.plan.compose.Lowered;
import org.assemblyengine.engine.plan.core.TestBlocks;
import org.assemblyengine.engine.registry.Lowers;
import org.assemblyengine.engine.registry.Registration;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.sync.protocol.ChunkPos;
import org.assemblyengine.sync.protocol.Snapshot;
import org.assemblyengine.sync.protocol.SnapshotChunk;
import org.assemblyengine.world.snapshot.StoredSnapshot;
import org.junit.jupiter.api.Test;

/// Pins what lowering does with a digest read through a list of element names for a name that is
/// not the first or the last, and with publishers that differ: the reader waits for every name, one
/// bad name of any position stops it, and the digest at each index is that of its own name.
class DigestListReadingTest {
  private static final String COMPONENT = "fixture.digests";
  private static final Name ARMS = new Name("arms");
  private static final Name AFTER = new Name("after");
  private static final Box BOUNDS = new Box(new Position(0, 0, 0), new Position(31, 15, 15));
  private static final StoredSnapshot SNAPSHOT =
      new StoredSnapshot(
          "minecraft:overworld",
          0,
          0,
          16,
          new Snapshot.Area(0, 0, 2, 1),
          List.of(
              new SnapshotChunk.Ok(
                  new ChunkPos(0, 0),
                  List.of(PlanData.STONE, PlanData.AIR),
                  List.of(new SnapshotChunk.Run(0, 512), new SnapshotChunk.Run(1, 256 * 14))),
              PlanData.unsafe(1, 0)));

  /// The names of the elements whose lowerer was called, in the order it was.
  private final List<String> called = new ArrayList<>();

  /// The digests the lowerer of each element was given at the indexes of its list.
  private final Map<String, List<byte[]>> given = new TreeMap<>();

  /// A kind that names a list of elements and an optional element, reads the digest of each name at
  /// its index and refuses the elements named in `refuses`.
  private Registration node(Set<String> refuses) {
    Lowerer lowerer =
        element -> {
          String name = element.name().text();
          called.add(name);
          if (refuses.contains(name)) {
            throw new LoweringRefusal("refused");
          }
          if (element.has(ARMS)) {
            var digests = new ArrayList<byte[]>();
            for (int index = 0; index < element.count(ARMS); index++) {
              ByteBuffer digest = element.digestOf(ARMS, index);
              byte[] bytes = new byte[digest.remaining()];
              digest.get(bytes);
              digests.add(bytes);
            }
            given.put(name, digests);
          }
          return List.<Form>of();
        };

    return new Registration(
        "node",
        COMPONENT,
        List.of(
            Member.optional(Member.elements(ARMS)), Member.optional(AFTER, Member.Type.ELEMENT)),
        List.of(),
        List.of(new Read.OfDigest(ARMS), new Read.OfDigest(AFTER)),
        new Lowers.Forms(lowerer),
        new TreeMap<>());
  }

  private static Site.Extension element(String name, Map<String, Site.MemberValue> members) {
    return new Site.Extension(
        name,
        new Place.Position(name + ".ae", 1, 7),
        COMPONENT,
        "node",
        members,
        Map.of("width", "  width = " + name.hashCode() + "\n"));
  }

  private static Site.Extension plain(String name) {
    return element(name, Map.of());
  }

  private static Site.Extension listing(String name, String... arms) {
    return element(name, Map.of("arms", new Site.MemberValue.ElementsValue(List.of(arms))));
  }

  private static Site.Extension after(String name, String other) {
    return element(name, Map.of("after", new Site.MemberValue.ElementValue(other)));
  }

  private Map<String, Lowered> lower(Registration kind, List<Site.Extension> elements) {
    var site = new Site("minecraft:overworld", BOUNDS, List.of(), elements, List.of(), List.of());

    var lowered = new TreeMap<String, Lowered>();
    for (Lowered each : TestLowering.lower(site, List.of(kind), SNAPSHOT, PlanData.registry())) {
      lowered.put(each.element().name(), each);
    }
    return lowered;
  }

  private static Set<Cause> causes(Lowered lowered) {
    return assertInstanceOf(Lowered.Unresolved.class, lowered).causes();
  }

  @Test
  void aReaderWaitsForEveryNameOfItsListWhicheverPlaceTheLateOneHas() {
    // `d` reads `e`, so `d` is the late one, and the readers of a list that holds it first and last
    // are lowered after it, where the first or the last name alone would let them go sooner.
    lower(
        node(Set.of()),
        List.of(
            listing("a1", "c", "d"),
            listing("a2", "d", "c"),
            listing("a3", "c", "d", "f"),
            plain("c"),
            after("d", "e"),
            plain("e"),
            plain("f")));

    assertEquals(List.of("c", "e", "d", "a1", "a2", "f", "a3"), called);
  }

  @Test
  void aReaderOfAListWithARefusedNameOfAnyPlaceIsDependentAndNotCalled() {
    Map<String, Lowered> lowered =
        lower(
            node(Set.of("bad")),
            List.of(
                listing("first", "bad", "good", "good2"),
                listing("middle", "good", "bad", "good2"),
                listing("last", "good", "good2", "bad"),
                plain("bad"),
                plain("good"),
                plain("good2")));

    for (String reader : List.of("first", "middle", "last")) {
      assertEquals(Set.of(Cause.DEPENDENCY), causes(lowered.get(reader)), reader);
    }
    assertEquals(List.of("bad", "good", "good2"), called);
  }

  @Test
  void aListWithANameThatIsNoElementIsAnUnknownReadWhereverTheNameStandsAndIsNotCalled() {
    Map<String, Lowered> lowered =
        lower(
            node(Set.of()),
            List.of(
                listing("first", "ghost", "c", "d"),
                listing("middle", "c", "ghost", "d"),
                listing("last", "c", "d", "ghost"),
                plain("c"),
                plain("d")));

    for (String reader : List.of("first", "middle", "last")) {
      assertEquals(Set.of(Cause.UNKNOWN_READ), causes(lowered.get(reader)), reader);
    }
    assertEquals(List.of("c", "d"), called);
  }

  @Test
  void theDigestAtEachIndexIsTheDigestOfTheNameAtThatIndex() {
    var elements = List.of(listing("a", "c", "d", "e", "c"), plain("c"), plain("d"), plain("e"));
    lower(node(Set.of()), elements);

    List<byte[]> read = given.get("a");

    assertEquals(4, read.size());
    assertArrayEquals(named(elements, "c"), read.get(0));
    assertArrayEquals(named(elements, "d"), read.get(1));
    assertArrayEquals(named(elements, "e"), read.get(2));
    assertArrayEquals(named(elements, "c"), read.get(3));
  }

  private static byte[] named(List<Site.Extension> elements, String name) {
    return TestBlocks.namedDigest(elements, Map.of(), name);
  }
}
