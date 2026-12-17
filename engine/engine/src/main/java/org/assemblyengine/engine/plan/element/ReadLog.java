package org.assemblyengine.engine.plan.element;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.jspecify.annotations.Nullable;

/// What one lowerer read of its element, in the order it read: each facet it asked for, and the
/// first read it made through an element member the design left out or of a required setting the
/// site wrote no block for, which refuses the element.
///
/// The engine records the refusal when the call is made, before the call throws, so nothing the
/// lowerer does afterward changes it. The log is written by one lowerer, one call at a time.
public final class ReadLog {
  /// A facet read: the read, and the index of the name it went through.
  private record FacetRead(OfFacet read, int index) {}

  private final List<FacetRead> facets = new ArrayList<>();
  // How many facet reads came before the refusal, or -1 while there is none.
  private int refusedAfter = -1;
  // The setting and its group when the first refusal was the read of a required setting the site
  // wrote no block for, and null when it was a read through an element member.
  private @Nullable String setting;

  /// Notes that the lowerer asked for the facet at the index of an element member's names.
  void facet(OfFacet read, int index) {
    facets.add(new FacetRead(read, index));
  }

  /// Notes that the lowerer read through a member the design left out. The first refusal stands, so
  /// a later one changes nothing.
  void refuse() {
    if (refusedAfter < 0) {
      refusedAfter = facets.size();
    }
  }

  /// Notes that the lowerer read a required setting the site wrote no block for. It shares the
  /// first refusal with the reads through a member, so whichever came first stands.
  ///
  /// @param named the setting and its group, as the finding names them
  void refuseSetting(String named) {
    if (refusedAfter < 0) {
      refusedAfter = facets.size();
      setting = named;
    }
  }

  /// Whether the lowerer made a read that refuses its element.
  public boolean refused() {
    return refusedAfter >= 0;
  }

  /// The setting and its group that the first refusal was the read of, or nothing when the element
  /// was not refused or its first refusal was a read through an element member.
  public Optional<String> setting() {
    return Optional.ofNullable(setting);
  }

  /// Whether a facet read counts toward the element's causes: any of them while the element is not
  /// refused, and only those made before the refusal once it is.
  ///
  /// @param read the facet read
  /// @param index the index of the name it went through
  public boolean counts(OfFacet read, int index) {
    if (!refused()) {
      return true;
    }

    return facets.subList(0, refusedAfter).contains(new FacetRead(read, index));
  }
}
