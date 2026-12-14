package fixture.ordered;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// A component whose `ordered` lowerer keeps its working state in the ordered collections of the
/// allow-list. It queues the cells of its box from the far corner back, gives each the whole number
/// below its distance from the column at the origin, and keeps them in a `TreeMap` of positions, so
/// the forms come out in the map's order and not in the order the cells went in.
public final class Entry implements Component {
  @Override
  public void register(Registry registry) {
    Role body =
        registry.role(new RoleDeclaration(new Name("body"), SpatialClass.BODY, Scope.UNSCOPED));
    Name at = new Name("at");
    registry.elementKind(
        new ElementKind(
            new Name("ordered"),
            List.of(new Member(at, Member.Type.BOX)),
            List.of(),
            List.of(),
            new Ordered(body, at)));
  }

  private static final class Ordered implements Lowerer {
    private final Role body;
    private final Name at;

    Ordered(Role body, Name at) {
      this.body = body;
      this.at = at;
    }

    @Override
    public List<Form> lower(Element element) {
      Box box = element.box(at);
      ArrayDeque<Position> pending = new ArrayDeque<>();
      for (long y = box.max().y(); y >= box.min().y(); y--) {
        for (long z = box.max().z(); z >= box.min().z(); z--) {
          for (long x = box.max().x(); x >= box.min().x(); x--) {
            pending.addLast(new Position(x, y, z));
          }
        }
      }

      TreeMap<Position, Long> distances = new TreeMap<>();
      while (!pending.isEmpty()) {
        Position cell = pending.pollFirst();
        long squared = cell.x() * cell.x() + cell.z() * cell.z();
        distances.put(cell, (long) StrictMath.floor(StrictMath.sqrt((double) squared)));
      }

      ArrayList<Form> forms = new ArrayList<>();
      for (Map.Entry<Position, Long> entry : distances.entrySet()) {
        Position cell = entry.getKey();
        long distance = entry.getValue();
        String block = distance % 2 == 0 ? "minecraft:stone" : "minecraft:dirt";
        forms.add(
            new Form.Solid(
                new Box(cell, cell),
                Part.of(body, "ring" + distance, new BlockState(block, Map.of()))));
      }

      return forms;
    }
  }

  // The members of the allow-list that the lowerer above does not call. The load never calls it.
  static long rest(
      List<Long> numbers,
      ArrayList<Long> kept,
      ArrayDeque<Long> work,
      TreeMap<String, Long> named) {
    numbers.add(1L);
    kept.add(numbers.get(0));
    long total = kept.get(0) + kept.size();

    work.addFirst(2L);
    work.pollLast();
    total = total + work.size();

    named.put("a", 3L);
    if (named.containsKey("a") && named.size() > 0) {
      total = total + named.get("a");
    }

    for (Long number : numbers) {
      total = total + number;
    }
    for (Long number : kept) {
      total = total + number;
    }
    for (Long number : work) {
      total = total + number;
    }
    for (Position cell : new TreeMap<Position, Long>().keySet()) {
      total = total + cell.x();
    }
    for (Long number : named.values()) {
      total = total + number;
    }

    Collection<Long> values = named.values();
    Set<String> keys = named.keySet();
    Iterator<Long> walk = values.iterator();
    Iterator<String> names = keys.iterator();
    while (walk.hasNext() && names.hasNext()) {
      String key = names.next();
      total = total + walk.next() + key.length();
      if (key.equals("a")) {
        total = total + 1;
      }
    }

    return total;
  }
}
