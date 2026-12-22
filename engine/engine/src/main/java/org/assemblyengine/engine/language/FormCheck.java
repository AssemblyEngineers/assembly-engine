package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.space.Boxes;
import org.assemblyengine.extension.api.space.Box;

/// The form stage as far as the language goes: every `cells` element's box and every view's box
/// lies inside the site's bounds, and two protections share a cell only when both have `allows`. It
/// checks no member of an extension element. It runs only on a site that bound without a finding,
/// so every box it reads is one binding accepted.
final class FormCheck {
  /// The `box` member of a protection block, where its name is, and whether it has `allows`.
  private record Guarded(Box box, Place place, boolean allows) {
    /// Only the protections without `allows` are published as one list of disjoint boxes, so two
    /// that both have it may share cells.
    private boolean clashesWith(Guarded other) {
      return !(allows && other.allows) && Boxes.overlaps(box, other.box);
    }
  }

  private FormCheck() {}

  /// Checks the boxes of a bound site's design files against its bounds, and its protections
  /// against each other.
  static List<Finding> check(BoundSite site) {
    var findings = new ArrayList<Finding>();
    var protections = new ArrayList<Guarded>();

    for (BoundFile file : site.files()) {
      for (BoundFile.Classified classified : file.blocks()) {
        if (!(classified instanceof BoundFile.Classified.Kernel kernel)
            || (kernel.kind() != BuiltIn.PROTECTION
                && kernel.kind() != BuiltIn.CELLS
                && kernel.kind() != BuiltIn.VIEW)) {
          // An extension element's members are its kind's to read.
          continue;
        }
        BoundFile.Accepted member = kernel.members().get(Language.BOX);
        if (kernel.kind() == BuiltIn.PROTECTION) {
          // A protection writes no cell, so the bounds do not limit it.
          boolean allows = kernel.members().has(Language.ALLOWS);
          protections.add(new Guarded(member.box(), member.name(), allows));
        } else if (!Boxes.contains(site.bounds(), member.box())) {
          // A view writes no cell either, but its box frames the scene `ae render` reads, which
          // the bounds keep no larger than a plan's own.
          Code code =
              kernel.kind() == BuiltIn.VIEW ? Code.VIEW_OUTSIDE_BOUNDS : Code.OUTSIDE_BOUNDS;
          findings.add(new Finding.Plain(code, Cause.OUTSIDE_BOUNDS, member.name()));
        }
      }
    }

    for (int i = 0; i < protections.size(); i++) {
      Guarded protection = protections.get(i);
      boolean shares = false;
      for (int j = 0; j < protections.size() && !shares; j++) {
        shares = j != i && protection.clashesWith(protections.get(j));
      }
      if (shares) {
        findings.add(
            new Finding.Plain(Code.OVERLAPPING_PROTECTIONS, Cause.OVERLAP, protection.place()));
      }
    }

    return List.copyOf(findings);
  }
}
