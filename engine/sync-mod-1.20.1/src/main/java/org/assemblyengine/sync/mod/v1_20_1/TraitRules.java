package org.assemblyengine.sync.mod.v1_20_1;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/// Turns what the game says of each state of a block into the rules of a registry dump trait: the
/// support, partner and sturdy traits each give a state a value, such as a direction, and share
/// these rules for naming the properties and ordering the rules.
final class TraitRules {
  private TraitRules() {}

  /// The rules of one trait of a block, empty when no state has a value. A rule names exactly the
  /// properties a change to which alone changes the value the trait gives a state, and the rules
  /// come in product order.
  static <T, R> List<R> of(
      Block block,
      Function<BlockState, Optional<T>> trait,
      BiFunction<T, Map<String, String>, R> rule) {
    List<BlockState> states = block.getStateDefinition().getPossibleStates();
    var named = new ArrayList<Property<?>>();
    for (Property<?> property : block.getStateDefinition().getProperties()) {
      if (changes(states, property, trait)) {
        named.add(property);
      }
    }
    // Product order takes the properties in code point order of name, and names are lowercase
    // ASCII, so the order of String's compareTo is that order.
    named.sort(Comparator.comparing(Property::getName));
    var rules = new ArrayList<R>();
    product(block.defaultBlockState(), named, 0, Map.of(), trait, rule, rules);
    return rules;
  }

  /// Whether two states of a block that differ in a property alone ever differ in the value a trait
  /// gives them. Cycling a property from each state reaches every such pair.
  private static <T> boolean changes(
      List<BlockState> states, Property<?> property, Function<BlockState, Optional<T>> trait) {
    for (BlockState state : states) {
      if (!trait.apply(state).equals(trait.apply(state.cycle(property)))) {
        return true;
      }
    }
    return false;
  }

  /// Adds a rule for each state the trait gives a value, setting the named properties from `next`
  /// on in turn, each through its values in the order the game declares them.
  private static <T, R> void product(
      BlockState state,
      List<Property<?>> named,
      int next,
      Map<String, String> when,
      Function<BlockState, Optional<T>> trait,
      BiFunction<T, Map<String, String>, R> rule,
      List<R> rules) {
    if (next == named.size()) {
      trait.apply(state).ifPresent(value -> rules.add(rule.apply(value, when)));
      return;
    }
    eachValue(state, named.get(next), named, next, when, trait, rule, rules);
  }

  /// Sets one named property to each of its values in turn and goes on to the next property.
  private static <P extends Comparable<P>, T, R> void eachValue(
      BlockState state,
      Property<P> property,
      List<Property<?>> named,
      int next,
      Map<String, String> when,
      Function<BlockState, Optional<T>> trait,
      BiFunction<T, Map<String, String>, R> rule,
      List<R> rules) {
    for (P value : property.getPossibleValues()) {
      var more = new LinkedHashMap<String, String>(when);
      more.put(property.getName(), property.getName(value));
      product(state.setValue(property, value), named, next + 1, more, trait, rule, rules);
    }
  }
}
