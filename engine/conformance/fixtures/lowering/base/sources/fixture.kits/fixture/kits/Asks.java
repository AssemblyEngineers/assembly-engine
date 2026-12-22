package fixture.kits;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Brace;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Side;

/// An `ask` asks its kit every question there is and checks the answers against `asked.aekit`, then
/// sets its box. A rule the engine breaks ends the plan with an `IllegalStateException`. With
/// `mode` 1 it reads a role the kit lacks without asking first.
final class Asks implements Lowerer {
  private static final Name KIT = new Name("kit");
  private static final Name AT = new Name("at");
  private static final Name MODE = new Name("mode");
  private static final Name NOTHING = new Name("nothing");
  private static final Name STONE = new Name("stone");
  private static final Name STEP = new Name("step");
  private static final Name SPARE = new Name("spare");
  private static final Name STRUT = new Name("strut");
  private static final Name FACE = new Name("face");
  private static final Name BRACED = new Name("braced");
  private static final Name KNOB = new Name("knob");
  private static final Name BARE = new Name("bare");

  @Override
  public List<Form> lower(Element element) throws LoweringRefusal {
    Kit kit = element.kit(KIT);
    if (element.integer(MODE) == 1) {
      kit.role(NOTHING);
    }
    file(element);
    names(kit);
    questions(kit);
    missing(kit);
    refused(kit);
    section(kit);
    bands(kit);
    stamp(kit);
    Part part = Part.of(Painter.SHELL, "asked", kit.role(STONE));
    return List.of(new Form.Solid(element.box(AT), part));
  }

  /// A kit member is still a data file: its bytes and their digest are read as for any other.
  private static void file(Element element) {
    ByteBuffer bytes = element.dataFile(KIT);
    check(bytes.get() == 'k' && bytes.get() == 'i' && bytes.get() == 't', "R-KIT-25: the file");
    check(element.dataFileDigest(KIT).remaining() == 32, "R-KIT-25: the digest");
  }

  /// The kit's name and the names of its entries, each list in the order of the file.
  private static void names(Kit kit) {
    check(kit.name().equals(new Name("asked")), "R-KIT-27: name");
    listed(kit.roles(), List.of(STONE, STEP, SPARE));
    listed(kit.braces(), List.of(STRUT));
    listed(kit.sections(), List.of(FACE, BRACED));
    listed(kit.parts(), List.of(KNOB, BARE));
    check(kit.role(STEP).equals(stairs("east")), "R-KIT-28: a role as written");
  }

  /// Each kind of entry answers for its own names only.
  private static void questions(Kit kit) {
    check(kit.hasRole(STONE) && !kit.hasRole(STRUT), "R-KIT-27: roles");
    check(kit.hasBrace(STRUT) && !kit.hasBrace(STONE), "R-KIT-27: braces");
    check(kit.hasSection(FACE) && !kit.hasSection(KNOB), "R-KIT-27: sections");
    check(kit.hasPart(KNOB) && !kit.hasPart(FACE), "R-KIT-27: parts");
    check(kit.hasElse(KNOB) && !kit.hasElse(BARE), "R-KIT-30: else");
    check(kit.elsePart(KNOB).equals(BARE), "R-KIT-30: the else part");
  }

  /// A name the kit lacks, read without asking first.
  private static void missing(Kit kit) throws LoweringRefusal {
    int caught = 0;
    try {
      kit.role(NOTHING);
    } catch (IllegalStateException expected) {
      caught++;
    }
    try {
      kit.brace(NOTHING, new Painter());
    } catch (IllegalStateException expected) {
      caught++;
    }
    try {
      kit.section(NOTHING, Side.EAST, 0, 1, new Painter());
    } catch (IllegalStateException expected) {
      caught++;
    }
    try {
      kit.part(NOTHING, new Painter());
    } catch (IllegalStateException expected) {
      caught++;
    }
    try {
      kit.elsePart(BARE);
    } catch (IllegalStateException expected) {
      caught++;
    }
    check(caught == 5, "R-KIT-27: missing entries");
  }

  /// The arguments a kit refuses.
  private static void refused(Kit kit) throws LoweringRefusal {
    check(Kit.turns(Side.EAST) == 0 && Kit.turns(Side.SOUTH) == 1, "R-KIT-30: east and south");
    check(Kit.turns(Side.WEST) == 2 && Kit.turns(Side.NORTH) == 3, "R-KIT-30: west and north");
    int caught = 0;
    try {
      Kit.turns(Side.UP);
    } catch (IllegalArgumentException expected) {
      caught++;
    }
    try {
      kit.section(FACE, Side.DOWN, 0, 1, new Painter());
    } catch (IllegalArgumentException expected) {
      caught++;
    }
    try {
      kit.section(FACE, Side.EAST, 0, -1, new Painter());
    } catch (IllegalArgumentException expected) {
      caught++;
    }
    try {
      kit.brace(STRUT, new Painter(STRUT));
    } catch (IllegalArgumentException expected) {
      caught++;
    }
    check(caught == 4, "R-KIT-29: refused arguments");
  }

  /// A section asks once for each cell, column by column, with blocks turned to its heading.
  private static void section(Kit kit) throws LoweringRefusal {
    Painter painter = new Painter();
    check(kit.section(FACE, Side.SOUTH, 0, 1, painter).size() == 2, "R-KIT-31: two sections");
    listed(painter.asked, List.of(STONE, STEP, SPARE));
    check(painter.blocks.get(1).equals(stairs("south")), "R-KIT-33: turned");
  }

  /// A brace's cell takes the band of the slope, turned the way the slope climbs.
  private static void bands(Kit kit) throws LoweringRefusal {
    BlockState flat = new BlockState("minecraft:stone", Map.of());
    BlockState log = new BlockState("minecraft:oak_log", Map.of("axis", "x"));
    painted(kit, Side.EAST, 0, 4, flat);
    painted(kit, Side.EAST, 1, 4, gentle("east"));
    painted(kit, Side.EAST, -1, 4, gentle("west"));
    painted(kit, Side.WEST, -1, 4, gentle("east"));
    painted(kit, Side.EAST, 2, 4, stairs("east"));
    painted(kit, Side.EAST, 8, 4, stairs("east"));
    painted(kit, Side.EAST, 9, 4, log);
    painted(kit, Side.SOUTH, -9, 4, new BlockState("minecraft:oak_log", Map.of("axis", "z")));
  }

  private static void painted(Kit kit, Side heading, long rise, long run, BlockState block)
      throws LoweringRefusal {
    Painter painter = new Painter();
    kit.section(BRACED, heading, rise, run, painter);
    check(painter.blocks.get(0).equals(block), "R-KIT-32: the block of the band");
  }

  /// A part and a brace give their blocks as the file writes them.
  private static void stamp(Kit kit) {
    Painter knob = new Painter();
    kit.part(KNOB, knob);
    listed(knob.asked, List.of(STONE, STEP));
    check(knob.blocks.get(1).equals(stairs("east")), "R-KIT-28: a part as written");

    Painter strut = new Painter();
    Brace.Parts parts = kit.brace(STRUT, strut);
    listed(strut.asked, List.of(STRUT, STRUT, STRUT, STRUT));
    check(parts.gentle().content().equals(gentle("east")), "R-KIT-29: gentle");
    check(parts.diagonal().content().equals(stairs("east")), "R-KIT-29: diagonal");
  }

  private static BlockState stairs(String facing) {
    return new BlockState("minecraft:oak_stairs", Map.of("facing", facing));
  }

  private static BlockState gentle(String facing) {
    return new BlockState("minecraft:oak_stairs", Map.of("facing", facing, "half", "top"));
  }

  private static void listed(List<Name> names, List<Name> expected) {
    check(names.size() == expected.size(), "R-KIT-27: how many");
    for (int i = 0; i < names.size(); i++) {
      check(names.get(i).equals(expected.get(i)), "R-KIT-27: in order");
    }
  }

  private static void check(boolean kept, String rule) {
    if (!kept) {
      throw new IllegalStateException(rule);
    }
  }
}
