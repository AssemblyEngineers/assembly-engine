package fixture.stopsubjects.engine;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.NestedBlock;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// Declares the differently shaped members of the stop fixture's platform and crossing.
public final class Entry implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    var level = Member.optional(new Name("level"), Member.Type.INTEGER);
    var base = new Member(new Name("base"), Member.Type.INTEGER);
    registry.elementKind(
        new ElementKind(
            new Name("platform"),
            List.of(
                level,
                Member.records(new Name("rows"), base, level),
                Member.optional(
                    Member.records(
                        new Name("beats"),
                        Member.definesName(new Name("key"), new Name("tempo")),
                        level)),
                Member.optional(Member.records(new Name("empty_rows"), level)),
                Member.optional(Member.records(new Name("unset_rows"), level)),
                Member.optional(new Name("corners"), Member.Type.POSITIONS),
                Member.optional(Member.elements(new Name("peers"))),
                Member.solvedDataFile(new Name("answer"))),
            List.of(),
            List.of(),
            this));
    registry.nestedBlock(
        new NestedBlock(
            new Name("platform"),
            new Name("beats"),
            new Name("pulse"),
            new Name("key"),
            true,
            Map.of()));
    registry.elementKind(
        ElementKind.dataOnly(
            new Name("crossing"), List.of(new Member(new Name("clearance"), Member.Type.INTEGER))));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (element.has(new Name("beats")) && !element.has(new Name("answer"))) {
      throw new LoweringRefusal("missing_solution");
    }
    return List.of();
  }
}
