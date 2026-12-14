package fixture.kinds;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.read.Read;

/// Registers one element kind or part kind for each way the parts of a kind can disagree, each
/// named for it, then a kernel name whose members also repeat, which is refused only for its name,
/// and `beam` twice, first with a repeated member, so the second is a duplicate all the same.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Name on = new Name("on");
    Name at = new Name("at");
    Member element = new Member(on, Member.Type.ELEMENT);
    Member box = new Member(at, Member.Type.BOX);
    Member other = new Member(at, Member.Type.INTEGER);
    Member level = new Member(new Name("level"), Member.Type.INTEGER);
    Read read = new Read.OfFeature(on, new Name("level"));

    kind(registry, "twin_member", List.of(box, other), List.of(), List.of());
    kind(registry, "twin_feature", List.of(), List.of(level, level), List.of());
    kind(
        registry,
        "element_feature",
        List.of(),
        List.of(new Member(new Name("ward"), Member.Type.ELEMENT)),
        List.of());
    kind(
        registry,
        "stray_read",
        List.of(box),
        List.of(),
        List.of(new Read.OfFeature(at, new Name("level"))));
    kind(registry, "twin_read", List.of(element), List.of(), List.of(read, read));
    registry.partKind(new PartKind(new Name("perch"), List.of(element), new Parts()));
    kind(registry, "site", List.of(box, other), List.of(), List.of());
    kind(registry, "beam", List.of(box, other), List.of(), List.of());
    kind(registry, "beam", List.of(box), List.of(), List.of());
  }

  private static void kind(
      Registry registry,
      String name,
      List<Member> members,
      List<Member> features,
      List<Read> reads) {
    registry.elementKind(new ElementKind(new Name(name), members, features, reads, new Forms()));
  }
}
