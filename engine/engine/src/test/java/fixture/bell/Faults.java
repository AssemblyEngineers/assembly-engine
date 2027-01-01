package fixture.bell;

import fixture.music.Music;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// Neither a feature nor a field inside a record supplies a top-level member.
public final class Faults implements Component, Lowerer {
  @Override
  public void register(Registry registry) {
    var pitch = new Name("pitch");
    var tones = Member.integers(new Name("tones"));
    var wrong = ElementKind.dataOnly(new Name("whistle"), List.of(tones, Member.integers(pitch)));
    registry.elementKind(wrong.withAspects(Music.TUNABLE));
    var nested = Member.records(new Name("notes"), Member.required(pitch, Member.Type.INTEGER));
    var kind = new ElementKind(
        new Name("bell"), List.of(tones, nested), List.of(Member.required(pitch, Member.Type.INTEGER)), List.of(), this);
    registry.elementKind(kind.withAspects(Music.TUNABLE));
    var repeated = ElementKind.dataOnly(new Name("chime"), List.of(tones, Member.required(pitch, Member.Type.INTEGER)));
    registry.elementKind(repeated.withAspects(Music.TUNABLE, Music.TUNABLE));
  }

  @Override
  public List<Form> lower(Element element) {
    throw new IllegalStateException("registration must never run the lowerer");
  }
}
