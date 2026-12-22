package fixture.kits;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// A `curve` sweeps the first section of its kit along a leg with one rounded corner, with a key at
/// every station that turns the section to the way the line runs there.
final class Curves implements Lowerer {
  private static final Name KIT = new Name("kit");
  private static final Name FROM = new Name("from");
  private static final Name BEND = new Name("bend");
  private static final Name TO = new Name("to");
  private static final Name RADIUS = new Name("radius");
  private static final Name POSTS = new Name("posts");

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    Position from = element.box(FROM).min();
    Position bend = element.box(BEND).min();
    Position to = element.box(TO).min();
    List<Long> radii = List.of(0L, element.integer(RADIUS), 0L);
    List<Path.Cell> cells = new Path(List.of(from, bend, to), radii).cells(0);
    List<Key> keys = new ArrayList<>();
    for (int i = 0; i < cells.size(); i++) {
      var profile = kit.section(kit.sections().get(0), cells.get(i).facing(), 0, 1, new Painter());
      keys.add(new Key(new Place.Station(i), profile));
    }
    List<Anchor> path = List.of(new Anchor.At(from), new Anchor.At(bend), new Anchor.At(to));
    return List.of(
        new Form.Sweep(
            path,
            radii,
            Path.Laying.WALKED,
            List.of(),
            List.of(new Slot(POSTS, 0, 4, 4)),
            keys,
            List.of()));
  }
}
