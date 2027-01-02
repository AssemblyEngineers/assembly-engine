package fixture.sockets.selected;

import fixture.sockets.music.Music.Tone;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SettingsDeclaration;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The chosen word determines the cell. An earlier word must not move it.
public final class Selected implements Component, Lowerer {
  private final Member tone = Member.choice(new Name("tone"), Tone.SOCKET);
  private final Member voice = Member.optional(Member.choice(new Name("voice"), Tone.SOCKET));
  private Role role;

  @Override
  public void register(Registry registry) {
    role = registry.role(new RoleDeclaration(new Name("note"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.settings(new SettingsDeclaration(new Name("music"), List.of(tone)));
    var inherited = MemberPresentation.builder().inherits(tone.name()).build();
    var presentation = new MemberPresentation.Kind(List.of(voice.withPresentation(inherited)), List.of());
    registry.elementKind(new ElementKind(new Name("note"), List.of(voice), List.of(), List.of(), this)
        .withPresentation(presentation));
  }

  @Override
  public List<Form> lower(Element element) {
    var word = element.choiceWordOrSetting(voice);
    if (!word.equals(element.setting(tone.name()).choiceWord())) {
      throw new AssertionError("different setting and inherited words");
    }
    var at = new Position(word.text().equals("a_1") ? 1 : 0, 0, 0);
    return List.of(new Form.Solid(new Box(at, at),
        Part.of(role, word.text(), new BlockState("minecraft:stone", Map.of()))));
  }
}
