package org.assemblyengine.engine.plan;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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
import org.assemblyengine.engine.language.FieldNames;
import org.assemblyengine.engine.language.Formatter;
import org.assemblyengine.engine.language.Site;
import org.assemblyengine.engine.language.SiteCheck;
import org.assemblyengine.engine.language.SiteDirectory;
import org.assemblyengine.engine.layout.WorldView;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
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

  /// Only successfully read effective kits supply names, each category in its own scope.
  static FieldNames names(Collection<Kit> kits) {
    var names = new FieldNames();
    for (Kit kit : kits) {
      kit.roles().forEach(role -> names.define("role", role.name()));
      kit.braces().forEach(brace -> names.define("brace", brace.name()));
      kit.sections().forEach(section -> names.define("section", section.name()));
      kit.parts().forEach(part -> names.define("part", part.name()));
    }
    return names;
  }

  /// Reads each kit that a raw data member of a bound element names, once. A site that binding
  /// refused has its own findings alone, and a kit that no member names is not read.
  ///
  /// @param captured the data bytes the compile captured, by path relative to the site; a plan
  ///   captures only solved files, so it reads each kit here
  /// @param registry the dump the site is compiled with, or null for a compile with none
  /// @param families what the site's block packs declare, which say how a kit's blocks follow their
  ///   neighbors
  static Read read(
      Path site,
      SiteCheck.Inspection inspection,
      Map<String, byte[]> captured,
      @Nullable Registry registry,
      FamilyDeclarations families)
      throws EngineIoException {
    return read(site, inspection, captured, registry, families, null);
  }

  /// Keep kit keys local for lowering while reading and reporting the visible path.
  static Read read(
      Path site,
      SiteCheck.Inspection inspection,
      Map<String, byte[]> captured,
      @Nullable Registry registry,
      FamilyDeclarations families,
      @Nullable WorldView layout)
      throws EngineIoException {
    if (inspection.boundSite().isEmpty()) return new Read(inspection, captured, Map.of());

    var data = new LinkedHashMap<>(captured);
    var kits = new LinkedHashMap<String, Kit>();
    var findings = new ArrayList<Finding>();
    for (var kit : named(inspection, layout).entrySet()) {
      String path = kit.getKey();
      String visible = layout == null ? path : SiteDirectory.dataPath(layout, path);
      byte[] bytes = data.get(path);
      if (bytes == null) {
        bytes = SiteDirectory.read(site, visible);
        data.put(path, bytes);
      }
      switch (KitReader.read(visible, bytes, registry, families)) {
        case Outcome.Done<Kit> done -> kits.put(path, done.value());
        case Outcome.Refused<Kit> refused -> {
          findings.addAll(refused.findings());
          for (Naming naming : kit.getValue()) {
            findings.add(
                new Finding.Named(
                    naming.code(), Cause.UNREADABLE_KIT, naming.place(), naming.written()));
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

  /// What names a kit: a member's string, placed at the string and naming the path as written, or
  /// an element that uses it by default, placed at its name and naming the default as declared.
  private record Naming(Code code, Place.Position place, String written) {}

  /// What names each kit, by the kit's path relative to the site in code point order. An element
  /// whose members share a default names its kit once.
  private static Map<String, Set<Naming>> named(
      SiteCheck.Inspection inspection, @Nullable WorldView layout) {
    var members = new LinkedHashMap<String, Map<String, EditorResult.Value>>();
    for (SiteCheck.BoundElement element : inspection.elements().orElseThrow()) {
      members.put(element.name(), element.members());
    }

    var named = new TreeMap<String, Set<Naming>>(CodePointOrder.INSTANCE);
    for (Site.Extension extension : inspection.boundSite().orElseThrow().extensions()) {
      String name = layout == null ? extension.name() : layout.scope().qualify(extension.name());
      var held = Objects.requireNonNull(members.get(name), "a bound element");
      for (var member : extension.effective().entrySet()) {
        if (!(member.getValue() instanceof Site.MemberValue.DataFileValue(String path))
            || !Formatter.isKit(path)) continue;
        // A solved member holds a path too, but no design writes it, so it has no value here.
        naming(extension, member.getKey(), held.get(member.getKey()))
            .ifPresent(
                naming -> named.computeIfAbsent(path, _ -> new LinkedHashSet<>()).add(naming));
      }
    }

    return named;
  }

  /// How one data file member of an element names its file, if a finding about the file can name
  /// the member.
  private static Optional<Naming> naming(
      Site.Extension extension, String member, EditorResult.@Nullable Value written) {
    Site.Default standing = extension.defaults().get(member);
    if (standing != null) {
      return Optional.of(new Naming(Code.MEMBER_DEFAULT, extension.place(), standing.declared()));
    }
    if (written == null) return Optional.empty();
    var named = (JsonString) written.value();
    return Optional.of(new Naming(Code.DATA_FILE, written.start(), named.value()));
  }
}
