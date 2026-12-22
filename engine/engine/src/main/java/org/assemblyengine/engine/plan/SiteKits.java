package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.JsonString;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.EngineIoException;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.editor.EditorResult;
import org.assemblyengine.engine.kit.Kit;
import org.assemblyengine.engine.kit.KitReader;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Reads the kits a bound site names, between binding and lowering, so that a broken kit is found
/// whether or not a component ever reads it.
///
/// Every compile for a plan or a solve takes this step, and takes it on the bytes the rest of the
/// compile uses.
final class SiteKits {
  private SiteKits() {}

  /// What the step gives.
  ///
  /// @param inspection the inspection it was given, or one refused by the findings of the kits and
  ///   of the members that name them, with the same bound site
  /// @param data the captured data with each kit that had to be read added, for the steps that
  ///   follow to use
  /// @param kits each kit that was read with no finding, by path relative to the site
  record Read(SiteCheck.Inspection inspection, Map<String, byte[]> data, Map<String, Kit> kits) {}

  /// Reads each kit that a raw data member of a bound element names, once. A site that binding
  /// refused has its own findings alone, and a kit that no member names is not read.
  ///
  /// @param captured the data bytes the compile captured, by path relative to the site; a plan
  ///   captures only solved files, so it reads each kit here
  /// @param registry the dump the site is compiled with, or null for a compile with none
  static Read read(
      Path site,
      SiteCheck.Inspection inspection,
      Map<String, byte[]> captured,
      @Nullable Registry registry)
      throws EngineIoException {
    if (inspection.boundSite().isEmpty()) return new Read(inspection, captured, Map.of());

    var data = new LinkedHashMap<>(captured);
    var kits = new LinkedHashMap<String, Kit>();
    var findings = new ArrayList<Finding>();
    for (var kit : named(inspection).entrySet()) {
      String path = kit.getKey();
      byte[] bytes = data.get(path);
      if (bytes == null) {
        bytes = SiteDirectory.read(site, path);
        data.put(path, bytes);
      }
      switch (KitReader.read(path, bytes, registry)) {
        case Outcome.Done<Kit> done -> kits.put(path, done.value());
        case Outcome.Refused<Kit> refused -> {
          findings.addAll(refused.findings());
          for (Naming naming : kit.getValue()) {
            findings.add(
                new Finding.Named(
                    Code.DATA_FILE, Cause.UNREADABLE_KIT, naming.place(), naming.written()));
          }
        }
      }
    }
    if (findings.isEmpty()) return new Read(inspection, data, kits);

    var refused =
        new SiteCheck.Inspection(
            SiteCheck.ordered(findings),
            inspection.boundSite(),
            inspection.elements(),
            inspection.settings(),
            inspection.uses());
    return new Read(refused, data, kits);
  }

  /// A member that names a kit: where its string is and the path as it is written.
  private record Naming(Place.Position place, String written) {}

  /// The members naming each kit, by the kit's path relative to the site in code point order.
  private static Map<String, List<Naming>> named(SiteCheck.Inspection inspection) {
    var members = new LinkedHashMap<String, Map<String, EditorResult.Value>>();
    for (SiteCheck.BoundElement element : inspection.elements().orElseThrow()) {
      members.put(element.name(), element.members());
    }

    var named = new TreeMap<String, List<Naming>>(CodePointOrder.INSTANCE);
    for (Site.Extension extension : inspection.boundSite().orElseThrow().extensions()) {
      var held = Objects.requireNonNull(members.get(extension.name()), "a bound element");
      for (var member : extension.members().entrySet()) {
        // A solved member holds a path too, but no design writes it, so it has no value here.
        EditorResult.Value written = held.get(member.getKey());
        if (written != null
            && member.getValue() instanceof Site.MemberValue.DataFileValue(String path)
            && Formatter.isKit(path)) {
          var naming = new Naming(written.start(), ((JsonString) written.value()).value());
          named.computeIfAbsent(path, _ -> new ArrayList<>()).add(naming);
        }
      }
    }

    return named;
  }
}
