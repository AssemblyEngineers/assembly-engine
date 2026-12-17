package org.assemblyengine.sync.core;

import java.lang.System.Logger.Level;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.assemblyengine.sync.protocol.ChunkPos;

/// The handoff of the items a transaction's writes made the game drop, from the moment its `done`
/// line is staged until the game has added all of them or the handoff stops short.
///
/// An item is given to the game at most once: a group is given once, and never again after the game
/// throws on it, after the handoff stops, or after a restart, which reads `done` and holds nothing.
/// So an item the game did not take is lost, and the handoff tells the operator, once, what is
/// known of every item: added, refused by the game, given to the game without the game confirming
/// either, or never given to it. An item whose outcome the game did not confirm is never counted as
/// added or as refused.
///
/// Before the handoff it logs how many items it holds, and after the last group that all were
/// added, so the log of a process that died between the two shows the loss it could not report.
///
/// The server thread moves it forward. A controlled stop may arrive on another thread, so each step
/// holds the lock, and a group the game is adding when the stop arrives counts as unconfirmed.
final class DropHandoff {
  // As many chunks as a failure lists places.
  private static final int MAX_CHUNKS = 64;

  /// Why a handoff stopped short.
  enum Reason {
    /// The game refused an item, which [org.assemblyengine.sync.core.game.HeldDropRefused] counts.
    GAME_REFUSED("the game refused one"),
    /// The game threw while adding a group and confirmed nothing of it.
    GAME_THREW("the game threw while adding them"),
    /// The mod broke an invariant and stopped the server.
    FAULT("the mod broke an invariant and stopped the server"),
    /// The server stopped under control.
    SERVER_STOPPED("the server stopped"),
    /// The server stopped under control while the game was adding a group, which it may yet add.
    SERVER_STOPPED_WHILE_ADDING("the server stopped while the game was adding them");

    private final String words;

    Reason(String words) {
      this.words = words;
    }
  }

  /// Where the handoff is. It moves forward only, and ends in `OVER`.
  private enum Stage {
    /// The transaction has not staged `done`, so it may still fail and owe no item.
    WRITING,
    /// `done` is staged and its line not yet seen durable.
    AWAITING_DONE,
    /// `done` is durable and no group is with the game.
    BETWEEN_GROUPS,
    /// A group is with the game.
    ADDING,
    /// Every item was added, the handoff stopped short and reported, or the transaction failed.
    OVER
  }

  private final System.Logger log;
  private final String key;
  private final String dimension;
  // The chunk of each held item, in the order the game drops them, from the staging of `done`.
  private List<ChunkPos> items = List.of();
  // How many items, from the first, the game confirmed it added.
  private int added;
  // How many items the group with the game holds, while the stage is `ADDING`.
  private int group;
  private Stage stage = Stage.WRITING;

  /// A handoff for the transaction of a key in a dimension, which has staged nothing yet.
  DropHandoff(System.Logger log, String key, String dimension) {
    this.log = log;
    this.key = key;
    this.dimension = dimension;
  }

  /// The transaction staged `done` while the game holds these items, one chunk per item in the
  /// order the game dropped them.
  synchronized void staged(List<ChunkPos> held) {
    require(Stage.WRITING);
    items = List.copyOf(held);
    stage = Stage.AWAITING_DONE;
    if (!items.isEmpty()) {
      log.log(
          Level.INFO,
          "Transaction "
              + key
              + " holds "
              + items.size()
              + " items its writes made the game drop in "
              + dimension
              + ", which it gives the game once its done line is durable.");
    }
  }

  /// The `done` line is durable, so the items are owed.
  synchronized void doneDurable() {
    if (stage == Stage.AWAITING_DONE) {
      stage = Stage.BETWEEN_GROUPS;
    }
  }

  /// The transaction failed: its cells are put back and no item is owed.
  synchronized void abandoned() {
    stage = Stage.OVER;
  }

  /// Takes the next group of `count` items to give the game, unless the handoff is over, in which
  /// case the group must not be given.
  synchronized boolean begin(int count) {
    if (stage == Stage.OVER) {
      return false;
    }
    require(Stage.BETWEEN_GROUPS);
    group = count;
    stage = Stage.ADDING;
    return true;
  }

  /// The game confirmed it added the group. After the last group, the log says all were added. A
  /// stop that came while the game was adding it already reported the group unconfirmed.
  synchronized void groupAdded() {
    if (stage != Stage.ADDING) {
      return;
    }
    added += group;
    stage = Stage.BETWEEN_GROUPS;
    if (added == items.size()) {
      stage = Stage.OVER;
      // A transaction that held nothing announced nothing, so it has nothing to close off.
      if (items.isEmpty()) {
        return;
      }
      log.log(
          Level.INFO,
          "Transaction "
              + key
              + " added all "
              + items.size()
              + " items its writes made the game drop.");
    }
  }

  /// The game refused an item of the group after adding the `confirmed` items before it, and was
  /// given none after it.
  synchronized void groupRefused(int confirmed) {
    if (stage != Stage.ADDING) {
      return;
    }
    if (confirmed >= group) {
      // A refusal of an item outside the group says nothing the core can trust.
      groupUnconfirmed();
      return;
    }
    report(Reason.GAME_REFUSED, new Shortfall(items.size(), added + confirmed, 1, 0));
  }

  /// The game threw while adding the group and confirmed nothing of it, unless a refusal already
  /// said what it added.
  synchronized void groupUnconfirmed() {
    if (stage != Stage.ADDING) {
      return;
    }
    report(Reason.GAME_THREW, new Shortfall(items.size(), added, 0, group));
  }

  /// The handoff stops short: nothing more is given to the game, and what is owed is reported. A
  /// handoff that owes nothing, or already reported, stays silent.
  synchronized void stopped(Reason reason) {
    switch (stage) {
      case WRITING, OVER -> stage = Stage.OVER;
      case AWAITING_DONE -> reportBeforeDone();
      case BETWEEN_GROUPS -> report(reason, new Shortfall(items.size(), added, 0, 0));
      case ADDING ->
          report(
              reason == Reason.SERVER_STOPPED ? Reason.SERVER_STOPPED_WHILE_ADDING : reason,
              new Shortfall(items.size(), added, 0, group));
    }
  }

  /// What became of each held item when a handoff that `done` made owed stopped short. In the order
  /// the game dropped them, the added items come first, then the refused one or the unconfirmed
  /// group, and the items never given to the game last, so they need no count of their own.
  private record Shortfall(int held, int added, int refused, int unconfirmed) {
    Shortfall {
      if (added < 0 || refused < 0 || unconfirmed < 0 || added + refused + unconfirmed > held) {
        throw new IllegalArgumentException("the items of a shortfall do not add up to the held");
      }
    }

    int neverGiven() {
      return held - added - refused - unconfirmed;
    }

    int missing() {
      return held - added;
    }
  }

  /// Ends the handoff and warns of every item not confirmed added, with the chunks they lie in.
  private void report(Reason reason, Shortfall shortfall) {
    stage = Stage.OVER;
    if (shortfall.missing() == 0) {
      return;
    }
    log.log(
        Level.WARNING,
        "Transaction "
            + key
            + " is done, but "
            + shortfall.missing()
            + " of the "
            + items.size()
            + " items its writes made the game drop in "
            + dimension
            + " are not known to be in the world, because "
            + reason.words
            + ": "
            + shortfall.added()
            + " added, "
            + shortfall.refused()
            + " refused by the game, "
            + shortfall.unconfirmed()
            + " given to the game without it confirming either, "
            + shortfall.neverGiven()
            + " never given to the game. They lie in chunks "
            + chunks(items.subList(shortfall.added(), items.size()))
            + ". The mod never gives them to the game again.");
  }

  /// Ends the handoff of a transaction whose `done` line was not seen durable, which owes its items
  /// only if the line turns out durable.
  private void reportBeforeDone() {
    stage = Stage.OVER;
    if (items.isEmpty()) {
      return;
    }
    log.log(
        Level.WARNING,
        "Transaction "
            + key
            + " held "
            + items.size()
            + " items its writes made the game drop in "
            + dimension
            + " when the server stopped before its done line was confirmed, and gave none of"
            + " them to the game. If the transaction reads done after the restart, they are"
            + " lost; if it reads failed, its cells were put back and no item is owed. They lie"
            + " in chunks "
            + chunks(items)
            + ".");
  }

  /// The distinct chunks, ascending by cz and then by cx, at most 64 and the count of the rest.
  private static String chunks(List<ChunkPos> of) {
    var distinct = new TreeSet<ChunkPos>(Chunks.BY_Z_THEN_X);
    distinct.addAll(of);
    var named = new ArrayList<String>();
    for (ChunkPos chunk : distinct) {
      if (named.size() == MAX_CHUNKS) {
        break;
      }
      named.add("(" + chunk.cx() + ", " + chunk.cz() + ")");
    }
    String listed = String.join(", ", named);
    int rest = distinct.size() - named.size();
    return rest == 0 ? listed : listed + " and " + rest + " more";
  }

  private void require(Stage expected) {
    if (stage != expected) {
      throw new IllegalStateException("the item handoff is " + stage + ", not " + expected);
    }
  }
}
