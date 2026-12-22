package fixture.kits;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Section;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// A `truss` sweeps two chords along a straight leg and lays the first brace of its kit between
/// them, rising, falling and upright. The kit's section has the lower chord first.
final class Trusses implements Lowerer {
  private static final Name KIT = new Name("kit");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");
  private static final Name LOW = new Name("low");
  private static final Name HIGH = new Name("high");

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    Position from = element.box(FROM).min();
    Position to = element.box(TO).min();
    long rise = to.y() - from.y();
    long run = StrictMath.abs(to.x() - from.x()) + StrictMath.abs(to.z() - from.z());
    List<Section> chords =
        kit.section(kit.sections().get(0), Walls.heading(from, to), rise, run, new Painter());
    List<Section> profile = List.of(named(chords.get(0), LOW), named(chords.get(1), HIGH));
    Brace.Parts parts = kit.brace(kit.braces().get(0), new Painter());
    List<Brace> braces =
        List.of(
            new Brace(new Brace.End(LOW), new Brace.End(HIGH), 4, 8, 0, parts),
            new Brace(new Brace.End(HIGH), new Brace.End(LOW), 4, 8, 4, parts),
            new Brace(new Brace.End(LOW), new Brace.End(HIGH), 0, 8, 0, parts));
    List<Anchor> path = List.of(new Anchor.At(from), new Anchor.At(to));
    return List.of(
        new Form.Sweep(
            path, List.of(0L, 0L), Path.Laying.SEGMENTED, profile, List.of(), List.of(), braces));
  }

  /// A section of the kit with a name a brace can follow, since a kit's sections have none.
  private static Section named(Section section, Name name) {
    return new Section(
        section.across(), section.up(), section.toUp(), section.part(), Optional.of(name));
  }
}
