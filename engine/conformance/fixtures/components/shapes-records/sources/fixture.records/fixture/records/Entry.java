package fixture.records;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.space.Box;

/// A component built against level 0.5.5, which declares a list of records with a box, an integer,
/// a resource id and a choice for fields and an optional list, and whose lowerer reads `count` and
/// `record`, tests `has` for the optional list, and reads the fields of each record it is given.
public final class Entry implements Component {
  private static final Name STRETCHES = new Name("stretches");
  private static final Name SPURS = new Name("spurs");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");
  private static final Name MODE = new Name("mode");
  private static final Name AREA = new Name("area");
  private static final Name OWNER = new Name("owner");

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            Member.records(
                STRETCHES,
                Member.required(FROM, Member.Type.INTEGER),
                Member.required(TO, Member.Type.INTEGER),
                Member.choice(MODE, "surface", "tunnel", "viaduct"),
                Member.required(AREA, Member.Type.BOX),
                Member.required(OWNER, Member.Type.RESOURCE_ID)),
            Member.optional(Member.records(SPURS, Member.required(FROM, Member.Type.INTEGER))));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      expect(element.count(STRETCHES) == 2);
      RecordValue first = element.record(STRETCHES, 0);
      RecordValue second = element.record(STRETCHES, 1);
      expect(first.integer(FROM) == 600 && first.integer(TO) == 840);
      expect(second.integer(FROM) == 900 && second.integer(TO) == 960);
      expect(first.choice(MODE) == 1 && second.choice(MODE) == 2);
      expect(first.resourceId(OWNER).equals("town:hall"));
      Box area = second.box(AREA);
      expect(area.min().x() == 1 && area.max().z() == 4);

      // A record the engine gives is a proxy that equals itself and no other, where a view the
      // engine made of the same record would equal another view of it.
      expect(first.equals(first));
      expect(!first.equals(element.record(STRETCHES, 0)));
      expect(!first.equals(second));

      if (element.name().text().equals("alpha")) {
        expect(!element.has(SPURS));
        expect(refuses(element));
      } else {
        expect(element.has(SPURS) && element.count(SPURS) == 1);
        expect(element.record(SPURS, 0).integer(FROM) == 5);
      }
      return List.of();
    }

    private static boolean refuses(Element element) {
      try {
        element.count(SPURS);
      } catch (IllegalStateException absent) {
        return true;
      }
      return false;
    }

    private static void expect(boolean held) {
      if (!held) {
        throw new IllegalStateException("a record read wrong");
      }
    }
  }
}
