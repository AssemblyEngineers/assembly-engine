package fixture.sockets.choices;

import fixture.sockets.music.Music.Tone;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// One socket supplies a required member, a setting and an inherited record field.
public final class Note implements Component {
  @Override
  public void register(Registry registry) {
    var tone = Member.choice(new Name("tone"), Tone.SOCKET);
    var inherited = Member.optional(Member.choice(new Name("voice"), Tone.SOCKET));
    var rows = Member.optional(Member.records(new Name("rows"), inherited));
    var facts = MemberPresentation.builder().inherits(tone.name()).build();
    var row = new MemberPresentation.Declaration(
        rows, MemberPresentation.builder().build(), List.of(inherited.withPresentation(facts)));
    registry.elementKind(
        ElementKind.dataOnly(new Name("note"), List.of(tone, rows))
            .withPresentation(new MemberPresentation.Kind(List.of(row), List.of())));
    registry.settings(new SettingsDeclaration(new Name("music"), List.of(tone)));
  }
}
