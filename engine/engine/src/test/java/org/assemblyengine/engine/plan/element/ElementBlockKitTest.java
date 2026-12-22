package org.assemblyengine.engine.plan.element;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.junit.jupiter.api.Test;

/// Which data file members give a kit. A plan reads every kit a raw member names too, so only the
/// member's declaration keeps such a member from giving it.
class ElementBlockKitTest {
  private static final Name LOOK = new Name("look");
  private static final String PATH = "data/kits/plain.aekit";

  private final Kit kit =
      (Kit)
          Proxy.newProxyInstance(
              Kit.class.getClassLoader(), new Class<?>[] {Kit.class}, (_, _, _) -> null);

  @Test
  void onlyAKitMemberGivesTheKitThatWasReadForItsFile() {
    var raw = element(new Member(LOOK, Member.Type.DATA_FILE));

    assertSame(kit, element(Member.kitFile(LOOK)).kit(LOOK));
    assertEquals(
        "pane declares no kit member look",
        assertThrows(IllegalArgumentException.class, () -> raw.kit(LOOK)).getMessage());
  }

  private ElementBlock element(Member member) {
    var extension =
        new Site.Extension(
            "tile",
            new Place.Position("design.ae", 1, 1),
            "fixture.looks",
            "pane",
            Map.of(LOOK.text(), new Site.MemberValue.DataFileValue(PATH)),
            Map.of());
    var files = Map.of(PATH, "kit plain {}".getBytes(StandardCharsets.UTF_8));
    return ElementBlock.ofRule(
        extension,
        List.of(member),
        List.of(),
        new Digests(List.of(extension), files),
        ElementData.raw(files).withKits(Map.of(PATH, kit)),
        GroupSettings.NONE.reads(extension, new SettingRefusals()),
        List.of());
  }
}
