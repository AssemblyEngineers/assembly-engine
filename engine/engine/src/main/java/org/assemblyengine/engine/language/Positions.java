package org.assemblyengine.engine.language;

import org.assemblyengine.engine.core.Place;
import org.assemblyengine.engine.language.syntax.SourceText;

/// Places in the text of a design, found from the offsets the syntax tree gives.
final class Positions {
  private Positions() {}

  /// The position of an offset in a file's text, which may be the end of the file.
  static Place.Position at(SourceText source, int offset) {
    SourceText.LineColumn found = source.lineColumn(offset);
    return new Place.Position(source.path(), found.line(), found.column());
  }
}
