package fixture.solved;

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

/// A component built against level 0.5.8, whose lowerer compares the digest of its element's own
/// members with the first 32 bytes of the data file its `solved` member names, as a solver that
/// writes the digest of what it solved from into the file it solves would have it do, and refuses
/// the element when they differ.
public final class Entry implements Component {
  private static final Name WIDTH = new Name("width");
  private static final Name SOLVED = new Name("solved");
  private static final int SIZE = 32;

  @Override
  public void register(Registry registry) {
    var members =
        List.of(new Member(WIDTH, Member.Type.INTEGER), new Member(SOLVED, Member.Type.DATA_FILE));
    registry.elementKind(
        new ElementKind(new Name("route"), members, List.of(), List.of(), new Forms()));
  }

  private static final class Forms implements Lowerer {
    @Override
    public List<Form> lower(Element element) throws LoweringRefusal {
      ByteBuffer file = element.dataFile(SOLVED);
      ByteBuffer digest = element.digest();
      if (file.remaining() < SIZE) {
        throw new LoweringRefusal("the file holds no digest");
      }

      for (int i = 0; i < SIZE; i++) {
        if (file.get() != digest.get()) {
          throw new LoweringRefusal("the file was solved for other members");
        }
      }
      return List.of();
    }
  }
}
