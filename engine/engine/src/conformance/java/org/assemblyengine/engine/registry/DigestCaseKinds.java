package org.assemblyengine.engine.registry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.read.Read;

/// The `kinds.txt` of a case of the element digests fixtures: the element kinds the design is read
/// against, or the kinds a registration case registers.
public final class DigestCaseKinds {
  private DigestCaseKinds() {}

  /// A member as `member <name> <type> <presence>` writes it.
  ///
  /// @param name the member's name
  /// @param type the member's type, as the API names it
  /// @param optional whether the design may leave the member out
  public record Declared(String name, String type, boolean optional) {
    /// The member as the API declares it, with the fields of a records member.
    public Member member(List<Member> fields) {
      var name = new Name(this.name);
      Member member =
          type.equals("RECORDS")
              ? Member.records(name, fields.toArray(Member[]::new))
              : new Member(name, Member.Type.valueOf(type));
      return optional ? Member.optional(member) : member;
    }
  }

  /// An element kind of a case.
  ///
  /// @param name the kind's name
  /// @param kernel whether it is a kernel block type, which declares nothing
  /// @param part whether it is a part kind
  /// @param members its members, in the order written
  /// @param reads its reads, in the order written
  /// @param lowerers how its lowerer goes about the digest read through a member: `reads` or
  ///   `checks`, by the member's name
  public record Kind(
      String name,
      boolean kernel,
      boolean part,
      List<Declared> members,
      List<Read> reads,
      Map<String, String> lowerers) {}

  /// The kinds of a case, in the order `kinds.txt` writes them.
  public static List<Kind> parse(Path file) throws IOException {
    var kinds = new ArrayList<Kind>();
    for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
      List<String> fields = List.of(line.split(" "));
      // A line other than a kind belongs to the kind before it.
      switch (fields.getFirst()) {
        case "kind" ->
            kinds.add(
                new Kind(
                    fields.get(1),
                    false,
                    fields.size() > 2 && fields.get(2).equals("part"),
                    new ArrayList<>(),
                    new ArrayList<>(),
                    new LinkedHashMap<>()));
        case "kernel" ->
            kinds.add(
                new Kind(
                    fields.get(1),
                    true,
                    false,
                    new ArrayList<>(),
                    new ArrayList<>(),
                    new LinkedHashMap<>()));
        case "member" ->
            kinds
                .getLast()
                .members()
                .add(new Declared(fields.get(1), fields.get(2), fields.get(3).equals("optional")));
        case "read" -> kinds.getLast().reads().add(read(fields));
        case "lowerer" -> kinds.getLast().lowerers().put(fields.get(1), fields.get(2));
        default -> throw new IllegalArgumentException(file + " holds the line " + line);
      }
    }

    return kinds;
  }

  private static Read read(List<String> fields) {
    Name member = new Name(fields.get(1));
    return switch (fields.get(2)) {
      case "digest" -> new Read.OfDigest(member);
      case "feature" -> new Read.OfFeature(member, new Name(fields.get(3)));
      case "facet" -> new Read.OfFacet(member, new RoleName(fields.get(3)));
      default -> throw new IllegalArgumentException("no read of " + String.join(" ", fields));
    };
  }
}
