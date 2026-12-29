package org.assemblyengine.engine.plan.compose;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Finding.Propagation;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// What one extension element lowered to: the causes it was refused for, or the cells it sets.
///
/// It is apart from [org.assemblyengine.engine.plan.lower.Lowering], which calls the lowerers, so
/// that the cell planner names no class that loads or runs component code. The plan reader reaches
/// the cell planner through the plan files, and a check reads plans with the plan reader and never
/// loads extension code.
public sealed interface Lowered permits Lowered.Unresolved, Lowered.Composed {
  /// The element.
  Site.Extension element();

  /// The elements among those given that set cells, in the order given.
  public static List<Composed> composed(List<Lowered> lowered) {
    var composed = new ArrayList<Composed>();
    for (Lowered element : lowered) {
      if (element instanceof Composed set) {
        composed.add(set);
      }
    }

    return composed;
  }

  /// The element has a finding of `AE3003` for each of its causes, such as its lowerer throwing a
  /// `LoweringRefusal`, or a finding of `AE3510` for its cause `missing_setting`, so it sets no
  /// cell.
  ///
  /// @param element the element
  /// @param causes the causes, each once, never empty
  /// @param reason the message the lowerer refused the element with, empty when it gave none or the
  ///   lowerer did not refuse the element; for the cause `missing_setting` the setting and its
  ///   group, and for `unknown_read` what cannot be read, as the finding names them
  /// @param propagation what gave the element `dependency`: [Propagation#NONE] unless a failed
  ///   prerequisite did
  record Unresolved(
      Site.Extension element, SortedSet<Cause> causes, String reason, Propagation propagation)
      implements Lowered {
    /// Checks that there is a cause.
    ///
    /// @throws IllegalArgumentException when there is none
    public Unresolved {
      if (causes.isEmpty()) {
        throw new IllegalArgumentException(element.name() + " is unresolved for no cause");
      }
    }

    /// The element with the given causes and a reason of its own.
    public Unresolved(Site.Extension element, SortedSet<Cause> causes, String reason) {
      this(element, causes, reason, Propagation.NONE);
    }

    /// The element with the causes and no reason.
    public Unresolved(Site.Extension element, SortedSet<Cause> causes) {
      this(element, causes, "");
    }

    /// The element with one cause.
    public Unresolved(Site.Extension element, Cause cause) {
      this(element, new TreeSet<>(Set.of(cause)));
    }

    /// The element withheld because one of its lowering prerequisites failed, before the settling
    /// knows whether every failed prerequisite waits for a solve alone.
    public static Unresolved dependency(Site.Extension element) {
      return new Unresolved(
          element, new TreeSet<>(Set.of(Cause.DEPENDENCY)), "", Propagation.FAILED);
    }

    /// The element with a read that cannot be read, with what the finding says of it.
    public static Unresolved unknownRead(Site.Extension element, String unreadable) {
      return new Unresolved(element, new TreeSet<>(Set.of(Cause.UNKNOWN_READ)), unreadable);
    }

    /// The element its lowerer refused, with the message the refusal gave.
    public static Unresolved refused(Site.Extension element, String reason) {
      return new Unresolved(element, new TreeSet<>(Set.of(Cause.REFUSED)), reason);
    }

    /// The element whose lowerer read a required setting the site wrote no block for.
    ///
    /// @param named the setting and its group, written `<setting> in settings <group>`
    public static Unresolved missingSetting(Site.Extension element, String named) {
      return new Unresolved(element, new TreeSet<>(Set.of(Cause.MISSING_SETTING)), named);
    }
  }

  /// The box of a retained guarded solid, the block it fills with and the standing of its part.
  record Guard(Box box, String block, Standing standing) {}

  /// What the retained guarded fills found: uncaptured content, a known block they left as it
  /// stands, and their boxes. No position is kept, since a cell of a guard's box that the element's
  /// cells do not hold is one the guard skipped.
  record GuardedFill(boolean unknown, boolean skipped, List<Guard> guards) {
    /// No guarded fill found unknown content or a known block it could not replace.
    public static final GuardedFill NONE = new GuardedFill(false, false, List.of());

    /// Copies the list.
    public GuardedFill {
      guards = List.copyOf(guards);
    }
  }

  /// The spans and carriers among an element's forms, which set no cell and which the plan judges
  /// against the cells of every element, and the labels of the spans with a box that holds no cell
  /// the forms can set.
  ///
  /// @param columns whether the element returned columns of a block other than air under a role it
  ///   owns, which let it carry whatever cells they set
  /// @param guarded whether the element returned a guarded solid of a block other than air under a
  ///   role it owns, which lets it claim a shared stretch whatever stands in the solid's cells
  record Carrying(
      List<Form.Span> spans,
      List<Form.Carrier> carriers,
      boolean columns,
      boolean guarded,
      SortedSet<String> empty) {
    /// No span, no carrier, no columns and no guarded solid.
    public static final Carrying NONE =
        new Carrying(List.of(), List.of(), false, false, Collections.emptySortedSet());

    /// Copies the lists and the labels.
    public Carrying {
      spans = List.copyOf(spans);
      carriers = List.copyOf(carriers);
      empty = Collections.unmodifiableSortedSet(new TreeSet<>(empty));
    }

    /// The spans and carriers of the forms, in their order, with whether there are columns that let
    /// the element carry, whether there is a guarded solid and the labels of the empty spans.
    ///
    /// @param owned whether the element owns a role
    public static Carrying of(List<Form> forms, Predicate<Role> owned, SortedSet<String> empty) {
      var spans = new ArrayList<Form.Span>();
      var carriers = new ArrayList<Form.Carrier>();
      boolean columns = false;
      boolean guarded = false;
      for (Form form : forms) {
        if (form instanceof Form.Span span) {
          spans.add(span);
        } else if (form instanceof Form.Carrier carrier) {
          carriers.add(carrier);
        } else if (form instanceof Form.Columns filled) {
          columns |= builds(filled.part(), owned);
        } else if (form instanceof Form.GuardedSolid solid) {
          guarded |= builds(solid.part(), owned);
        }
      }

      return new Carrying(spans, carriers, columns, guarded, empty);
    }

    private static boolean builds(Part part, Predicate<Role> owned) {
      return owned.test(part.role()) && !part.content().block().equals("minecraft:air");
    }
  }

  /// The cells the element's forms set.
  ///
  /// @param element the element
  /// @param cells what the element sets each of its set cells inside the site's bounds to, from the
  ///   bottom up
  /// @param outside whether a set cell lies outside the site's bounds
  /// @param seams the seam cell of each section at each end of each of the element's sweeps, and of
  ///   each of its terminals that stands at a cell it sets, that lies inside the site's bounds,
  ///   from the bottom up
  /// @param seamOutside whether a seam cell lies outside the site's bounds
  /// @param guardedFill what the retained guarded fills found
  /// @param expectsNoCells whether the kind declares that the element sets no cells, so an empty
  ///   result gives no warning
  /// @param solved whether the element's kind has a member of solved data, so the element is solved
  ///   again from the world a build leaves
  /// @param carrying the spans and carriers of the element's forms
  record Composed(
      Site.Extension element,
      SortedMap<Position, SetCell> cells,
      boolean outside,
      SortedSet<Position> seams,
      boolean seamOutside,
      GuardedFill guardedFill,
      boolean expectsNoCells,
      boolean solved,
      Carrying carrying)
      implements Lowered {
    /// Whether the element is of the kind the component declared.
    public boolean isOfKind(String component, String kind) {
      return element.component().equals(component) && element.kind().equals(kind);
    }
  }

  /// How strongly an element holds a cell against the other elements that set it, lowest first.
  enum Standing {
    /// An `EARTH` part that is `YIELDING` and whose block is not air.
    YIELDING_EARTH,
    /// A clear, or an `EARTH` part whose block is air.
    AIR,
    /// An `EARTH` part that is `FIRM` and whose block is not air.
    FIRM_EARTH,
    /// A part whose role's class is `ENVELOPE`, whatever its block.
    ENVELOPE,
    /// A part whose role's class is `BODY`, `SURFACE`, `OVERLAY`, `EDGE` or `FIXTURE`, and the
    /// block of a `cells` element.
    STRUCTURE
  }

  /// The composed content of a set cell, its owner and its standing. The plan fills in the
  /// properties the part leaves to the block's default state from the registry dump.
  ///
  /// @param block the block of the composed content
  /// @param properties the value of each property the highest part sets, empty for a clear
  /// @param owner the element and role that own the cell, empty when no element does
  /// @param standing how strongly the element holds the cell against another element
  /// @param payload the payload text of the part that sets the cell, empty when it gives none; a
  ///   read of the cell by another element shows none
  record SetCell(
      String block,
      Map<String, String> properties,
      Optional<PlanCell.Owner> owner,
      Standing standing,
      Optional<String> payload) {
    /// Copies the properties in code point order of their names.
    public SetCell {
      var copy = new TreeMap<String, String>(CodePointOrder.INSTANCE);
      copy.putAll(properties);

      properties = Collections.unmodifiableSortedMap(copy);
    }
  }
}
