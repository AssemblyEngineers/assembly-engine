package fixture.published.engine;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.ValueDeclarations;
import org.assemblyengine.extension.api.ValueKey;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;

/// A kind with a solved value, an optional second slot and independent digest references.
public final class Entry implements Component, Lowerer {
  private static final Name RESULT = new Name("result");
  private static final Name REVISION = new Name("revision");
  private static final Name SOURCES = new Name("sources");
  private static final Name INPUT = new Name("input");

  @Override
  public void register(Registry registry) {
    var key = new ValueKey("test.spark", new Name("level"), ValueKey.Type.INTEGER, 1);
    var publications = List.of(new ValueDeclarations.Publication(RESULT, key, 2));
    var values = new ValueDeclarations(publications, List.of(key), List.of(SOURCES));
    registry.elementKind(
        new ElementKind(
                new Name("unit"),
                List.of(
                    new Member(REVISION, Member.Type.INTEGER),
                    Member.solvedDataFile(RESULT),
                    Member.solvedDataFile(new Name("extra")),
                    Member.optional(Member.elements(SOURCES)),
                    Member.optional(INPUT, Member.Type.ELEMENT)),
                List.of(),
                List.of(new Read.OfDigest(INPUT)),
                this)
            .withValues(values));
  }

  /// A different revision makes the opaque payload stale while the level remains equal.
  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    if (!element.has(RESULT)) throw new LoweringRefusal("missing_solution");
    if (element.dataFile(RESULT).get() != element.integer(REVISION)) {
      throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
