package org.assemblyengine.engine.language;

import java.util.Optional;
import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.core.SourceChain;
import org.assemblyengine.engine.editor.MemberEdit;
import org.assemblyengine.engine.language.syntax.Syntax;

/// A block edit may replace a whole list. Check the written owner before looking up any value.
final class TemplateWrites {
  private TemplateWrites() {}

  /// Also stop a direct request at a nested block or a token inside a definition.
  static Optional<MemberEdit.Template> refusal(Parsed file, Place.Position start) {
    if (!file.source().path().equals(start.path())) return Optional.empty();
    for (var block : file.blocks()) {
      var header = block.declaration().map(Syntax.Declaration::keyword).orElse(block.type());
      if (before(start, Positions.at(file.source(), header.offset()))
          || !before(start, Positions.at(file.source(), block.end()))) continue;
      return refusal(file, block);
    }
    return Optional.empty();
  }

  private static boolean before(Place.Position left, Place.Position right) {
    return left.line() < right.line()
        || (left.line() == right.line() && left.column() < right.column());
  }

  /// A direct edit has only the source of the file it would change.
  static Optional<MemberEdit.Template> refusal(Parsed file, Syntax.Block block) {
    if (!TemplateExpansion.needed(block)) return Optional.empty();
    var written = firstCall(block);
    var start = Positions.at(file.source(), written.name().offset());
    String owner = written.type().text() + " " + written.name().text();
    String detail = written.call().map(call -> " uses template " + call.name().text()).orElse("");
    return Optional.of(
        new MemberEdit.Template(
            "cannot edit template source in " + owner + " at " + location(start) + detail));
  }

  /// An ordinary owner can contain a protected row several levels down.
  private static Syntax.Block firstCall(Syntax.Block block) {
    if (block.call().isPresent() || block.declaration().isPresent()) return block;
    for (var entry : block.body().entries()) {
      if (entry instanceof Syntax.Block child && TemplateExpansion.needed(child)) {
        return firstCall(child);
      }
    }
    return block;
  }

  /// A generated path may share a definition token with another instance. Identify its own call.
  static String reason(String name, SourceChain chain) {
    var written = new StringBuilder("cannot edit ").append(name);
    for (var origin : chain.origins()) {
      written.append(", ").append(origin.label()).append(" at ");
      written.append(location(origin.range().start()));
    }
    return written.toString();
  }

  private static String location(Place.Position position) {
    return position.path() + ":" + position.line() + ":" + position.column();
  }
}
