package org.assemblyengine.engine.assetbuild;

/// What a source gave for one entry name. A first reading of the sources inflates every entry to
/// judge it and keeps none of its bytes; a second, once the archive is certain to be written, keeps
/// the bytes of the entries the archive holds.
sealed interface Held {
  /// An entry within the bound that the first reading inflated: how many bytes it holds.
  record Sized(int length) implements Held {}

  /// An entry within the bound whose bytes the second reading kept: where they lie in the scratch
  /// file, how many there are and their CRC-32.
  record Bytes(long offset, int length, int crc) implements Held {}

  /// An entry past the bound, whose bytes are never kept. `damaged` says that its data ended in a
  /// failure to inflate after the bound was passed, which counts only if a higher source replaces
  /// the entry: an entry the archive keeps is refused for its size alone.
  record TooLarge(boolean damaged) implements Held {}
}
