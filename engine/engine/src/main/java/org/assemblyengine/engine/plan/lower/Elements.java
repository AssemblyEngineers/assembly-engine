package org.assemblyengine.engine.plan.lower;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.plan.compose.Lowered.SetCell;
import org.assemblyengine.engine.plan.element.ReadLog;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.read.Read.OfComposedFacet;
import org.assemblyengine.extension.api.read.Read.OfFacet;
import org.assemblyengine.extension.api.space.Position;

/// The extension elements of a site and what the lowerers have given them and been given by them.
///
/// The collections are mutable: the lowering fills them one element at a time, and the settling
/// that follows reads them.
final class Elements {
  private final SortedMap<String, Bound> bound = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, Given> given = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, String> unknownRead = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, Cause> solvedData = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, Map<OfFacet, List<SortedMap<Position, SetCell>>>> facetsGiven =
      new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, Map<OfComposedFacet, List<SortedMap<Position, SetCell>>>>
      composedGiven = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, ReadLog> logs = new TreeMap<>(CodePointOrder.INSTANCE);
  private final SortedMap<String, Map<Position, Part>> partsGiven =
      new TreeMap<>(CodePointOrder.INSTANCE);

  private Elements() {}

  /// Every extension element and its kind's registration, by element name.
  SortedMap<String, Bound> bound() {
    return bound;
  }

  /// What each called lowerer gave, by element name.
  SortedMap<String, Given> given() {
    return given;
  }

  /// What cannot be read, by the name of each element with the cause `unknown_read`.
  SortedMap<String, String> unknownRead() {
    return unknownRead;
  }

  /// The elements whose solved data cannot be used, and why.
  SortedMap<String, Cause> solvedData() {
    return solvedData;
  }

  /// The facets each lowerer was given, one for each name of the read's member, by element name.
  SortedMap<String, Map<OfFacet, List<SortedMap<Position, SetCell>>>> facetsGiven() {
    return facetsGiven;
  }

  /// The composed facets each lowerer was given, one for each name of the read's member, by element
  /// name.
  SortedMap<String, Map<OfComposedFacet, List<SortedMap<Position, SetCell>>>> composedGiven() {
    return composedGiven;
  }

  /// What each called lowerer read of its element, by element name.
  SortedMap<String, ReadLog> logs() {
    return logs;
  }

  /// The parts each part lowerer gave, by element name.
  SortedMap<String, Map<Position, Part>> partsGiven() {
    return partsGiven;
  }

  /// What one element's lowerer gave: its forms, or none when it refused the element or its output
  /// broke the extension contract.
  ///
  /// @param failureCause a stale or absent solved payload the lowerer declared, or a breach of the
  ///   extension's output contract; either leaves the forms empty
  /// @param refusal the message the lowerer refused the element with, empty when it gave none
  /// @param setting the setting and its group that the lowerer's first read of a required setting
  ///   the site wrote no block for named, which leaves the forms empty whatever the lowerer did
  ///   after the read
  record Given(
      Site.Extension extension,
      Optional<List<Form>> forms,
      Optional<Cause> failureCause,
      String refusal,
      Optional<String> setting) {}

  /// Elements with nothing bound yet.
  static Elements empty() {
    return new Elements();
  }

  /// The extension element of the name, which is one of the site's.
  Bound bound(String name) {
    return Objects.requireNonNull(bound.get(name), "an element of the assembly is bound");
  }

  /// What the lowerer of the element of the name read, which is one whose lowerer was called.
  ReadLog log(String name) {
    return Objects.requireNonNull(logs.get(name), "a called lowerer has a log of its reads");
  }

  /// What the lowerer gave the element of the name, which is one of the site's.
  Given given(String name) {
    return Objects.requireNonNull(given.get(name), "a scheduled element was lowered");
  }

  /// The extension elements an element's resolution takes positions from: each that a named anchor
  /// of its forms names, and a part element's host, whether or not its lowerer gave forms.
  SortedSet<String> named(String name, List<Form> forms) {
    var names = new TreeSet<String>(CodePointOrder.INSTANCE);
    forms.forEach(form -> namedIn(form, names));

    bound(name).host().ifPresent(names::add);

    names.retainAll(bound.keySet());
    return names;
  }

  /// Adds the element of each named anchor of the form.
  private static void namedIn(Form form, Set<String> names) {
    switch (form) {
      case Form.Mark mark -> namedIn(mark.at(), names);
      case Form.Stamp stamp -> namedIn(stamp.origin(), names);
      case Form.Sweep sweep -> sweep.path().forEach(anchor -> namedIn(anchor, names));
      case Form.Solid _,
          Form.GuardedSolid _,
          Form.Clear _,
          Form.Cells _,
          Form.Columns _,
          Form.Removal _,
          Form.Terminal _,
          Form.Feature _,
          Form.Span _,
          Form.Carrier _ -> {}
    }
  }

  /// Adds the element of the anchor, or of the anchor a ground read starts at, when it names one.
  private static void namedIn(Anchor anchor, Set<String> names) {
    switch (anchor) {
      case Anchor.At _ -> {}
      case Anchor.Named named -> names.add(named.element().text());
      case Anchor.GroundBelow below -> namedIn(below.from(), names);
    }
  }
}
