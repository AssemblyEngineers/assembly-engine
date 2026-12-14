package fixture.digested;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ReportDeclaration;
import org.assemblyengine.extension.api.RuleDeclaration;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.report.Report;
import org.assemblyengine.extension.api.report.ReportContributor;
import org.assemblyengine.extension.api.rule.Rule;
import org.assemblyengine.extension.api.rule.WorldView;

/// A component built against level 0.5.8, which registers a kind with a read of a digest through an
/// optional `after` member and through an optional `arms` list, and whose lowerer, rule and report
/// contributor read the digest of the element's own members and, when the block holds them, the
/// digest of the element `after` names and of each element `arms` names, and hold what they are
/// given to the shape the API fixes: 32 bytes in a buffer of its own for each call, a digest of the
/// element that differs from the digest of its members, and the exceptions of a read it may not
/// make.
public final class Entry implements Component {
  private static final Name WIDTH = new Name("width");
  private static final Name AFTER = new Name("after");
  private static final Name ARMS = new Name("arms");
  private static final int SIZE = 32;

  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            new Member(WIDTH, Member.Type.INTEGER),
            Member.optional(AFTER, Member.Type.ELEMENT),
            Member.optional(ARMS, Member.Type.ELEMENTS));
    var reading = new Reading();
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            members,
            List.of(),
            List.of(new Read.OfDigest(AFTER), new Read.OfDigest(ARMS)),
            reading));
    registry.rule(new RuleDeclaration(new Name("route"), new Name("shape"), 1, reading));
    registry.report(new ReportDeclaration(new Name("route"), new Name("shape"), reading));
  }

  // The lowerer, the rule and the report contributor of the kind all hold a digest to the same
  // shape, since an element answers a rule and a contributor as it answers a lowerer.
  private static final class Reading implements Lowerer, Rule, ReportContributor {
    @Override
    public List<Form> lower(Element element) {
      hold(element);
      return List.of();
    }

    @Override
    public List<String> check(Element element, WorldView view) {
      hold(element);
      return List.of();
    }

    @Override
    public Report contribute(Element element, Facet planned) {
      hold(element);
      return Report.Bool.TRUE;
    }

    private static void hold(Element element) {
      ByteBuffer own = element.digest();
      ByteBuffer again = element.digest();
      expect(own.remaining() == SIZE && again.remaining() == SIZE);

      // A buffer is the caller's own: reading one moves no other.
      for (int i = 0; i < SIZE; i++) {
        expect(own.get() == again.get(i));
      }
      expect(own.remaining() == 0 && again.remaining() == SIZE);
      expect(element.digest().remaining() == SIZE);

      if (element.has(AFTER)) {
        ByteBuffer named = element.digestOf(AFTER);
        expect(named.remaining() == SIZE && element.digestOf(AFTER).remaining() == SIZE);
        expect(differs(named, element.digest()));
      } else {
        expect(absent(element));
      }
      if (element.has(ARMS)) {
        int count = element.count(ARMS);
        for (int i = 0; i < count; i++) {
          expect(element.digestOf(ARMS, i).remaining() == SIZE);
        }
        expect(listRefuses(element, count));
      }
      expect(refuses(element));
    }

    // A list is read at an index below its count, and at no other.
    private static boolean listRefuses(Element element, int count) {
      try {
        element.digestOf(ARMS);
        return false;
      } catch (IllegalArgumentException refused) {
        // The read of a list takes an index.
      }
      try {
        element.digestOf(ARMS, count);
        return false;
      } catch (IllegalArgumentException refused) {
        return true;
      }
    }

    private static boolean differs(ByteBuffer first, ByteBuffer second) {
      for (int i = 0; i < SIZE; i++) {
        if (first.get() != second.get()) {
          return true;
        }
      }
      return false;
    }

    // A member the block leaves out cannot be read.
    private static boolean absent(Element element) {
      try {
        element.digestOf(AFTER);
      } catch (IllegalStateException absent) {
        return true;
      }
      return false;
    }

    // A member no digest read goes through, and a name that is null, are arguments it refuses.
    private static boolean refuses(Element element) {
      try {
        element.digestOf(WIDTH);
        return false;
      } catch (IllegalArgumentException refused) {
        // The read of a member that holds one name takes no index.
      }
      try {
        element.digestOf(null);
        return false;
      } catch (NullPointerException refused) {
        return true;
      }
    }

    private static void expect(boolean held) {
      if (!held) {
        throw new IllegalStateException("a digest read wrong");
      }
    }
  }
}
