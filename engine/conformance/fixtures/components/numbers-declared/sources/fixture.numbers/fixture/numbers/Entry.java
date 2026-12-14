package fixture.numbers;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// A component built against level 0.5.6, which declares numbers and an integer, and whose lowerer
/// reads each number as a `Rational` and rounds it with `floor`, `ceil` and `round`.
public final class Entry implements Component {
  private static final Name GRADE = new Name("grade");
  private static final Name SHARE = new Name("share");
  private static final Name OFFSET = new Name("offset");
  private static final Name EXTRA = new Name("extra");
  private static final Name LANES = new Name("lanes");

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            Member.number(GRADE),
            Member.number(SHARE),
            Member.number(OFFSET),
            Member.optional(Member.number(EXTRA)),
            new Member(LANES, Member.Type.INTEGER));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) {
      // 6.250 is 25/4, and a half goes toward positive infinity.
      Rational grade = element.number(GRADE);
      expect(grade.numerator() == 25 && grade.denominator() == 4);
      expect(grade.floor() == 6 && grade.ceil() == 7 && grade.round() == 6);

      // 2/12 is 1/6.
      Rational share = element.number(SHARE);
      expect(share.numerator() == 1 && share.denominator() == 6);
      expect(share.floor() == 0 && share.ceil() == 1 && share.round() == 0);

      Rational offset = element.number(OFFSET);
      expect(offset.numerator() == -5 && offset.denominator() == 2);
      expect(offset.floor() == -3 && offset.ceil() == -2 && offset.round() == -2);

      expect(!element.has(EXTRA));
      expect(refuses(element));
      expect(element.integer(LANES) == 4);
      return List.of();
    }

    private static boolean refuses(Element element) {
      try {
        element.number(EXTRA);
      } catch (IllegalStateException absent) {
        return true;
      }
      return false;
    }

    private static void expect(boolean held) {
      if (!held) {
        throw new IllegalStateException("a number read wrong");
      }
    }
  }
}
