package fixture.bell;

import fixture.music.Music;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Two kinds with identical members differ only in their explicit claims.
public final class Bell implements Component {
  @Override
  public void register(Registry registry) {
    var members =
        List.of(
            Member.optional(new Name("pitch"), Member.Type.INTEGER),
            Member.integers(new Name("tones")));
    var bell = ElementKind.dataOnly(new Name("bell"), members);
    registry.elementKind(
        bell.withAspects(Music.TUNABLE, Music.PITCHED)
            .withPresentation(new MemberPresentation.Kind(List.of(), List.of())));
    registry.elementKind(ElementKind.dataOnly(new Name("chime"), members));
  }
}
