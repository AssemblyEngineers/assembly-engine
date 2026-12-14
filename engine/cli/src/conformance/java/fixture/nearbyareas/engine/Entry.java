package fixture.nearbyareas.engine;

import java.nio.ByteBuffer;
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

/// Declares the work areas and the saved answer used by the peer-area regression.
public final class Entry implements Component, Lowerer {
  private static final Name ANSWER = new Name("answer");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("earthwork"),
            List.of(
                Member.records(new Name("areas"), Member.peerArea(new Name("box"))),
                Member.solvedDataFile(ANSWER)),
            List.of(),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    ByteBuffer answer;
    try {
      answer = element.dataFile(ANSWER);
    } catch (IllegalStateException absent) {
      throw new LoweringRefusal("missing_solution");
    }
    var expected = element.digest();
    if (answer.remaining() != expected.remaining()) throw new LoweringRefusal("stale_solution");
    for (int index = 0; index < expected.remaining(); index++) {
      if (answer.get(index) != expected.get(index)) throw new LoweringRefusal("stale_solution");
    }
    return List.of();
  }
}
