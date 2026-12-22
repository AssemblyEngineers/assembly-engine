package org.assemblyengine.engine.space;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.function.ToLongFunction;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The cells of a list, halved again and again into smaller boxes, so that a box finds the cells it
/// holds without looking at the others. A box can also take the cells it holds, and the tree then
/// says how many are taken and which are left. Many boxes over many cells cost far less this way
/// than each cell against each box.
///
/// Cells come back in the order of the list.
public final class CellTree {
  // Halving a range this short costs more than looking at each of its cells.
  private static final int LEAF = 8;

  private final List<Position> cells;
  // Indices into the cells, arranged so that each node holds one range of them.
  private final Integer[] order;
  // By index into the cells, and left unset under a node that a box took whole.
  private final boolean[] taken;
  private final @Nullable Node root;

  /// A range of the arranged indices with the smallest box around its cells.
  private static final class Node {
    private final Box bounds;
    private final int from;
    private final int to;
    private final int first;
    private final @Nullable Node low;
    private final @Nullable Node high;
    private int taken;

    /// A node of a range of the arranged indices, with its halves unless it is a leaf.
    Node(Box bounds, int from, int to, int first, @Nullable Node low, @Nullable Node high) {
      this.bounds = bounds;
      this.from = from;
      this.to = to;
      this.first = first;
      this.low = low;
      this.high = high;
    }

    boolean full() {
      return taken == to - from;
    }
  }

  /// A node or one cell waiting to be read, by the index of the first cell it can give.
  private record Waiting(int first, @Nullable Node node, boolean whole) {}

  /// A tree of the cells, none of them taken.
  ///
  /// @param cells distinct cells, in the order answers give them
  public CellTree(List<Position> cells) {
    this.cells = List.copyOf(cells);
    this.order = new Integer[cells.size()];
    this.taken = new boolean[cells.size()];
    Arrays.setAll(order, i -> i);
    this.root = cells.isEmpty() ? null : node(0, cells.size());
  }

  /// Builds the node of a range, halving a long one across the axis its cells spread furthest on.
  private Node node(int from, int to) {
    var held = new ArrayList<Position>(to - from);
    int first = Integer.MAX_VALUE;
    for (int i = from; i < to; i++) {
      held.add(cells.get(order[i]));
      first = Math.min(first, order[i]);
    }

    Box bounds = Boxes.around(held).orElseThrow();
    if (to - from <= LEAF) {
      return new Node(bounds, from, to, first, null, null);
    }

    ToLongFunction<Position> axis = widest(bounds);
    Arrays.sort(order, from, to, Comparator.comparingLong(i -> axis.applyAsLong(cells.get(i))));
    int half = (from + to) >>> 1;
    return new Node(bounds, from, to, first, node(from, half), node(half, to));
  }

  /// The coordinate the box spreads furthest on, x before z before y when two spread alike.
  private static ToLongFunction<Position> widest(Box bounds) {
    // A box can be wider than a signed long holds, so the widths are compared unsigned.
    long x = bounds.max().x() - bounds.min().x();
    long y = bounds.max().y() - bounds.min().y();
    long z = bounds.max().z() - bounds.min().z();
    if (Long.compareUnsigned(x, z) >= 0 && Long.compareUnsigned(x, y) >= 0) {
      return Position::x;
    }
    return Long.compareUnsigned(z, y) >= 0 ? Position::z : Position::y;
  }

  /// Whether the box holds a cell of the list, taken or not.
  public boolean any(Box box) {
    return root != null && any(root, box);
  }

  /// Looks no further into a node the box misses or holds whole.
  private boolean any(Node node, Box box) {
    if (!Boxes.overlaps(box, node.bounds)) {
      return false;
    }
    if (Boxes.contains(box, node.bounds)) {
      return true;
    }
    if (node.low == null || node.high == null) {
      for (int i = node.from; i < node.to; i++) {
        if (holds(box, cells.get(order[i]))) {
          return true;
        }
      }
      return false;
    }
    return any(node.low, box) || any(node.high, box);
  }

  /// Takes each cell the box holds.
  public void take(Box box) {
    if (root != null) {
      take(root, box);
    }
  }

  /// Takes the box's cells under the node and gives how many of the node's are then taken. A node
  /// taken whole is never entered again, so what lies under it may stay as it was.
  private int take(Node node, Box box) {
    if (node.full() || !Boxes.overlaps(box, node.bounds)) {
      return node.taken;
    }
    if (Boxes.contains(box, node.bounds)) {
      node.taken = node.to - node.from;
    } else if (node.low == null || node.high == null) {
      for (int i = node.from; i < node.to; i++) {
        int cell = order[i];
        if (!taken[cell] && holds(box, cells.get(cell))) {
          taken[cell] = true;
          node.taken++;
        }
      }
    } else {
      node.taken = take(node.low, box) + take(node.high, box);
    }
    return node.taken;
  }

  /// How many cells are taken.
  public int taken() {
    Node top = root;
    return top == null ? 0 : top.taken;
  }

  /// The first cells of the list that are taken.
  ///
  /// @param limit how many to give at most
  public List<Position> firstTaken(int limit) {
    var found = new ArrayList<Position>();
    var waiting = new PriorityQueue<Waiting>(Comparator.comparingInt(Waiting::first));
    Node top = root;
    if (top != null && top.taken > 0) {
      waiting.add(new Waiting(top.first, top, false));
    }

    while (found.size() < limit && !waiting.isEmpty()) {
      Waiting next = waiting.remove();
      Node node = next.node();
      if (node == null) {
        found.add(cells.get(next.first()));
      } else {
        open(next, node, waiting);
      }
    }
    return found;
  }

  /// Queues what a node holds: the taken cells of a leaf, or the halves with a taken cell. All of
  /// what lies under a node taken whole is taken, whatever its own counts say.
  private void open(Waiting from, Node node, PriorityQueue<Waiting> waiting) {
    boolean whole = from.whole() || node.full();
    Node low = node.low;
    Node high = node.high;
    if (low == null || high == null) {
      for (int i = node.from; i < node.to; i++) {
        if (whole || taken[order[i]]) {
          waiting.add(new Waiting(order[i], null, true));
        }
      }
      return;
    }
    if (whole || low.taken > 0) {
      waiting.add(new Waiting(low.first, low, whole));
    }
    if (whole || high.taken > 0) {
      waiting.add(new Waiting(high.first, high, whole));
    }
  }

  /// The cells no box has taken.
  public List<Position> left() {
    var gone = new boolean[cells.size()];
    if (root != null) {
      mark(root, gone);
    }

    var left = new ArrayList<Position>();
    for (int i = 0; i < gone.length; i++) {
      if (!gone[i]) {
        left.add(cells.get(i));
      }
    }
    return left;
  }

  /// Marks each taken cell under the node.
  private void mark(Node node, boolean[] gone) {
    if (node.taken == 0) {
      return;
    }
    if (node.full() || node.low == null || node.high == null) {
      for (int i = node.from; i < node.to; i++) {
        gone[order[i]] = node.full() || taken[order[i]];
      }
      return;
    }
    mark(node.low, gone);
    mark(node.high, gone);
  }

  /// Gives back every cell taken.
  public void release() {
    if (root != null) {
      release(root);
    }
  }

  /// Enters only the nodes some box took from, which are the only ones with a cell to give back.
  private void release(Node node) {
    if (node.taken == 0) {
      return;
    }
    node.taken = 0;
    if (node.low == null || node.high == null) {
      for (int i = node.from; i < node.to; i++) {
        taken[order[i]] = false;
      }
      return;
    }
    release(node.low);
    release(node.high);
  }

  private static boolean holds(Box box, Position at) {
    return Boxes.contains(box, new Box(at, at));
  }
}
