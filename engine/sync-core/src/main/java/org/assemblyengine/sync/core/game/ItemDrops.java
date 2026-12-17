package org.assemblyengine.sync.core.game;

/// Whether a cell write lets the game drop items, which the setting `transaction_item_drops`
/// decides for the writes of a transaction.
public enum ItemDrops {
  /// The game adds no item entity while it writes the cell: not for the block the write replaces,
  /// not for that block's contents and not for a block the game removes in turn.
  SUPPRESS,
  /// The game drops what it drops when the block is replaced and when it removes a block in turn,
  /// but the item entities are held instead of added: [GameAccess#releaseHeldDrops] adds them, and
  /// [GameAccess#discardHeldDrops] forgets them.
  HOLD
}
