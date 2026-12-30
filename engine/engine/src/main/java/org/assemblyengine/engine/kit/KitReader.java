package org.assemblyengine.engine.kit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Outcome;
import org.assemblyengine.engine.language.Parsed;
import org.assemblyengine.engine.language.SourceReader;
import org.assemblyengine.engine.language.syntax.Syntax.Block;
import org.assemblyengine.engine.language.syntax.Syntax.IntegerValue;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.plan.core.FamilyDeclarations;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.sync.protocol.Registry;
import org.jspecify.annotations.Nullable;

/// Reads a kit file. A kit has the grammar of a design file, but its blocks are entries, which no
/// element kind declares and no lowerer sees, so this reader judges them by itself.
///
/// A value that reads as nothing has raised a finding, so a kit that is given holds every entry and
/// value of its file.
public final class KitReader {
  private static final List<String> BASIC_KEYS = List.of("version", "roles", "legend");
  static final List<String> KIT_KEYS = List.of("version", "roles", "legend", "surfaces");
  static final List<String> BRACE_KEYS = List.of("flat", "gentle", "diagonal", "steep");

  private KitReader() {}

  /// Gives the kit a file holds, or its findings by line, then column, then code, cause and name.
  /// The same bytes, registry and families give the same result. The families are always passed, so
  /// that a caller that judges a kit for a person cannot leave them out by accident.
  ///
  /// @param path where the file is, relative to the site, which its findings are placed in
  /// @param registry the dump its blocks are judged against; with none, no block is unlisted and no
  ///   state invalid
  /// @param families what the locked block packs declare, which finds each block whose sides or
  ///   shape follow its neighbors in a way that no family describes; with none, or with no
  ///   registry, no block is undescribed
  public static Outcome<Kit> read(
      String path,
      byte[] bytes,
      @Nullable Registry registry,
      @Nullable FamilyDeclarations families) {
    return switch (SourceReader.read(path, bytes)) {
      case Outcome.Refused<Parsed> refused -> refused.refusedAs();
      case Outcome.Done<Parsed> parsed -> judge(parsed.value(), registry, families);
    };
  }

  /// Whether a kit read with this registry and these families may hold a block state: whether a
  /// block string that writes it gets no finding. A state that no block string can write needs no
  /// check of its own, since a dump lists only ids and words of the forms a block string takes.
  public static boolean takes(BlockState state, Registry registry, FamilyDeclarations families) {
    return Judge.refusal(state, registry, families).isEmpty();
  }

  /// Judges every entry and value, and gives the kit only when nothing was found.
  static Outcome<Kit> judge(
      Parsed parsed, @Nullable Registry registry, @Nullable FamilyDeclarations families) {
    var judge = new Judge(parsed.source(), registry, families);
    Entries entries = Entries.of(parsed.blocks());

    // The rules of another version are not known, so such a file gets no other finding.
    entries.kits().stream().findFirst().ifPresent(kit -> otherVersions(judge, kit));
    if (!judge.clean()) return new Outcome.Refused<>(judge.findings());

    Declared declared = Declared.of(entries.kits(), entries.braces(), entries.parts());
    judgeEntries(judge, entries, declared);
    Optional<KitEntry> kit =
        entries.kits().stream().findFirst().map(entry -> kitEntry(judge, entry, declared));
    var braces = entries.braces().stream().flatMap(entry -> brace(judge, entry).stream()).toList();
    var sections =
        entries.sections().stream()
            .flatMap(entry -> SectionReader.read(judge, entry, declared).stream())
            .toList();
    var parts = PartReader.read(judge, entries.parts(), declared);
    if (!judge.clean()) return new Outcome.Refused<>(judge.findings());

    KitEntry entry = kit.orElseThrow();
    return new Outcome.Done<>(
        new Kit(
            entry.name(),
            entry.roles().orElseThrow(),
            entry.legend().orElseThrow(),
            braces,
            sections,
            parts,
            entry.surfaces()));
  }

  /// A finding for each version of the file's kit that is an integer other than the one read.
  private static void otherVersions(Judge judge, Block kit) {
    for (Member member : Judge.written(kit.body())) {
      if (member.name().text().equals("version")
          && member.value() instanceof IntegerValue version
          && !version.text().equals("1")
          && !version.text().equals("2")) {
        judge.fault(version.offset(), Code.KIT_ENTRY, Cause.UNSUPPORTED_VERSION, kit.name().text());
      }
    }
  }

  /// Judges which entries the file holds and what they are named.
  private static void judgeEntries(Judge judge, Entries entries, Declared declared) {
    if (entries.kits().isEmpty()) {
      judge.fault(0, Code.KIT_ENTRY, Cause.NO_KIT, "kit");
    }
    for (Block several : entries.kits().stream().skip(1).toList()) {
      judge.fault(several.type().offset(), Code.KIT_ENTRY, Cause.SEVERAL, several.name().text());
    }
    for (Block unknown : entries.unknown()) {
      judge.fault(
          unknown.type().offset(), Code.KIT_ENTRY, Cause.UNKNOWN_ENTRY, unknown.type().text());
    }
    // A legend can name a role or a brace, so a brace cannot have a role's name.
    repeatedNames(judge, entries.braces(), declared.roles().orElse(Set.of()));
    repeatedNames(judge, entries.sections(), Set.of());
    repeatedNames(judge, entries.parts(), Set.of());
  }

  /// A finding at the name of each entry of one type whose name another of them has, or is taken.
  private static void repeatedNames(Judge judge, List<Block> entries, Set<String> taken) {
    Map<String, Long> counts =
        entries.stream()
            .collect(
                Collectors.groupingBy(
                    entry -> entry.name().text(), LinkedHashMap::new, Collectors.counting()));
    for (Block entry : entries) {
      String name = entry.name().text();
      if (counts.getOrDefault(name, 0L) > 1 || taken.contains(name)) {
        judge.fault(entry.name().offset(), Code.KIT_ENTRY, Cause.DUPLICATE_NAME, name);
      }
    }
  }

  /// Judges the `kit` entry, keeping what its first `roles` and `legend` give.
  private static KitEntry kitEntry(Judge judge, Block block, Declared declared) {
    boolean extended =
        Judge.written(block.body()).stream()
            .filter(member -> member.name().text().equals("version"))
            .findFirst()
            .map(member ->
                member.value() instanceof IntegerValue version && version.text().equals("2"))
            .orElse(false);
    Judge.Keys keys =
        judge.keys(
            block.body(), extended ? KIT_KEYS : BASIC_KEYS, List.of(), block.type().offset());
    keys.of("version").forEach(judge::integer);
    var roles =
        Judge.first(
            keys.of("roles"), member -> judge.record(member).map(record -> roles(judge, record)));
    var legend =
        Judge.first(
            keys.of("legend"),
            member -> judge.record(member).map(record -> legend(judge, record, declared)));

    var surfaces =
        Judge.first(
            keys.of("surfaces"),
            member ->
                judge
                    .record(member)
                    .map(record ->
                        SurfaceReader.read(judge, record, declared, roles.orElse(List.of()))));
    return new KitEntry(block.name().text(), roles, legend, surfaces.orElse(List.of()));
  }

  /// The roles a `roles` record gives.
  private static List<Kit.Role> roles(Judge judge, RecordValue record) {
    return judge.members(record).stream()
        .flatMap(member ->
            judge.block(member).map(block -> new Kit.Role(member.name().text(), block)).stream())
        .toList();
  }

  /// The letters a `legend` record gives.
  private static List<Kit.Letter> legend(Judge judge, RecordValue record, Declared declared) {
    return judge.members(record).stream()
        .flatMap(member -> letter(judge, member, declared).stream())
        .toList();
  }

  /// A letter of the legend, whose word names a role or a brace.
  private static Optional<Kit.Letter> letter(Judge judge, Member member, Declared declared) {
    String letter = member.name().text();
    // A name starts with a letter, so one of a single character is a letter from `a` to `z`.
    if (letter.length() != 1) {
      judge.fault(member.name().offset(), Code.MEMBER, Cause.UNKNOWN, letter);
      return Optional.empty();
    }

    Optional<String> paint = judge.word(member);
    paint
        .filter(word -> !declared.mayBeRole(word) && !declared.braces().contains(word))
        .ifPresent(word ->
            judge.fault(member.value().offset(), Code.KIT_NAME, Cause.UNDECLARED_ROLE, word));

    return paint.map(word -> new Kit.Letter(letter, word));
  }

  /// A brace, which gives a block for each slope band.
  private static Optional<Kit.Brace> brace(Judge judge, Block block) {
    Judge.Keys keys = judge.keys(block.body(), BRACE_KEYS, List.of(), block.type().offset());
    var flat = Judge.first(keys.of("flat"), judge::block);
    var gentle = Judge.first(keys.of("gentle"), judge::block);
    var diagonal = Judge.first(keys.of("diagonal"), judge::block);
    var steep = Judge.first(keys.of("steep"), judge::block);

    String name = block.name().text();
    return flat.flatMap(level ->
        gentle.flatMap(slight ->
            diagonal.flatMap(
                half -> steep.map(sharp -> new Kit.Brace(name, level, slight, half, sharp)))));
  }

  /// What the `kit` entry gives, each list absent when its value was not a record.
  private record KitEntry(
      String name,
      Optional<List<Kit.Role>> roles,
      Optional<List<Kit.Letter>> legend,
      List<Kit.Surface> surfaces) {}

  /// The blocks of a kit file by the type of entry they are, each list in the order of the file.
  private record Entries(
      List<Block> kits,
      List<Block> braces,
      List<Block> sections,
      List<Block> parts,
      List<Block> unknown) {
    /// Sorts a file's blocks by their type.
    static Entries of(List<Block> blocks) {
      Set<String> known = Set.of("kit", "brace", "section", "part");
      return new Entries(
          typed(blocks, "kit"),
          typed(blocks, "brace"),
          typed(blocks, "section"),
          typed(blocks, "part"),
          blocks.stream().filter(block -> !known.contains(block.type().text())).toList());
    }

    private static List<Block> typed(List<Block> blocks, String type) {
      return blocks.stream().filter(block -> block.type().text().equals(type)).toList();
    }
  }
}
