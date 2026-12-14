package org.assemblyengine.sync.mod.v1_20_1;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/// A level as the game holds it, but for one cell that holds another block state, with no block
/// entity, so the game's own rules can be asked about a write before it is made. Nothing is set, so
/// no neighbor is told and no chunk changes.
///
/// It reads a cell only in a chunk the game holds at full status, never through the level's own
/// `getBlockState`, which would load a chunk the game does not hold and could generate its terrain.
/// A rule that reads a cell outside the held chunks is a broken invariant: the executor holds the
/// chunks of both the block and the cell it is asked about, and a block's support lies next to it.
final class OneCellChanged implements LevelReader {
  private final ServerLevel level;
  private final BlockPos changed;
  private final BlockState state;

  /// The level with `changed` holding `state`.
  OneCellChanged(ServerLevel level, BlockPos changed, BlockState state) {
    this.level = level;
    this.changed = changed.immutable();
    this.state = state;
  }

  @Override
  public BlockState getBlockState(BlockPos at) {
    return at.equals(changed) ? state : held(at.getX() >> 4, at.getZ() >> 4).getBlockState(at);
  }

  @Override
  public FluidState getFluidState(BlockPos at) {
    return getBlockState(at).getFluidState();
  }

  // The game's own reader answers null for a cell with no block entity and for a chunk it does not
  // have when that is allowed, so these overrides do too.

  @Override
  public @Nullable BlockEntity getBlockEntity(BlockPos at) {
    return at.equals(changed) ? null : held(at.getX() >> 4, at.getZ() >> 4).getBlockEntity(at);
  }

  @Override
  public @Nullable ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean required) {
    LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
    if (chunk == null && required) {
      throw new IllegalStateException("a rule of the game read a chunk the mod does not hold");
    }
    return chunk;
  }

  /// Whether the game holds a chunk, which the game declares abstract and deprecated, so a reader
  /// has to give it.
  ///
  /// @deprecated as the game deprecates it
  @Deprecated
  @Override
  public boolean hasChunk(int x, int z) {
    return level.getChunkSource().getChunkNow(x, z) != null;
  }

  @Override
  public int getHeight(Heightmap.Types type, int x, int z) {
    // The level reads the heightmap only of a chunk it has, and loads none.
    return level.getHeight(type, x, z);
  }

  @Override
  public int getSkyDarken() {
    return level.getSkyDarken();
  }

  @Override
  public BiomeManager getBiomeManager() {
    return level.getBiomeManager();
  }

  @Override
  public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
    return level.getUncachedNoiseBiome(x, y, z);
  }

  @Override
  public boolean isClientSide() {
    return false;
  }

  /// The level's sea level, which the game declares abstract and deprecated, so a reader has to
  /// give it.
  ///
  /// @deprecated as the game deprecates it
  @Deprecated
  @Override
  public int getSeaLevel() {
    return level.getSeaLevel();
  }

  @Override
  public DimensionType dimensionType() {
    return level.dimensionType();
  }

  @Override
  public RegistryAccess registryAccess() {
    return level.registryAccess();
  }

  @Override
  public FeatureFlagSet enabledFeatures() {
    return level.enabledFeatures();
  }

  @Override
  public float getShade(Direction direction, boolean shade) {
    return level.getShade(direction, shade);
  }

  @Override
  public LevelLightEngine getLightEngine() {
    return level.getLightEngine();
  }

  @Override
  public int getBlockTint(BlockPos at, ColorResolver resolver) {
    return level.getBlockTint(at, resolver);
  }

  @Override
  public int getHeight() {
    return level.getHeight();
  }

  @Override
  public int getMinBuildHeight() {
    return level.getMinBuildHeight();
  }

  @Override
  public WorldBorder getWorldBorder() {
    return level.getWorldBorder();
  }

  @Override
  public List<VoxelShape> getEntityCollisions(@Nullable Entity entity, AABB box) {
    return level.getEntityCollisions(entity, box);
  }

  /// A chunk the game holds at full status.
  private LevelChunk held(int x, int z) {
    LevelChunk chunk = level.getChunkSource().getChunkNow(x, z);
    if (chunk == null) {
      throw new IllegalStateException("a rule of the game read a chunk the mod does not hold");
    }
    return chunk;
  }
}
