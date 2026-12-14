package org.assemblyengine.sync.mod.v1_20_1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.tags.TagManager;
import net.minecraft.util.RandomSource;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.WallSignBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.ticks.LevelTickAccess;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/// Pins the support and partner traits to the game itself, not to the block classes the traits
/// read: each state is asked through the game's own `canSurvive` which neighbors it needs, and
/// through its own `updateShape` which neighbor it is the other half of.
///
/// A state's partner is checked for every state, in a level that holds the game's own block and
/// fluid tags. A cell above or below holds the other half of a state's block when, with a ground of
/// stone, dirt, farmland or moss in every other cell, each ground and air there turn the state to
/// air, while some state of its own block there keeps it and is kept by it in turn. The state's
/// partner is that cell when it is the only one. So a vine below a vine, which the vine above keeps
/// but does not need, has no partner, and neither has a nether portal, which needs the portal above
/// and the one below. A block whose `updateShape` only schedules a tick, such as sugar cane, is not
/// turned to air by it and has no partner either.
///
/// A state's support is checked when the game keeps it with stone in each of its six neighbors. The
/// neighbors it needs are those other than its partner whose stone, turned into air, makes
/// `canSurvive` fail. A state that needs one neighbor alone is kept by that neighbor, unless some
/// other neighbor can keep it once that one is air, a vine above a vine or a flammable block beside
/// a fire; the state is then kept by more than one neighbor, as it is when it needs several, and
/// has no support. So the lower half of a door, which needs the block below it and its upper half,
/// its partner, is kept by the block below it. States the game does not keep among stone, such as
/// plants, crops and the upper half of a door, are not checked for support here.
class SupportTraitTest {
  private static final BlockPos AT = new BlockPos(0, 64, 0);
  private static final List<Direction> VERTICAL = List.of(Direction.DOWN, Direction.UP);
  // Read once the game is bootstrapped, since the block registry needs it.
  private static BlockState stone;
  private static BlockState air;
  private static List<BlockState> grounds;
  // The overworld's dimension, as the game's built-in data pack declares it.
  private static DimensionType overworld;

  @BeforeAll
  static void bootstrapTheGame() {
    GameBootstrap.run();
    bindTheGamesTags();
    stone = Blocks.STONE.defaultBlockState();
    air = Blocks.AIR.defaultBlockState();
    // Stone, and the grounds plants and crops grow on: farmland for crops, moss for a small
    // dripleaf out of water.
    grounds =
        List.of(
            stone,
            Blocks.DIRT.defaultBlockState(),
            Blocks.FARMLAND.defaultBlockState(),
            Blocks.MOSS_BLOCK.defaultBlockState());
    overworld =
        new DimensionType(
            OptionalLong.empty(),
            true,
            false,
            false,
            true,
            1.0,
            true,
            false,
            -64,
            384,
            384,
            BlockTags.INFINIBURN_OVERWORLD,
            BuiltinDimensionTypes.OVERWORLD_EFFECTS,
            0f,
            new DimensionType.MonsterSettings(false, true, UniformInt.of(0, 7), 0));
  }

  /// Binds the block and fluid tags of the game's built-in data pack, which a bootstrap alone
  /// leaves empty, so that a plant kept only on dirt or only in water is kept where the game keeps
  /// it.
  private static void bindTheGamesTags() {
    try (var resources =
        new MultiPackResourceManager(
            PackType.SERVER_DATA, List.of(new ServerPacksSource().getVanillaPack()))) {
      bindTags(BuiltInRegistries.BLOCK, resources);
      bindTags(BuiltInRegistries.FLUID, resources);
    }
  }

  private static <T> void bindTags(Registry<T> registry, ResourceManager resources) {
    var loader =
        new TagLoader<Holder<T>>(
            id -> registry.getHolder(ResourceKey.create(registry.key(), id)),
            TagManager.getTagDir(registry.key()));
    var tags = new HashMap<TagKey<T>, List<Holder<T>>>();
    loader
        .loadAndBuild(resources)
        .forEach(
            (id, holders) -> tags.put(TagKey.create(registry.key(), id), List.copyOf(holders)));
    registry.bindTags(tags);
  }

  @Test
  void everyStateTheGameKeepsAmongStoneHasTheSupportTheGameKeepsItBy() {
    var wrong = new ArrayList<String>();
    for (Block block : BuiltInRegistries.BLOCK) {
      List<BlockState> states = block.getStateDefinition().getPossibleStates();
      for (BlockState state : states) {
        if (!survives(state, Map.of())) {
          continue;
        }
        Optional<Direction> kept = keptBy(state, states);
        Optional<Direction> read = read(state);
        if (!kept.equals(read)) {
          wrong.add(state + " is kept by " + kept + ", but the trait gives " + read);
        }
      }
    }
    assertEquals(List.of(), wrong);
  }

  @Test
  void everyStateHasThePartnerTheGameTurnsItToAirWithout() {
    var wrong = new ArrayList<String>();
    for (Block block : BuiltInRegistries.BLOCK) {
      List<BlockState> states = block.getStateDefinition().getPossibleStates();
      for (BlockState state : states) {
        Set<Direction> partners = partners(state, states);
        Set<Direction> read = EnumSet.noneOf(Direction.class);
        SupportTrait.partnerOf(state)
            .ifPresent(direction -> read.add(Direction.valueOf(direction.name())));
        if (!partners.equals(read)) {
          wrong.add(state + " has the partners " + partners + ", but the trait gives " + read);
        }
      }
    }
    assertEquals(List.of(), wrong);
  }

  @Test
  void theGameKeepsAWallSignByTheWallBehindIt() {
    // Without this, a fake level in which nothing survives would let the support test pass empty.
    BlockState sign =
        Blocks.OAK_WALL_SIGN.defaultBlockState().setValue(WallSignBlock.FACING, Direction.NORTH);

    assertTrue(survives(sign, Map.of()));
    assertEquals(
        Optional.of(Direction.SOUTH),
        keptBy(sign, sign.getBlock().getStateDefinition().getPossibleStates()));
  }

  @Test
  void eachHalfOfADoorIsThePartnerOfTheOtherAndOnlyTheLowerHalfHasSupport() {
    // Without this, a fake level in which nothing is turned to air would let the partner test pass
    // empty.
    BlockState lower = Blocks.OAK_DOOR.defaultBlockState();
    BlockState upper = lower.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER);
    List<BlockState> states = lower.getBlock().getStateDefinition().getPossibleStates();

    assertEquals(Set.of(Direction.UP), partners(lower, states));
    assertEquals(Set.of(Direction.DOWN), partners(upper, states));
    assertTrue(survives(lower, Map.of()));
    assertEquals(Optional.of(Direction.DOWN), keptBy(lower, states));
    assertEquals(Optional.of(Direction.DOWN), read(lower));
    // The game keeps the upper half on its lower half, its partner, and on nothing else.
    assertTrue(survives(upper, Map.of(AT.below(), lower)));
    assertFalse(survives(upper, Map.of(AT.below(), stone)));
    assertEquals(Optional.empty(), read(upper));
  }

  @Test
  void eachHalfOfTallGrassIsThePartnerOfTheOtherAndOnlyTheLowerHalfHasSupport() {
    BlockState lower = Blocks.TALL_GRASS.defaultBlockState();
    BlockState upper = lower.setValue(DoublePlantBlock.HALF, DoubleBlockHalf.UPPER);
    List<BlockState> states = lower.getBlock().getStateDefinition().getPossibleStates();

    assertEquals(Set.of(Direction.UP), partners(lower, states));
    assertEquals(Set.of(Direction.DOWN), partners(upper, states));
    // The game keeps the lower half on dirt below it and not on stone.
    BlockState dirt = Blocks.DIRT.defaultBlockState();
    assertTrue(survives(lower, Map.of(AT.below(), dirt)));
    assertFalse(survives(lower, Map.of()));
    assertEquals(Optional.of(Direction.DOWN), read(lower));
    assertTrue(survives(upper, Map.of(AT.below(), lower)));
    assertFalse(survives(upper, Map.of(AT.below(), dirt)));
    assertEquals(Optional.empty(), read(upper));
  }

  /// The direction the support trait gives a state, as the game's type.
  private static Optional<Direction> read(BlockState state) {
    return SupportTrait.supportOf(state).map(direction -> Direction.valueOf(direction.name()));
  }

  /// The one neighbor other than its partner that the game keeps a state by, or empty when it keeps
  /// it by none or by more than one.
  private static Optional<Direction> keptBy(BlockState state, List<BlockState> states) {
    Set<Direction> partners = partners(state, states);
    Set<Direction> needed = EnumSet.noneOf(Direction.class);
    for (Direction direction : Direction.values()) {
      if (!partners.contains(direction) && !survives(state, Map.of(AT.relative(direction), air))) {
        needed.add(direction);
      }
    }
    if (needed.size() != 1) {
      return Optional.empty();
    }
    Direction only = needed.iterator().next();
    return keptWithout(state, only, states) ? Optional.empty() : Optional.of(only);
  }

  /// Whether some other neighbor keeps a state once the neighbor it needs is air: a state of its
  /// own block, which holds up a vine below it or carries scaffolding, or a flammable block, which
  /// keeps fire alight.
  private static boolean keptWithout(BlockState state, Direction needed, List<BlockState> states) {
    var candidates = new ArrayList<BlockState>(states);
    candidates.add(Blocks.OAK_PLANKS.defaultBlockState());
    for (Direction other : Direction.values()) {
      if (other == needed) {
        continue;
      }
      for (BlockState candidate : candidates) {
        if (survives(state, Map.of(AT.relative(needed), air, AT.relative(other), candidate))) {
          return true;
        }
      }
    }
    return false;
  }

  /// The partner the game's `updateShape` shows a state to have: the one cell above or below that
  /// holds the other half of its block, or none when no cell does or both do.
  private static Set<Direction> partners(BlockState state, List<BlockState> states) {
    Set<Direction> halves = EnumSet.noneOf(Direction.class);
    for (Direction direction : VERTICAL) {
      for (BlockState ground : grounds) {
        if (heldAsHalves(state, direction, ground, states)) {
          halves.add(direction);
        }
      }
    }
    return halves.size() == 1 ? halves : EnumSet.noneOf(Direction.class);
  }

  /// Whether the cell in a direction holds the other half of a state's block: with a ground in
  /// every other cell, each ground and air there turn the state to air, and some state of its own
  /// block there keeps it and is kept by it in turn, each ground and air in the state's place
  /// turning that one to air too.
  private static boolean heldAsHalves(
      BlockState state, Direction direction, BlockState ground, List<BlockState> states) {
    if (!turnedToAirByAnythingElse(state, direction, ground)) {
      return false;
    }
    Direction back = direction.getOpposite();
    for (BlockState other : states) {
      if (!reshaped(state, direction, other, ground).isAir()
          && !reshaped(other, back, state, ground).isAir()
          && turnedToAirByAnythingElse(other, back, ground)) {
        return true;
      }
    }
    return false;
  }

  /// Whether each ground and air in the cell in a direction turn a state to air.
  private static boolean turnedToAirByAnythingElse(
      BlockState state, Direction direction, BlockState ground) {
    var others = new ArrayList<BlockState>(grounds);
    others.add(air);
    for (BlockState other : others) {
      if (!reshaped(state, direction, other, ground).isAir()) {
        return false;
      }
    }
    return true;
  }

  /// What the game's `updateShape` turns a state at [AT] into when the cell in a direction holds a
  /// neighbor, with a ground in every other cell.
  private static BlockState reshaped(
      BlockState state, Direction direction, BlockState neighbor, BlockState ground) {
    BlockPos next = AT.relative(direction);
    return state.updateShape(
        direction, neighbor, level(state, Map.of(next, neighbor), ground), AT, next);
  }

  /// Whether the game keeps a state at [AT] with stone in every other cell but the ones given.
  private static boolean survives(BlockState state, Map<BlockPos, BlockState> around) {
    return state.canSurvive(level(state, around, stone), AT);
  }

  /// A level of one block, holding a state at [AT] and a ground everywhere else but the cells
  /// given, in full light. Only what `canSurvive` and `updateShape` read is answered, a scheduled
  /// tick is dropped, and the rest is the type's zero.
  private static LevelAccessor level(
      BlockState state, Map<BlockPos, BlockState> around, BlockState ground) {
    InvocationHandler handler =
        (proxy, method, arguments) -> {
          String name = method.getName();
          if (name.equals("getBlockState") || name.equals("getFluidState")) {
            BlockPos position = (BlockPos) arguments[0];
            BlockState at = position.equals(AT) ? state : around.getOrDefault(position, ground);
            return name.equals("getBlockState") ? at : at.getFluidState();
          }
          if (name.equals("scheduleTick")) {
            return null;
          }
          // An observer asks whether it has a tick waiting before it schedules one.
          if (name.equals("getBlockTicks") || name.equals("getFluidTicks")) {
            return nothingScheduled();
          }
          // A growing plant's body picks a random age when it turns back into a head.
          if (name.equals("getRandom")) {
            return RandomSource.create(0L);
          }
          if (name.equals("getRawBrightness") || name.equals("getMaxLocalRawBrightness")) {
            return 15;
          }
          if (name.equals("canSeeSky")) {
            return true;
          }
          // Lava reads the dimension to time its flow when a neighbor changes.
          if (name.equals("dimensionType")) {
            return overworld;
          }
          // The overworld's build height, so that AT is inside it.
          if (name.equals("getMinBuildHeight")) {
            return -64;
          }
          if (name.equals("getHeight")) {
            return 384;
          }
          if (method.isDefault()) {
            return InvocationHandler.invokeDefault(proxy, method, arguments);
          }
          Class<?> type = method.getReturnType();
          if (type == boolean.class) {
            return false;
          }
          if (type == int.class) {
            return 0;
          }
          if (type == float.class) {
            return 0f;
          }
          if (type == double.class) {
            return 0d;
          }
          if (type == long.class) {
            return 0L;
          }
          return null;
        };
    return (LevelAccessor)
        Proxy.newProxyInstance(
            LevelAccessor.class.getClassLoader(), new Class<?>[] {LevelAccessor.class}, handler);
  }

  /// The ticks of a level in which nothing is scheduled and a tick scheduled is dropped.
  private static LevelTickAccess<?> nothingScheduled() {
    InvocationHandler handler =
        (proxy, method, arguments) -> method.getReturnType() == boolean.class ? false : null;
    return (LevelTickAccess<?>)
        Proxy.newProxyInstance(
            LevelTickAccess.class.getClassLoader(),
            new Class<?>[] {LevelTickAccess.class},
            handler);
  }
}
