package org.assemblyengine.engine.language;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.engine.core.Cause;
import org.assemblyengine.engine.core.Code;
import org.assemblyengine.engine.core.Finding;
import org.assemblyengine.engine.language.BuiltIn.Field;
import org.assemblyengine.engine.language.syntax.SourceText;
import org.assemblyengine.engine.language.syntax.Syntax.Member;
import org.assemblyengine.engine.language.syntax.Syntax.RecordValue;
import org.assemblyengine.engine.language.syntax.Syntax.WordValue;
import org.assemblyengine.extension.api.Member.LocalNames;

/// Checks the names an element gives things of its own: each name is defined once in its scope, and
/// each reference names one that the same element defines there.
final class LocalNameChecks {
  private LocalNameChecks() {}

  /// One value of a member or a field of type `NAME`.
  private record Written(LocalNames names, String word, int offset) {}

  /// A name in one scope of the element.
  private record Scoped(String scope, String word) {}

  /// The findings of one element's local names, for a block whose members bound without a finding,
  /// against the fields of its kind.
  static List<Finding> check(SourceText source, RecordValue block, List<Field> fields) {
    var written = new ArrayList<Written>();
    collect(block, fields, written);

    var definitions = new LinkedHashMap<Scoped, Integer>();
    for (Written value : written) {
      if (value.names().use() == LocalNames.Use.DEFINES) {
        definitions.merge(scoped(value), 1, Integer::sum);
      }
    }

    var findings = new ArrayList<Finding>();
    for (Written value : written) {
      refusal(value, definitions)
          .ifPresent(cause ->
              findings.add(
                  new Finding.Named(
                      Code.LOCAL_NAME, cause, Positions.at(source, value.offset()), value.word())));
    }
    return findings;
  }

  /// Why a value cannot stand, given how often its scope defines its name.
  private static Optional<Cause> refusal(Written value, Map<Scoped, Integer> definitions) {
    int count = definitions.getOrDefault(scoped(value), 0);
    return switch (value.names().use()) {
      case DEFINES -> Optional.of(Cause.DUPLICATE_NAME).filter(_ -> count > 1);
      case REFERS -> Optional.of(Cause.UNDEFINED_NAME).filter(_ -> count == 0);
      case OPEN -> Optional.empty();
    };
  }

  private static Scoped scoped(Written value) {
    return new Scoped(value.names().scope().text(), value.word());
  }

  /// Adds the values of type `NAME` of a block or a record, records included.
  private static void collect(RecordValue record, List<Field> fields, List<Written> written) {
    for (Member member : Shapes.members(record)) {
      for (Field field : fields) {
        if (!field.name().equals(member.name().text())) {
          continue;
        }
        if (field.names().isPresent() && member.value() instanceof WordValue word) {
          written.add(new Written(field.names().orElseThrow(), word.text(), word.offset()));
        }
        if (field.kind() == BuiltIn.Kind.RECORDS) {
          Shapes.records(member.value())
              .ifPresent(rows -> rows.forEach(row -> collect(row, field.fields(), written)));
        }
      }
    }
  }
}
