package fixture.apex;

import fixture.base.api.Grade;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;

/// Names a class of `fixture.base`, which this does not require, and the method of `fixture.left`
/// and of `fixture.right` that gives `Grade` as each of them gets it. It reaches `fixture.base`
/// through both, and `fixture.base` has one class loader, so the three are the one class. This
/// registers the kind of each method only when the class it holds is the class that method gives,
/// which a copy of `fixture.base`'s classes for each chain would break. The classes are compiled
/// from stubs that no jar holds.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    registry.elementKind(new ElementKind(new Name("apex_" + Grade.word())));
    if (Grade.class == fixture.left.api.Via.grade()) {
      registry.elementKind(new ElementKind(new Name("apex_left_" + Grade.word())));
    }
    if (Grade.class == fixture.right.api.Via.grade()) {
      registry.elementKind(new ElementKind(new Name("apex_right_" + Grade.word())));
    }
  }
}
