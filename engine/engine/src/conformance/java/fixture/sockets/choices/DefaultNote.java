package fixture.sockets.choices;

import fixture.sockets.music.Music.Tone;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The default is valid only if the component directly requires its provider.
public final class DefaultNote implements Component {
  @Override
  public void register(Registry registry) {
    var tone = Member.optional(Member.choice(new Name("tone"), Tone.SOCKET));
    var facts = MemberPresentation.builder().defaultValue("a_1").build();
    registry.settings(
        new SettingsDeclaration(new Name("music"), List.of(tone))
            .withPresentation(
                new MemberPresentation.Kind(List.of(tone.withPresentation(facts)), List.of())));
  }
}
