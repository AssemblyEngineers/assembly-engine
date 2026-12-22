package fixture.solveadmission.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// Registers a solved member and distinct named-input and failure-propagation edges.
public final class Entry implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    Name digest = new Name("digest");
    Name omitted = new Name("omitted");
    registry.elementKind(
        new ElementKind(
            new Name("route"),
            List.of(
                new Member(new Name("mode"), Member.Type.INTEGER),
                Member.solvedDataFile(new Name("answer")),
                Member.optional(Member.elements(new Name("inputs"))),
                Member.optional(new Name("input"), Member.Type.ELEMENT),
                Member.optional(Member.elements(digest)),
                Member.optional(omitted, Member.Type.ELEMENT),
                Member.optional(Member.openName(new Name("label"), new Name("tag")))),
            List.of(),
            List.of(new Read.OfDigest(digest), new Read.OfDigest(omitted)),
            this));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    int mode = (int) element.integer(new Name("mode"));
    if (mode == 1) throw new LoweringRefusal("stale_solution");
    if (mode == 2) throw new LoweringRefusal("re-solve " + element.name().text());
    if (mode == 3) throw new LoweringRefusal("re-solve " + element.name().text() + " first");
    if (mode == 4) throw new LoweringRefusal("re-solve other");
    if (mode == 5) throw new LoweringRefusal("some other problem");
    if (mode == 6) element.digestOf(new Name("omitted"));
    if (mode == 7) throw new LoweringRefusal("stale_solution later");
    return List.of();
  }
}
