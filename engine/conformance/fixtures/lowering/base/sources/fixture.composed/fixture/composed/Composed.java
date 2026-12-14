package fixture.composed;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Facet;
import org.assemblyengine.extension.api.read.Read;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// The component of the composed facet cases. Its kinds and roles are those of `kinds.txt` and
/// `roles.txt`, and what each lowerer gives is what the cases' `lowered.txt` lists. The jar also
/// holds a `families.json`, which declares the merge of the fence. The class `Echo` probes the
/// rules of the composed facet that its own calls can see, and a broken rule throws an
/// `IllegalStateException`, which ends the plan, so a case that expects a plan fails in the
/// conformance test. It names only what the allow-list gives, so its lowerers are classes rather
/// than lambdas.
public final class Composed implements Component {
  private static final Class<?> NPE = NullPointerException.class;
  private static final Class<?> IAE = IllegalArgumentException.class;
  private static final Class<?> ISE = IllegalStateException.class;
  private static final RoleName SHELL = new RoleName("composed:shell");
  private static final RoleName OVERLAY = new RoleName("composed:overlay");
  private static final Name AT = new Name("at");
  private static final Name BLOCK = new Name("block");
  private static final Name ROLE = new Name("role");
  private static final Name SETS = new Name("sets");
  private static final Name ON = new Name("on");

  @Override
  public void register(Registry registry) {
    Role body = role(registry, "body", SpatialClass.BODY);
    Role shell = role(registry, "shell", SpatialClass.ENVELOPE);
    Role overlay = role(registry, "overlay", SpatialClass.OVERLAY);
    registry.elementKind(
        new ElementKind(
            new Name("slab"),
            List.of(
                new Member(AT, Member.Type.BOX),
                new Member(BLOCK, Member.Type.RESOURCE_ID),
                new Member(ROLE, Member.Type.INTEGER),
                new Member(SETS, Member.Type.INTEGER)),
            List.of(),
            List.of(),
            new Slab(body, shell, overlay)));
    registry.elementKind(
        new ElementKind(
            new Name("echo"),
            List.of(new Member(AT, Member.Type.BOX), new Member(ON, Member.Type.ELEMENT)),
            List.of(),
            List.of(new Read.OfComposedFacet(ON, SHELL), new Read.OfComposedFacet(ON, OVERLAY)),
            new Echo(body, overlay)));
  }

  private static Role role(Registry registry, String name, SpatialClass spatialClass) {
    return registry.role(new RoleDeclaration(new Name(name), spatialClass, Scope.UNSCOPED));
  }

  /// The lowerer of `slab`: one solid of the block, tagged `slab`, over its `at` box, under
  /// `composed:body` for a `role` of 0, `composed:shell` for 1 and `composed:overlay` for 2, and a
  /// refusal for any other. The bits of `sets` give the block's state: 1 sets `north` to `true`, 2
  /// `east`, 4 `south` and 8 `west`, and a property whose bit is clear is left to the block's
  /// default.
  private static final class Slab implements Lowerer {
    private static final String[] NAMES = {"north", "east", "south", "west"};

    private final Role body;
    private final Role shell;
    private final Role overlay;

    Slab(Role body, Role shell, Role overlay) {
      this.body = body;
      this.shell = shell;
      this.overlay = overlay;
    }

    // The allow-list gives `Map.entry` and `Map.ofEntries` and no map that is built by putting, so
    // the entries are counted and then put in an array.
    @Override
    @SuppressWarnings("unchecked")
    public List<Form> lower(Element element) throws LoweringRefusal {
      long role = element.integer(ROLE);
      if (role < 0 || role > 2) {
        throw new LoweringRefusal();
      }
      long sets = element.integer(SETS);
      int count = 0;
      for (int bit = 0; bit < NAMES.length; bit++) {
        if ((sets & (1L << bit)) != 0) {
          count++;
        }
      }
      Map.Entry<String, String>[] entries = (Map.Entry<String, String>[]) new Map.Entry[count];
      int next = 0;
      for (int bit = 0; bit < NAMES.length; bit++) {
        if ((sets & (1L << bit)) != 0) {
          entries[next] = Map.entry(NAMES[bit], "true");
          next++;
        }
      }
      Role chosen = role == 0 ? body : role == 1 ? shell : overlay;
      BlockState content = new BlockState(element.resourceId(BLOCK), Map.ofEntries(entries));
      return List.of(new Form.Solid(element.box(AT), Part.of(chosen, "slab", content)));
    }
  }

  /// The lowerer of `echo`, which reads the composed facets of `composed:shell` and
  /// `composed:overlay` of the element `on` names. For each cell of its `at` box that the shell
  /// facet holds it gives one solid of the cell above, tagged `echo`, under `composed:body` with
  /// the facet's content, and for each the overlay facet holds the same under `composed:overlay`.
  /// When neither facet holds any cell it gives one solid of bedrock tagged `empty`, under
  /// `composed:body`, in the cell above the top corner of `at`.
  private static final class Echo implements Lowerer {
    private final Role body;
    private final Role overlay;

    Echo(Role body, Role overlay) {
      this.body = body;
      this.overlay = overlay;
    }

    @Override
    public List<Form> lower(Element element) {
      probe(element);
      Facet shell = element.composedFacet(ON, SHELL);
      Facet lace = element.composedFacet(ON, OVERLAY);
      Box at = element.box(AT);
      Position min = at.min();
      Position max = at.max();
      if (shell.isEmpty() && lace.isEmpty()) {
        return List.of(
            new Form.Solid(
                new Box(
                    new Position(max.x(), max.y() + 1, max.z()),
                    new Position(max.x(), max.y() + 1, max.z())),
                Part.of(body, "empty", new BlockState("minecraft:bedrock", Map.of()))));
      }
      int count = 0;
      for (long y = min.y(); y <= max.y(); y++) {
        for (long z = min.z(); z <= max.z(); z++) {
          for (long x = min.x(); x <= max.x(); x++) {
            Position cell = new Position(x, y, z);
            count += shell.sets(cell) ? 1 : 0;
            count += lace.sets(cell) ? 1 : 0;
          }
        }
      }
      Form[] forms = new Form[count];
      int next = 0;
      for (long y = min.y(); y <= max.y(); y++) {
        for (long z = min.z(); z <= max.z(); z++) {
          for (long x = min.x(); x <= max.x(); x++) {
            Position cell = new Position(x, y, z);
            Box above = new Box(new Position(x, y + 1, z), new Position(x, y + 1, z));
            if (shell.sets(cell)) {
              forms[next] = new Form.Solid(above, Part.of(body, "echo", shell.content(cell)));
              next++;
            }
            if (lace.sets(cell)) {
              forms[next] = new Form.Solid(above, Part.of(overlay, "echo", lace.content(cell)));
              next++;
            }
          }
        }
      }
      return List.of(forms);
    }

    // The calls whose results the composed facet fixes: `composedFacet` refuses a null and a read
    // the kind does not declare, and its facet is a `Facet` that is empty and not null when it
    // holds
    // no cell.
    private static void probe(Element element) {
      Throwable thrown = null;
      try {
        element.composedFacet(null, SHELL);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, NPE, "R-READ-32: a composed facet's member");
      thrown = null;
      try {
        element.composedFacet(ON, null);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, NPE, "R-READ-32: a composed facet's role");
      thrown = null;
      try {
        element.composedFacet(ON, new RoleName("composed:body"));
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, IAE, "R-READ-32: a role the kind does not read");
      thrown = null;
      try {
        element.composedFacet(AT, SHELL);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, IAE, "R-READ-32: a member the kind does not read through");
      thrown = null;
      try {
        element.facet(ON, SHELL);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, IAE, "R-READ-20: a role the kind reads only composed");

      Facet shell = element.composedFacet(ON, SHELL);
      check(shell != null, "R-READ-35: a composed facet that is null");
      Position nowhere = new Position(0, 1000, 0);
      check(!shell.sets(nowhere), "R-READ-21: a cell above the site is set");
      thrown = null;
      try {
        shell.content(nowhere);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, IAE, "R-READ-22: the content of a cell the facet does not hold");
      thrown = null;
      try {
        shell.sets(null);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, NPE, "R-READ-22: sets");
      thrown = null;
      try {
        shell.content(null);
      } catch (Exception t) {
        thrown = t;
      }
      expect(thrown, NPE, "R-READ-22: content");
      if (shell.isEmpty()) {
        thrown = null;
        try {
          shell.bounds();
        } catch (Exception t) {
          thrown = t;
        }
        expect(thrown, ISE, "R-READ-22: the bounds of an empty facet");
      } else {
        Box bounds = shell.bounds();
        check(
            shell.sets(bounds.min()) && shell.sets(bounds.max()),
            "R-READ-21: a corner of the bounds is not set");
      }
    }

    // That a call threw exactly a class, compared by its class literal.
    private static void expect(Throwable thrown, Class<?> type, String rule) {
      if (thrown == null) {
        throw new IllegalStateException(rule + ": threw nothing");
      }
      Object thrownClass = ((Object) thrown).getClass();
      check(thrownClass == type, rule + ": threw another class");
    }

    private static void check(boolean holds, String rule) {
      if (!holds) {
        throw new IllegalStateException(rule);
      }
    }
  }
}
