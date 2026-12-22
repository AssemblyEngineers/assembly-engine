package fixture.kits;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;

/// Gives each paint a part of the shell role tagged with the paint's name, and keeps what the kit
/// asked for, in order. It leaves out one paint, whose cells are then empty.
public final class Painter implements KitPainter {
  public static final Role SHELL =
      new Role(new RoleName("kits:shell"), SpatialClass.BODY, Scope.UNSCOPED);

  /// The paint the fixture kits use for a cell that the painter leaves out.
  public static final Name SPARE = new Name("spare");

  private final Name left;
  public final List<Name> asked = new ArrayList<>();
  public final List<BlockState> blocks = new ArrayList<>();

  public Painter() {
    this(SPARE);
  }

  public Painter(Name left) {
    this.left = left;
  }

  @Override
  public Optional<Part> paint(Name paint, BlockState block) {
    asked.add(paint);
    blocks.add(block);
    if (paint.equals(left)) {
      return Optional.empty();
    }
    return Optional.of(Part.of(SHELL, paint.text(), block));
  }
}
