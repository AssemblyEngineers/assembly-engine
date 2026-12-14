package org.assemblyengine.engine.registry.recordfields;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;

/// The one class of a component that `ComponentRegistryTest` packs into a jar, whose element kind
/// declares a records member with a required box and number and an optional number, choice, number
/// and element name. Its lowerer reads every field of each record as the design left it, and throws
/// an error when a read answers otherwise, so a lowerer that returns holds that each read gave what
/// the design wrote. The class bytes are read from the test classpath, so it uses only the
/// extension API.
public final class Entry implements Component, Lowerer {
  private static final Name ROWS = new Name("rows");
  private static final Name BOX = new Name("box");
  private static final Name STEP = new Name("step");
  private static final Name WIDTH = new Name("width");
  private static final Name SHAPE = new Name("shape");
  private static final Name SLOPE = new Name("slope");
  private static final Name FACE = new Name("face");

  @Override
  public void register(Registry registry) {
    registry.elementKind(
        new ElementKind(
            new Name("terrace"),
            List.of(
                Member.records(
                    ROWS,
                    Member.required(BOX, Member.Type.BOX),
                    Member.number(STEP),
                    Member.optional(Member.number(WIDTH)),
                    Member.optional(Member.choice(SHAPE, "contour", "axis")),
                    Member.optional(Member.number(SLOPE)),
                    Member.optional(Member.required(FACE, Member.Type.ELEMENT)))),
            List.of(),
            List.of(),
            this));
  }

  @Override
  public List<Form> lower(Element element) {
    for (int i = 0; i < element.count(ROWS); i++) {
      RecordValue row = element.record(ROWS, i);
      expect(row.number(STEP).numerator() == 4 && row.number(STEP).denominator() == 1, "step");
      if (row.has(SHAPE)) {
        full(row);
      } else {
        bare(row);
      }
    }
    return List.of();
  }

  /// A record that wrote every optional field.
  private static void full(RecordValue row) {
    expect(row.has(WIDTH) && row.has(SLOPE) && row.has(FACE), "present");
    expect(row.number(WIDTH).numerator() == 33 && row.number(WIDTH).denominator() == 2, "width");
    expect(row.number(SLOPE).numerator() == 1 && row.number(SLOPE).denominator() == 3, "slope");
    expect(row.choice(SHAPE) == 0, "shape");
    expect("west".equals(row.element(FACE).text()), "face");
  }

  /// A record that left every optional field out, so each read of one throws.
  private static void bare(RecordValue row) {
    expect(!row.has(WIDTH) && !row.has(SLOPE) && !row.has(FACE), "absent");
    try {
      row.number(SLOPE);
    } catch (IllegalStateException expected) {
      try {
        row.element(FACE);
      } catch (IllegalStateException alsoExpected) {
        return;
      }
    }
    throw new AssertionError("an absent field must throw");
  }

  private static void expect(boolean holds, String what) {
    if (!holds) {
      throw new AssertionError(what);
    }
  }
}
