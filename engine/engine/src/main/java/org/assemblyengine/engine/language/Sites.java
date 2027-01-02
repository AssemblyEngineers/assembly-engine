package org.assemblyengine.engine.language;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import org.assemblyengine.canonical.json.CodePointOrder;
import org.assemblyengine.canonical.json.Fingerprint;
import org.assemblyengine.engine.core.EngineFault;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.BoundFile.Accepted;
import org.assemblyengine.engine.language.BoundFile.Members;
import org.assemblyengine.engine.language.syntax.Canonical;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.ListValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.Name;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.Value;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.world.Coordinates;

/// Assembles the bound values an editor can inspect even when form findings stop planning. Elements
/// and extensions are sorted by name and protections by position.
final class Sites {
  private Sites() {}

  /// The model of the files and member values that binding accepted.
  static Site of(BoundSite bound) {
    var elements = new ArrayList<Site.Element>();
    var extensions = new ArrayList<Site.Extension>();
    var protections = new ArrayList<Box>();
    var namedProtections = new TreeMap<String, Box>(CodePointOrder.INSTANCE);
    var allows = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    var roles = new TreeMap<String, Set<String>>(CodePointOrder.INSTANCE);
    var read = new ArrayList<Site.ModelFile>();
    var downgrades = new ArrayList<Site.Downgrade>();
    var views = new ArrayList<Site.View>();
    var settings = new TreeMap<String, Site.Settings>(CodePointOrder.INSTANCE);

    for (BoundFile file : bound.files()) {
      SourceText source = file.parsed().source();
      // The canonical form is the file with its layout fixed, so a layout-only change leaves the
      // model hash alone.
      byte[] canonical = Canonical.of(file.parsed().tree()).getBytes(StandardCharsets.UTF_8);
      read.add(new Site.ModelFile(source.path(), Fingerprint.of(canonical).text()));
      for (BoundFile.Classified classified : file.blocks()) {
        Block block = classified.block();
        String name = block.name().text();
        Place.Position place = Positions.at(source, block.name().offset());
        Members members = classified.members();

        // An extension block keeps its kind's members; a kernel block goes to the list of its type.
        switch (classified) {
          case BoundFile.Classified.Extension extension ->
              extensions.add(
                  extension(extension, place, bound.defaults().getOrDefault(name, Map.of())));
          case BoundFile.Classified.Settings held -> {
            var values = new TreeMap<String, Site.MemberValue>(CodePointOrder.INSTANCE);
            members.byName().forEach((member, accepted) -> values.put(member, accepted.value()));
            settings.put(name, new Site.Settings(held.group(), held.component(), values));
          }
          case BoundFile.Classified.Kernel kernel -> {
            switch (kernel.kind()) {
              case PROTECTION -> {
                Box box = protection(name, members, allows);
                protections.add(box);
                namedProtections.put(name, box);
              }

              case CELLS ->
                  elements.add(
                      new Site.Element(
                          name,
                          place,
                          members.get(Language.BOX).box(),
                          members.get(Language.BLOCK).resourceId(),
                          members.has(Language.ADOPT),
                          members.properties()));

              case OWNS -> roles.put(name, sorted(members.get(Language.ROLES).texts()));

              case DOWNGRADE -> downgrades.add(downgrade(name, members));

              case VIEW ->
                  views.add(
                      new Site.View(
                          name,
                          members.get(Language.LOOK).text(),
                          members.get(Language.BOX).box()));

              case SETTINGS ->
                  throw new EngineFault(
                      "settings-block-is-classified-apart", name + " is a kernel block");
            }
          }
        }
      }
    }

    elements.sort(Comparator.comparing(Site.Element::name, CodePointOrder.INSTANCE));
    extensions.sort(Comparator.comparing(Site.Extension::name, CodePointOrder.INSTANCE));
    // In a site that passes form checks the boxes without `allows` are disjoint, so their order is
    // total. Boxes that share a lowest corner keep the order of their files, which is stable.
    protections.sort(Comparator.comparing(Box::min, Coordinates.BOTTOM_UP));

    return new Site(
        bound.name(),
        bound.dimension(),
        bound.bounds(),
        elements,
        extensions,
        protections,
        read,
        roles,
        downgrades,
        views,
        settings,
        namedProtections,
        allows,
        bound.expansion());
  }

  /// The box of a `protection` block, keeping what its `allows` member holds when it has one. A
  /// block without the member has no entry, which is what makes its box one a server is told of.
  private static Box protection(String name, Members members, Map<String, Set<String>> allows) {
    if (members.has(Language.ALLOWS)) {
      allows.put(name, sorted(members.get(Language.ALLOWS).elements()));
    }

    return members.get(Language.BOX).box();
  }

  /// The downgrade a `downgrade` block makes, which is placed at its `code` value.
  private static Site.Downgrade downgrade(String element, Members members) {
    Accepted code = members.get(Language.CODE);
    return new Site.Downgrade(element, code.text(), members.get(Language.REASON).text(), code.at());
  }

  /// The roles or element names of a list in code point order.
  private static Set<String> sorted(List<String> names) {
    var sorted = new TreeSet<String>(CodePointOrder.INSTANCE);
    sorted.addAll(names);

    return sorted;
  }

  /// The extension element a block of an element kind makes, which exactly one used component
  /// registers.
  private static Site.Extension extension(
      BoundFile.Classified.Extension extension,
      Place.Position place,
      Map<String, Site.Default> defaults) {
    var values = new TreeMap<String, Site.MemberValue>(CodePointOrder.INSTANCE);
    extension.members().byName().forEach((name, member) -> values.put(name, member.value()));

    var elementDefaults = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    defaults.forEach((name, standing) -> {
      if (standing.value() instanceof Site.MemberValue.ElementValue(String element)) {
        elementDefaults.put(name, element);
      }
    });
    var texts =
        digestTexts(
            extension.block(),
            name -> values.get(name) instanceof Site.MemberValue.DataFileValue,
            elementDefaults);

    return new Site.Extension(
        extension.block().name().text(),
        place,
        extension.component(),
        extension.kind(),
        values,
        texts,
        defaults,
        extension.rowSources());
  }

  /// The member texts that the digest of an extension element covers. A data file is left out,
  /// since it records that digest, and a default element reads as if the block had written it.
  ///
  /// @param dataFile says whether a written member holds a data file
  /// @param elementDefaults the element that stands for each member that declares a default one,
  ///   which counts only while the block leaves the member out
  static Map<String, String> digestTexts(
      Block block, Predicate<String> dataFile, Map<String, String> elementDefaults) {
    var texts = new TreeMap<String, String>(CodePointOrder.INSTANCE);
    for (Member member : Shapes.members(block.body())) {
      String name = member.name().text();
      if (!dataFile.test(name)) {
        texts.put(
            name, Canonical.memberText(new Member(member.name(), digestValue(member.value()))));
      }
    }
    elementDefaults.forEach(
        (name, element) -> texts.putIfAbsent(name, Canonical.wordText(name, element)));
    return texts;
  }

  /// Only the solver's copy uses two corners. Preserve the written order and spelling of ordinary
  /// members, including existing min/max boxes. A row can itself have fields named at and size, so
  /// normalize its field values, never the row as a whole.
  private static Value digestValue(Value value) {
    if (value instanceof RecordValue box && SizedBox.used(box)) {
      var checked = SizedBox.read(box);
      if (checked.isEmpty()) return value;
      var bounds = checked.orElseThrow();
      return new RecordValue(
          box.offset(),
          List.of(
              new Member(new Name(0, "min"), Shapes.position(bounds.min())),
              new Member(new Name(0, "max"), Shapes.position(bounds.max()))));
    }
    if (value instanceof ListValue list
        && list.entries().stream().anyMatch(RecordValue.class::isInstance)) {
      return new ListValue(
          list.offset(),
          list.entries().stream()
              .map(entry -> entry instanceof RecordValue row ? digestRow(row) : entry)
              .toList());
    }
    return value;
  }

  /// Normalize each field separately and keep the row's written order.
  private static RecordValue digestRow(RecordValue row) {
    return new RecordValue(
        row.offset(),
        row.entries().stream()
            .map(entry ->
                entry instanceof Member field
                    ? new Member(field.name(), digestValue(field.value()))
                    : entry)
            .toList());
  }
}
