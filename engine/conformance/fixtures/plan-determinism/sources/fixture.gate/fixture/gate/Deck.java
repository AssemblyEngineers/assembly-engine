package fixture.gate;

import fixture.gate_ground.api.Ground;
import fixture.gate_link.api.Link;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Value;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;

/// The lowerer of `deck`. Each value it reads decides a block or a cell of the plan, so a lowerer
/// that was handed another value, or the same values in another order, gives another plan:
///
/// - the grade and the lift, exact numbers, with the setting `clearance`, decide how many layers
///   the deck is thick, and the grade with `clearance` how many waypoints it keeps;
/// - the setting `slope` decides how many waypoints it skips between two it keeps;
/// - the owner decides whether the deck is of logs or of stone;
/// - the mode `tunnel` widens the deck by one cell, and `viaduct` doubles the height of its piers;
/// - the records of `piers` become columns below the deck, worked on in the order of a queue, and
///   of two records at one x the later one decides the height, which stops above the ground when it
///   is short;
/// - the digest of the deck, of the element `after` names and of each of its arms, the bytes of its
///   data file and the order of its arms decide where a marker stands on the deck, and the setting
///   `style` what the marker is made of;
/// - the feature `top` and the facet of each arm decide the height of a marker;
/// - the records of the setting `bands` become kerbs along the deck's far edge.
///
/// The deck ends in a `Form.Terminal` at its highest x, facing east.
final class Deck implements Lowerer {
  private final Role role;

  Deck(Role role) {
    this.role = role;
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    Box span = element.box(Entry.SPAN);
    long clearance = element.setting(Entry.CLEARANCE).integer();
    Rational grade = element.number(Entry.GRADE);
    long lift = element.has(Entry.LIFT) ? element.number(Entry.LIFT).ceil() : 0;
    long layers = StrictMath.min(StrictMath.max(grade.round() - 4 + lift, 1), clearance);
    long bottom = span.min().y() - (layers - 1);

    String tag =
        element.has(Entry.OWNER) && element.resourceId(Entry.OWNER).equals("town:hall")
            ? "hall"
            : "deck";
    BlockState content =
        tag.equals("hall")
            ? new BlockState("minecraft:oak_log", Map.of("axis", "y"))
            : new BlockState("minecraft:stone", Map.of());
    Part stone = Part.of(role, tag, content);
    Part sand = Part.of(role, "marker", new BlockState("minecraft:sand", Map.of()));

    boolean tunnel = element.has(Entry.MODE) && element.choice(Entry.MODE) == 1;
    Position far =
        tunnel ? new Position(span.max().x(), span.max().y(), span.max().z() + 1) : span.max();
    List<Form> forms = new ArrayList<>();
    forms.add(
        new Form.Solid(new Box(new Position(span.min().x(), bottom, span.min().z()), far), stone));
    forms.add(new Form.Terminal(span.max(), Side.EAST));

    TreeMap<Position, Part> below = piers(element, span, bottom, stone);
    if (below.size() > 0) {
      forms.add(new Form.Cells(below));
    }

    TreeMap<Position, Part> above = new TreeMap<>();
    Part rail = Part.of(role, "rail", new BlockState("minecraft:stone", Map.of()));
    waypoints(element, grade, clearance, rail, above);
    bands(element, span, rail, sand, above);
    markers(element, span, stone, sand, above);
    if (above.size() > 0) {
      forms.add(new Form.Cells(above));
      long highest = span.max().y();
      for (Position cell : above.keySet()) {
        highest = StrictMath.max(highest, cell.y());
      }
      forms.add(
          new Form.Mark(
              new Name("crown"),
              new Anchor.At(new Position(span.min().x(), highest, span.min().z()))));
    }
    return forms;
  }

  // The columns of the piers, below the deck's lowest layer and not lower than the ground.
  private static TreeMap<Position, Part> piers(Element element, Box span, long bottom, Part stone) {
    boolean viaduct = element.has(Entry.MODE) && element.choice(Entry.MODE) == 2;
    TreeMap<Long, Long> heights = new TreeMap<>();
    ArrayList<Long> ribbed = new ArrayList<>();
    ArrayDeque<Long> pending = new ArrayDeque<>();
    int count = element.count(Entry.PIERS);
    for (int i = 0; i < count; i++) {
      pending.addLast(Long.valueOf(i));
    }
    while (!pending.isEmpty()) {
      RecordValue pier = element.record(Entry.PIERS, (int) pending.pollFirst().longValue());
      Long at = Long.valueOf(pier.integer(Entry.AT));
      long height = pier.integer(Entry.HEIGHT) * (viaduct ? 2 : 1);
      heights.put(at, Long.valueOf(height));
      if (pier.choice(Entry.STYLE) == 1) {
        ribbed.add(at);
      }
    }

    TreeMap<Position, Part> cells = new TreeMap<>();
    long z = span.min().z() + 1;
    long top = bottom - 1;
    for (Map.Entry<Long, Long> column : heights.entrySet()) {
      long x = column.getKey().longValue();
      long lowest =
          StrictMath.max(top - Link.reach(column.getValue().longValue()) + 1, Ground.sill());
      for (long y = lowest; y <= top; y++) {
        cells.put(new Position(x, y, z), stone);
      }
    }
    for (Long x : ribbed) {
      cells.put(new Position(x.longValue() + 1, top, z), stone);
    }
    return cells;
  }

  // Every `slope`th of the first waypoints, as many as twice the reach of the grade and clearance.
  private static void waypoints(
      Element element, Rational grade, long clearance, Part rail, TreeMap<Position, Part> above) {
    if (!element.has(Entry.WAYPOINTS)) {
      return;
    }
    Setting slope = element.setting(Entry.SLOPE);
    int stride = (int) (slope.has() ? StrictMath.max(slope.number().ceil(), 1) : 1);
    long reach =
        (long) StrictMath.sqrt((double) (clearance * clearance + grade.round() * grade.round()));
    List<Position> points = element.positions(Entry.WAYPOINTS);
    for (int i = 0; i < points.size() && i < reach * 2; i += stride) {
      above.put(points.get(i), rail);
    }
  }

  // A kerb along the far edge for each band of the settings, sand for a viaduct and stone
  // otherwise.
  private static void bands(
      Element element, Box span, Part rail, Part sand, TreeMap<Position, Part> above) {
    Setting bands = element.setting(Entry.BANDS);
    if (!bands.has()) {
      return;
    }
    int count = bands.count();
    for (int i = 0; i < count; i++) {
      RecordValue band = bands.record(i);
      long from = StrictMath.max(band.integer(Entry.FROM), span.min().x());
      long to = StrictMath.min(band.integer(Entry.TO), span.max().x());
      Part kerb = band.choice(Entry.MODE) == 2 ? sand : rail;
      for (long x = from; x <= to; x++) {
        above.put(new Position(x, span.max().y() + 1, span.max().z()), kerb);
      }
    }
  }

  // Markers on rows of the deck's own: where the digest of the deck says, where the digest of the
  // element `after` names says, one for each arm where the arm's digest says, and one where the
  // data file and the order of the arms say.
  private void markers(
      Element element, Box span, Part stone, Part sand, TreeMap<Position, Part> above)
      throws LoweringRefusal {
    Setting style = element.setting(Entry.STYLE);
    Part marker = style.has() && style.choice() == 1 ? sand : stone;
    long y = span.max().y() + 1;
    long z = span.min().z();
    ByteBuffer own = element.digest();
    above.put(new Position(span.min().x() + (own.get(0) & 3), y, z + 1), marker);

    if (element.has(Entry.AFTER)) {
      ByteBuffer after = element.digestOf(Entry.AFTER);
      above.put(
          new Position(span.min().x() + (after.get(0) & 3) + (after.get(1) & 1), y, z), marker);
    }

    int arms = element.has(Entry.ARMS) ? element.count(Entry.ARMS) : 0;
    long chain = 0;
    long armTop = span.max().y();
    for (int i = 0; i < arms; i++) {
      Value top = element.feature(Entry.ARMS, i, Entry.TOP);
      if (!(top instanceof Value.OfInteger) || ((Value.OfInteger) top).integer() < span.max().y()) {
        throw new LoweringRefusal("a deck meets its arms at their top");
      }
      armTop = ((Value.OfInteger) top).integer();
      Facet arm = element.facet(Entry.ARMS, i, role.name());
      Position west = new Position(span.min().x() - 1, span.max().y(), span.min().z());
      Position east = new Position(span.max().x() + 1, span.max().y(), span.min().z());
      if (!(arm.sets(west) || arm.sets(east))) {
        throw new LoweringRefusal("a deck touches each of its arms");
      }
      ByteBuffer named = element.digestOf(Entry.ARMS, i);
      chain = (chain * 2 + (named.get(0) & 3)) & 3;
      above.put(
          new Position(span.max().x() - (named.get(0) & 3), arm.bounds().max().y(), z + 2 + i),
          marker);
    }

    if (element.has(Entry.PROFILE)) {
      ByteBuffer profile = element.dataFile(Entry.PROFILE);
      above.put(
          new Position(span.min().x() + ((chain + profile.get(0)) & 3), armTop + 1, z + 4), marker);
    }
  }
}
