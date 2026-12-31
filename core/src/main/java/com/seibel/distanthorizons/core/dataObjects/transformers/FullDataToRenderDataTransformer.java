/*
 *    This file is part of the Distant Horizons mod
 *    licensed under the GNU LGPL v3 License.
 *
 *    Copyright (C) 2020 James Seibel
 *
 *    This program is free software: you can redistribute it and/or modify
 *    it under the terms of the GNU Lesser General Public License as published by
 *    the Free Software Foundation, version 3.
 *
 *    This program is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *    GNU Lesser General Public License for more details.
 *
 *    You should have received a copy of the GNU Lesser General Public License
 *    along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.seibel.distanthorizons.core.dataObjects.transformers;

import com.seibel.distanthorizons.api.enums.config.EDhApiBlocksToAvoid;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.enums.worldGeneration.EDhApiWorldGenerationStep;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.dataObjects.fullData.FullDataPointIdMap;
import com.seibel.distanthorizons.core.dataObjects.fullData.sources.FullDataSourceV2;
import com.seibel.distanthorizons.core.dataObjects.render.ColumnRenderSource;
import com.seibel.distanthorizons.core.dataObjects.render.textures.BlockRenderRegistry;
import com.seibel.distanthorizons.core.dataObjects.render.columnViews.ColumnRenderView;
import com.seibel.distanthorizons.core.dependencyInjection.SingletonInjector;
import com.seibel.distanthorizons.core.enums.EDhDirection;
import com.seibel.distanthorizons.core.logging.DhLoggerBuilder;
import com.seibel.distanthorizons.core.pos.blockPos.DhBlockPosMutable;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListCheckout;
import com.seibel.distanthorizons.core.util.objects.pooling.PhantomArrayList.PhantomArrayListPool;
import com.seibel.distanthorizons.core.pos.DhSectionPos;
import com.seibel.distanthorizons.core.util.*;
import com.seibel.distanthorizons.core.wrapperInterfaces.IWrapperFactory;
import com.seibel.distanthorizons.core.wrapperInterfaces.block.IBlockStateWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IBiomeWrapper;
import com.seibel.distanthorizons.core.wrapperInterfaces.world.IClientLevelWrapper;
import com.seibel.distanthorizons.coreapi.util.BitShiftUtil;
import com.seibel.distanthorizons.coreapi.util.ColorUtil;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import com.seibel.distanthorizons.core.logging.DhLogger;
import it.unimi.dsi.fastutil.objects.ObjectOpenHashSet;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.function.LongPredicate;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Handles converting {@link FullDataSourceV2}'s to {@link ColumnRenderSource}.
 */
public class FullDataToRenderDataTransformer
{
	private static final DhLogger LOGGER = new DhLoggerBuilder().build();
	
	private static final IWrapperFactory WRAPPER_FACTORY = SingletonInjector.INSTANCE.get(IWrapperFactory.class);
	
	private static final LongOpenHashSet BROKEN_POS_SET = new LongOpenHashSet();
	private static final PhantomArrayListPool ARRAY_LIST_POOL = new PhantomArrayListPool("Data Transformer");
	private static final boolean RAWVK_LOAD_TIMING = Boolean.getBoolean("rawvk.loadTiming");
	private static final AtomicLong RAWVK_TRANSFORM_COLUMNS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_VIEW_NS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_TOP_NS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_RESIZE_NS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_RESIZE_COLS = new AtomicLong();
	private static final AtomicLong RAWVK_CTX_NS = new AtomicLong();
	private static final AtomicLong RAWVK_CTX_SECTIONS = new AtomicLong();
	private static final AtomicLong RAWVK_CTX_PALETTE_ENTRIES = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_TOTAL_NS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_CALLS = new AtomicLong();
	private static final AtomicLong RAWVK_TRANSFORM_POINTS = new AtomicLong();
	private static final int F_AIR = 1;
	private static final int F_SOLID = 2;
	private static final int F_LIQUID = 4;
	private static final int F_OPAQUE = 8;
	private static final int F_WATERLOGGED = 16;
	private static final int F_ICE = 32;
	private static final int F_IGNORED = 64;
	private static final int F_CAVE_IGNORED = 128;
	private static final int F_SNOW = 256;
	private static final int F_WATER_SURFACE = 512;
	private static final int F_WATER_SUBSURFACE = 1024;

	public static String rawvkTransformTimingSummary()
	{
		if (!RAWVK_LOAD_TIMING) { return null; }
		long cols = Math.max(1L, RAWVK_TRANSFORM_COLUMNS.get());
		long pts = Math.max(1L, RAWVK_TRANSFORM_POINTS.get());
		long calls = Math.max(1L, RAWVK_TRANSFORM_CALLS.get());
		return "transformMsPerCol(view=" + String.format(java.util.Locale.ROOT, "%.3f", RAWVK_TRANSFORM_VIEW_NS.get() / 1e6 / cols)
				+ " top=" + String.format(java.util.Locale.ROOT, "%.3f", RAWVK_TRANSFORM_TOP_NS.get() / 1e6 / cols)
				+ " resize=" + String.format(java.util.Locale.ROOT, "%.3f", RAWVK_TRANSFORM_RESIZE_NS.get() / 1e6 / cols)
				+ "(cols=" + RAWVK_TRANSFORM_RESIZE_COLS.get() + ")"
				+ " ctxMsTotal=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_CTX_NS.get() / 1e6)
				+ " paletteAvg=" + (RAWVK_CTX_SECTIONS.get() > 0 ? RAWVK_CTX_PALETTE_ENTRIES.get() / RAWVK_CTX_SECTIONS.get() : 0)
				+ " cols=" + RAWVK_TRANSFORM_COLUMNS.get()
				+ " calls=" + RAWVK_TRANSFORM_CALLS.get()
				+ " totMs=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_TOTAL_NS.get() / 1e6)
				+ " viewMs=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_VIEW_NS.get() / 1e6)
				+ " topMs=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_TOP_NS.get() / 1e6)
				+ " resizeMs=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_RESIZE_NS.get() / 1e6)
				+ " pts=" + RAWVK_TRANSFORM_POINTS.get()
				+ " ptsPerCol=" + String.format(java.util.Locale.ROOT, "%.1f", (double) RAWVK_TRANSFORM_POINTS.get() / cols)
				+ " viewNsPerPt=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_VIEW_NS.get() / (double) pts)
				+ " topNsPerPt=" + String.format(java.util.Locale.ROOT, "%.1f", RAWVK_TRANSFORM_TOP_NS.get() / (double) pts)
				+ " ctxMsPerCall=" + String.format(java.util.Locale.ROOT, "%.3f", RAWVK_CTX_NS.get() / 1e6 / calls) + ")";
	}
	
	private static HashSet<IBlockStateWrapper> snowLayerBlockStates = null;
	
	private static final class CachedBlockColor
	{
		final int color;
		final boolean cacheable;
		CachedBlockColor(int color, boolean cacheable) { this.color = color; this.cacheable = cacheable; }
	}
	/** Per-section transform state: invariants hoisted out of the per-column hot loop. */
	private static final class TransformContext
	{
		final IClientLevelWrapper levelWrapper;
		final IBlockStateWrapper[] blockById;
		final IBiomeWrapper[] biomeById;
		final byte[] usesModelById; // 0 unknown, 1 false, 2 true
		final int[] flagsById;
		final byte[] materialById;
		final int[] fluidById;
		final int waterFlags;
		final byte waterMaterial;
		final int waterFluid;
		final IdentityHashMap<IBlockStateWrapper, CachedBlockColor> colorCache = new IdentityHashMap<>();
		final boolean ignoreNonCollidingBlocks;
		final boolean colorBelowWithAvoidedBlocks;
		final boolean caveCullingEnabled;
		final int caveCullingMaxY;
		final int minHeight;
		final ObjectOpenHashSet<IBlockStateWrapper> blockStatesToIgnore;
		final ObjectOpenHashSet<IBlockStateWrapper> caveBlockStatesToIgnore;
		final ObjectOpenHashSet<IBlockStateWrapper> waterSurfaceReplacementBlocks;
		final ObjectOpenHashSet<IBlockStateWrapper> waterSubsurfaceReplacementBlocks;
		final HashSet<IBlockStateWrapper> snowLayerBlockStates;
		final IBlockStateWrapper water;
		byte[] waterReplacementCache = new byte[32];
		int waterReplacementCacheLen = 0;
		
		TransformContext(IClientLevelWrapper levelWrapper, FullDataSourceV2 fullDataSource)
		{
			long ctxStart = System.nanoTime();
			this.levelWrapper = levelWrapper;
			int size = fullDataSource.mapping.size();
			RAWVK_CTX_SECTIONS.incrementAndGet();
			RAWVK_CTX_PALETTE_ENTRIES.addAndGet(size);
			this.blockById = new IBlockStateWrapper[size];
			this.biomeById = new IBiomeWrapper[size];
			for (int i = 0; i < size; i++)
			{
				this.blockById[i] = fullDataSource.mapping.getBlockStateWrapper(i);
				this.biomeById[i] = fullDataSource.mapping.getBiomeWrapper(i);
			}
			this.usesModelById = new byte[size];
			this.ignoreNonCollidingBlocks = Config.Client.Advanced.Graphics.Culling.blocksToIgnore.get() == EDhApiBlocksToAvoid.NON_COLLIDING;
			this.colorBelowWithAvoidedBlocks = Config.Client.Advanced.Graphics.Culling.tintWithAvoidedBlocks.get();
			this.blockStatesToIgnore = WRAPPER_FACTORY.getRendererIgnoredBlocks(levelWrapper);
			this.caveBlockStatesToIgnore = WRAPPER_FACTORY.getRendererIgnoredCaveBlocks(levelWrapper);
			this.waterSurfaceReplacementBlocks = WRAPPER_FACTORY.getWaterSurfaceReplacementBlocks(levelWrapper);
			this.waterSubsurfaceReplacementBlocks = WRAPPER_FACTORY.getWaterSubsurfaceReplacementBlocks(levelWrapper);
			this.water = WRAPPER_FACTORY.getWaterBlockStateWrapper(levelWrapper);
			this.snowLayerBlockStates = getOrCreateSnowLayerBlockStates(levelWrapper);
			this.minHeight = levelWrapper.getMinHeight();
			this.caveCullingMaxY = Config.Client.Advanced.Graphics.Culling.caveCullingHeight.get() - this.minHeight;
			this.caveCullingEnabled = Config.Client.Advanced.Graphics.Culling.enableCaveCulling.get()
					&& !levelWrapper.hasCeiling()
					&& !levelWrapper.getDimensionType().isTheEnd();
			this.flagsById = new int[size];
			this.materialById = new byte[size];
			this.fluidById = new int[size];
			for (int i = 0; i < size; i++)
			{
				IBlockStateWrapper block = this.blockById[i];
				this.flagsById[i] = computeBlockFlags(block, this.blockStatesToIgnore, this.caveBlockStatesToIgnore,
						this.snowLayerBlockStates, this.waterSurfaceReplacementBlocks, this.waterSubsurfaceReplacementBlocks);
				this.materialById[i] = (byte) block.getMaterialId();
				this.fluidById[i] = block.getFluidAmount();
			}
			this.waterFlags = computeBlockFlags(this.water, this.blockStatesToIgnore, this.caveBlockStatesToIgnore,
					this.snowLayerBlockStates, this.waterSurfaceReplacementBlocks, this.waterSubsurfaceReplacementBlocks);
			this.waterMaterial = (byte) this.water.getMaterialId();
			this.waterFluid = this.water.getFluidAmount();
			RAWVK_CTX_NS.addAndGet(System.nanoTime() - ctxStart);
		}
		
		boolean usesModelForId(int id, IBlockStateWrapper block)
		{
			if (id >= 0 && id < this.usesModelById.length)
			{
				byte cached = this.usesModelById[id];
				if (cached != 0) { return cached == 2; }
				boolean result = BlockRenderRegistry.usesModel(block);
				this.usesModelById[id] = (byte) (result ? 2 : 1);
				return result;
			}
			return BlockRenderRegistry.usesModel(block);
		}
		
		boolean isReplacedWithWater(boolean modelsInThisColumn, LongArrayList fullDataColumn, int fullDataIndex)
		{
			try
			{
				int id = FullDataPointUtil.getId(fullDataColumn.getLong(fullDataIndex));
				IBlockStateWrapper block = this.blockById[id];
				if (modelsInThisColumn && this.usesModelForId(id, block)) { return false; }
				if ((this.flagsById[id] & F_WATER_SUBSURFACE) == 0) { return false; }
				if (fullDataIndex == 0) { return true; }
				int aboveId = FullDataPointUtil.getId(fullDataColumn.getLong(fullDataIndex - 1));
				int aboveFlags = this.flagsById[aboveId];
				return (aboveFlags & F_AIR) != 0 || (aboveFlags & F_WATER_SURFACE) != 0;
			}
			catch (IndexOutOfBoundsException ignore)
			{
				return false;
			}
		}
	}
	private static int computeBlockFlags(IBlockStateWrapper block,
			ObjectOpenHashSet<IBlockStateWrapper> blockStatesToIgnore,
			ObjectOpenHashSet<IBlockStateWrapper> caveBlockStatesToIgnore,
			HashSet<IBlockStateWrapper> snowLayerBlockStates,
			ObjectOpenHashSet<IBlockStateWrapper> waterSurfaceReplacementBlocks,
			ObjectOpenHashSet<IBlockStateWrapper> waterSubsurfaceReplacementBlocks)
	{
		int flags = 0;
		if (block.isAir()) { flags |= F_AIR; }
		if (block.isSolid()) { flags |= F_SOLID; }
		if (block.isLiquid()) { flags |= F_LIQUID; }
		if (block.getOpacity() >= LodUtil.BLOCK_FULLY_OPAQUE) { flags |= F_OPAQUE; }
		if (block.isWaterlogged()) { flags |= F_WATERLOGGED; }
		if (block.isIceBlock()) { flags |= F_ICE; }
		if (blockStatesToIgnore.contains(block)) { flags |= F_IGNORED; }
		if (caveBlockStatesToIgnore.contains(block)) { flags |= F_CAVE_IGNORED; }
		if (snowLayerBlockStates.contains(block)) { flags |= F_SNOW; }
		if (waterSurfaceReplacementBlocks.contains(block)) { flags |= F_WATER_SURFACE; }
		if (waterSubsurfaceReplacementBlocks.contains(block)) { flags |= F_WATER_SUBSURFACE; }
		return flags;
	}
	private static HashSet<IBlockStateWrapper> getOrCreateSnowLayerBlockStates(IClientLevelWrapper levelWrapper)
	{
		HashSet<IBlockStateWrapper> set = snowLayerBlockStates;
		if (set != null) { return set; }
		synchronized (FullDataToRenderDataTransformer.class)
		{
			if (snowLayerBlockStates == null)
			{
				HashSet<IBlockStateWrapper> built = new HashSet<>();
				String[] blockNames = { "minecraft:snow", "minecraft:snow_layer" };
				for (String blockName : blockNames)
				{
					for (int layers = 1; layers <= 3; layers++)
					{
						IBlockStateWrapper wrapper = WRAPPER_FACTORY.deserializeBlockStateWrapperOrGetDefault(
								blockName + "_STATE_{layers:" + layers + "}", levelWrapper);
						if (wrapper.getSerialString().contains("layers")) { built.add(wrapper); }
					}
				}
				snowLayerBlockStates = built;
			}
			return snowLayerBlockStates;
		}
	}
	
	
	
	//==============================//
	// public transformer interface //
	//==============================//
	//region
	
	@Nullable
	public static ColumnRenderSource transformFullDataToRenderSource(
			@Nullable FullDataSourceV2 fullDataSource, @Nullable IClientLevelWrapper levelWrapper, AbstractDhApiRenderDefinition renderDefinition,
			@Nullable EDhDirection adjDirection)
	{
		if (fullDataSource == null)
		{
			return null;
		}
		else if (levelWrapper == null)
		{
			// if the client is no longer loaded in the world, render sources cannot be created 
			return null;
		}
		
		
		try
		{
			long timingStart = RAWVK_LOAD_TIMING ? System.nanoTime() : 0L;
			ColumnRenderSource result = transformCompleteFullDataToColumnData(levelWrapper, renderDefinition, fullDataSource, adjDirection);
			if (RAWVK_LOAD_TIMING)
			{
				RAWVK_TRANSFORM_TOTAL_NS.addAndGet(System.nanoTime() - timingStart);
				RAWVK_TRANSFORM_CALLS.incrementAndGet();
			}
			return result;
		}
		catch (InterruptedException e)
		{
			return null;
		}
	}
	
	//endregion
	
	
	
	//==============//
	// transformers //
	//==============//
	//region
	
	/**
	 * Creates a LodNode for a chunk in the given world.
	 *
	 * @throws IllegalArgumentException thrown if either the chunk or world is null.
	 * @throws InterruptedException Can be caused by interrupting the thread upstream.
	 * Generally thrown if the method is running after the client leaves the current world.
	 */
	private static ColumnRenderSource transformCompleteFullDataToColumnData(
		IClientLevelWrapper levelWrapper, AbstractDhApiRenderDefinition renderDefinition, FullDataSourceV2 fullDataSource,
		@Nullable EDhDirection adjDirection) throws InterruptedException
	{
		final long pos = fullDataSource.getPos();
		final byte dataDetail = fullDataSource.getDataDetailLevel();
		
		final int maxVertSliceCount = Config.Client.Advanced.Graphics.Quality.verticalQuality.get().calculateMaxNumberOfVerticalSlicesAtDetailLevel(fullDataSource.getDataDetailLevel());
		
		
		
		final ColumnRenderSource columnSource = ColumnRenderSource.createEmpty(pos, maxVertSliceCount, levelWrapper.getMinHeight(), renderDefinition, adjDirection);
		if (fullDataSource.isEmpty)
		{
			return columnSource;
		}
		
		columnSource.markNotEmpty();
		int baseX = DhSectionPos.getMinCornerBlockX(pos);
		int baseZ = DhSectionPos.getMinCornerBlockZ(pos);
		
		try(ColumnRenderView columnArrayView = ColumnRenderView.getPooled();
			PhantomArrayListCheckout phantomCheckout = ARRAY_LIST_POOL.checkoutLongArrays(2);
			ColumnRenderView tempExpandingColumnView = ColumnRenderView.getPooled();
			RenderDataPointReducingList reducingList = new RenderDataPointReducingList())
		{
			TransformContext ctx = new TransformContext(levelWrapper, fullDataSource);
			DhBlockPosMutable mutableBlockPos = new DhBlockPosMutable();
			for (int x = columnSource.minX; x < columnSource.maxX; x++)
			{
				for (int z = columnSource.minZ; z < columnSource.maxZ; z++)
				{
					columnSource.populateColumnView(columnArrayView, x, z);
					LongArrayList dataColumn = fullDataSource.getColumnAtRelPos(x, z);
					
					// old LODs stretched models down, they're read as surface until regenerated
					if (fullDataSource.columnGenerationSteps.getByte(FullDataSourceV2.relativePosToIndex(x, z)) < EDhApiWorldGenerationStep.FEATURES.value)
					{
						columnSource.disableModelsInColumn(x, z);
					}
					
					updateOrReplaceRenderDataViewColumnWithFullDataColumn(
						levelWrapper, renderDefinition, fullDataSource,
						// bit shift is to account for LODs with a detail level greater than 0 so the block pos is correct
						baseX + BitShiftUtil.pow(x, dataDetail), baseZ + BitShiftUtil.pow(z, dataDetail),
						columnArrayView, dataColumn,
						columnSource, x, z,
						// pooled references so we don't need to re-allocate/get them 4000 times per render source
						phantomCheckout, tempExpandingColumnView, reducingList, mutableBlockPos, ctx);
				}
			}
		}
		
		return columnSource;
	}
	
	/** The full data block at the given height */
	@Nullable
	private static IBlockStateWrapper getBlockAtY(FullDataSourceV2 fullDataSource, LongArrayList fullDataColumn, int blockY)
	{
		// the column is sorted top down
		int low = 0;
		int high = fullDataColumn.size() - 1;
		while (low <= high)
		{
			int middle = (low + high) >>> 1;
			long fullData = fullDataColumn.getLong(middle);
			int bottomY = FullDataPointUtil.getBottomY(fullData);
			if (blockY < bottomY)
			{
				// below this point
				low = middle + 1;
			}
			else if (blockY >= bottomY + FullDataPointUtil.getHeight(fullData))
			{
				// above this point
				high = middle - 1;
			}
			else
			{
				try
				{
					return fullDataSource.mapping.getBlockStateWrapper(FullDataPointUtil.getId(fullData));
				}
				catch (IndexOutOfBoundsException ignore)
				{
					// broken mappings are logged during color resolution
					return null;
				}
			}
		}
		return null;
	}
	/** Cached-palette variant used by the vertical reduction predicate. */
	private static boolean usesModelAtY(TransformContext ctx, LongArrayList fullDataColumn, int blockY)
	{
		int low = 0;
		int high = fullDataColumn.size() - 1;
		while (low <= high)
		{
			int middle = (low + high) >>> 1;
			long fullData = fullDataColumn.getLong(middle);
			int bottomY = FullDataPointUtil.getBottomY(fullData);
			if (blockY < bottomY)
			{
				low = middle + 1;
			}
			else if (blockY >= bottomY + FullDataPointUtil.getHeight(fullData))
			{
				high = middle - 1;
			}
			else
			{
				try
				{
					int id = FullDataPointUtil.getId(fullData);
					return ctx.usesModelForId(id, ctx.blockById[id]);
				}
				catch (IndexOutOfBoundsException ignore)
				{
					return false;
				}
			}
		}
		return false;
	}
	
	/** The brightest sky light from the see-through blocks next to this block */
	private static int getSideSkyLight(FullDataSourceV2 fullDataSource, IBlockStateWrapper block, int blockX, int blockZ, int blockY)
	{
		int relX = blockX & (FullDataSourceV2.WIDTH - 1);
		int relZ = blockZ & (FullDataSourceV2.WIDTH - 1);
		
		int brightestLight = LodUtil.MIN_MC_LIGHT;
		for (EDhDirection direction : EDhDirection.CARDINAL_COMPASS)
		{
			// full faces block the light
			if (block.isFaceFull(direction))
			{
				continue;
			}
			
			LongArrayList adjColumn = fullDataSource.tryGetColumnAtRelPos(relX + direction.normal.x, relZ + direction.normal.z);
			IBlockStateWrapper adjBlock = (adjColumn != null) ? getBlockAtY(fullDataSource, adjColumn, blockY) : null;
			if (adjBlock == null
				|| adjBlock.getOpacity() != LodUtil.BLOCK_FULLY_TRANSPARENT)
			{
				continue;
			}
			
			// the column is sorted top down
			for (int i = 0; i < adjColumn.size(); i++)
			{
				long adjData = adjColumn.getLong(i);
				if (FullDataPointUtil.getBottomY(adjData) <= blockY)
				{
					brightestLight = Math.max(brightestLight, FullDataPointUtil.getSkyLight(adjData) - 1);
					break;
				}
			}
		}
		return brightestLight;
	}
	
	/** Updates the given {@link ColumnRenderView} to match the incoming Full data {@link LongArrayList} */
	private static void updateOrReplaceRenderDataViewColumnWithFullDataColumn(
		IClientLevelWrapper levelWrapper, AbstractDhApiRenderDefinition renderDefinition,
		FullDataSourceV2 fullDataSource, int blockX, int blockZ, 
		ColumnRenderView columnArrayView, 
		LongArrayList fullDataColumn,
		// only needed for set ids and fluid amounts, see applyTopBlockData
		ColumnRenderSource columnSource, int sourceRelX, int sourceRelZ,
		// pooled references
		PhantomArrayListCheckout phantomCheckout, ColumnRenderView tempExpandingColumnView, 
		RenderDataPointReducingList reducingList, DhBlockPosMutable mutableBlockPos, TransformContext ctx)
	{
		// we can't do anything if the full data is missing or empty
		if (fullDataColumn == null 
			|| fullDataColumn.size() == 0)
		{
			return;
		}
		
		boolean modelsInThisColumn = BlockRenderRegistry.modelsDrawnAtDetailLevel(fullDataSource.getDataDetailLevel(), renderDefinition)
			&& columnSource.columnDrawsModels(sourceRelX, sourceRelZ);
		
		int fullDataLength = fullDataColumn.size();
		if (RAWVK_LOAD_TIMING) { RAWVK_TRANSFORM_POINTS.addAndGet(fullDataLength); }
		long timingStart = RAWVK_LOAD_TIMING ? System.nanoTime() : 0L;
		if (fullDataLength <= columnArrayView.maxVerticalSliceCount)
		{
			// Directly use the arrayView since it fits.
			setRenderColumnView(levelWrapper, modelsInThisColumn, fullDataSource, blockX, blockZ, columnArrayView, fullDataColumn, mutableBlockPos, ctx);
		}
		else
		{
			LongArrayList dataArrayList = phantomCheckout.getLongArray(0, fullDataLength);
			LongArrayList voidDataArrayList = phantomCheckout.getLongArray(1, fullDataLength);
			
			// expand the ColumnArrayView to fit the new larger max vertical size
			tempExpandingColumnView.populate(
				dataArrayList, voidDataArrayList,
				fullDataLength, 0, 0, fullDataLength);
			setRenderColumnView(levelWrapper, modelsInThisColumn, fullDataSource, blockX, blockZ, tempExpandingColumnView, fullDataColumn, mutableBlockPos, ctx);
			
			LongPredicate pointIsModel = (renderData) -> false;
			if (modelsInThisColumn)
			{
				pointIsModel = (renderData) -> usesModelAtY(ctx, fullDataColumn, RenderDataPointUtil.getYMax(renderData) - 1);
			}
			long resizeStart = RAWVK_LOAD_TIMING ? System.nanoTime() : 0L;
			columnArrayView.changeVerticalSizeFrom(tempExpandingColumnView, reducingList, pointIsModel);
			if (RAWVK_LOAD_TIMING)
			{
				RAWVK_TRANSFORM_RESIZE_NS.addAndGet(System.nanoTime() - resizeStart);
				RAWVK_TRANSFORM_RESIZE_COLS.incrementAndGet();
			}
		}
		long timingAfterView = 0L;
		if (RAWVK_LOAD_TIMING)
		{
			timingAfterView = System.nanoTime();
			RAWVK_TRANSFORM_VIEW_NS.addAndGet(timingAfterView - timingStart);
		}
		
		applyTopBlockData(levelWrapper, renderDefinition, modelsInThisColumn, fullDataSource, columnArrayView, fullDataColumn, columnSource, sourceRelX, sourceRelZ, ctx);
		if (RAWVK_LOAD_TIMING)
		{
			RAWVK_TRANSFORM_TOP_NS.addAndGet(System.nanoTime() - timingAfterView);
			RAWVK_TRANSFORM_COLUMNS.incrementAndGet();
		}
	}
	
	/**
	 * Determines the set id, block ID and fluid amount for each finished render data point
	 * by finding the full data block at the data point's top. <br>
	 * The top block is used since merged data points keep their top block's color,
	 * keeping the texture consistent with the color it multiplies. <br><br>
	 *
	 * This runs after any vertical size reduction so it doesn't matter
	 * how the data points were merged along the way.
	 */
	private static void applyTopBlockData(
			IClientLevelWrapper levelWrapper, AbstractDhApiRenderDefinition renderDefinition, boolean modelsInThisColumn,
			FullDataSourceV2 fullDataSource, ColumnRenderView renderColumnData, LongArrayList fullDataColumn,
			ColumnRenderSource columnSource, int sourceRelX, int sourceRelZ, TransformContext ctx)
	{
		for (int renderIndex = 0; renderIndex < renderColumnData.size; renderIndex++)
		{
			long renderData = renderColumnData.get(renderIndex);
			if (!RenderDataPointUtil.doesDataPointExist(renderData)
				|| RenderDataPointUtil.hasZeroHeight(renderData))
			{
				break;
			}
			
			int topBlockY = RenderDataPointUtil.getYMax(renderData) - 1;
			byte materialId = RenderDataPointUtil.getBlockMaterialId(renderData);
			
			// find the full data point containing the render data point's top block,
			// the full data column is sorted top down
			short setId = BlockRenderRegistry.FLAT_SET_ID;
			int blockId = 0;
			// liquids default to full, everything else has no liquid
			int fluidAmount = RenderDataPointUtil.isFluid(renderData) ? LodUtil.MAX_FLUID_AMOUNT : LodUtil.NO_FLUID_AMOUNT;
			boolean waterlogged = false;
			for (int fullIndex = 0; fullIndex < fullDataColumn.size(); fullIndex++)
			{
				long fullData = fullDataColumn.getLong(fullIndex);
				int bottomY = FullDataPointUtil.getBottomY(fullData);
				if (bottomY > topBlockY)
				{
					continue;
				}
				
				if (topBlockY < bottomY + FullDataPointUtil.getHeight(fullData))
				{
					try
					{
						int blockCacheId = FullDataPointUtil.getId(fullData);
						IBlockStateWrapper block = ctx.blockById[blockCacheId];
						int blockFlags = ctx.flagsById[blockCacheId];
						byte blockMaterial = ctx.materialById[blockCacheId];
						
						// If this render data is snow, but the block ID doesn't match,
						// try getting the block above it.
						// This is a hacky fix for snow on LOD borders rendering with the
						// underlying grass/dirt block, instead of as snow.
						if (materialId == EDhApiBlockMaterial.SNOW.index
							&& blockMaterial != materialId
							&& fullIndex > 0)
						{
							// Note: this is a hack.
							// Since the Render data and set ids aren't in the same data array it's difficult to map
							// them together, but this guess works well enough for now.
							
							fullData = fullDataColumn.getLong(fullIndex - 1);
							int aboveCacheId = FullDataPointUtil.getId(fullData);
							IBlockStateWrapper newBlock = ctx.blockById[aboveCacheId];
							// don't use air since that'll remove the texture
							if (!newBlock.isAir())
							{
								block = newBlock;
								blockCacheId = aboveCacheId;
								blockFlags = ctx.flagsById[aboveCacheId];
								blockMaterial = ctx.materialById[aboveCacheId];
							}
						}
						
						// blocks that are replaced with water (like surface seagrass) should look like water,
						// this is the same check setRenderColumnView uses to replace them
						boolean replacedWithWater = fullIndex < ctx.waterReplacementCacheLen
								? ctx.waterReplacementCache[fullIndex] != 0
								: ctx.isReplacedWithWater(modelsInThisColumn, fullDataColumn, fullIndex);
						if (replacedWithWater)
						{
							block = ctx.water;
							blockCacheId = -1;
							blockFlags = ctx.waterFlags;
							blockMaterial = ctx.waterMaterial;
						}
						
						// This now also runs for fluid changes, so we gotta check if set ids are stored
						if (columnSource.hasSetIds())
						{
							setId = BlockRenderRegistry.INSTANCE.getOrRegisterBlockStateSetId(block, levelWrapper);
						}
						blockId = renderDefinition.getBlockId(block);

						// Blocks that are replaced with water (like lily pads) don't have fluid, those stay full
						int blockFluidAmount = blockCacheId >= 0 ? ctx.fluidById[blockCacheId] : ctx.waterFluid;
						if (blockFluidAmount != LodUtil.NO_FLUID_AMOUNT)
						{
							fluidAmount = blockFluidAmount;
						}
						// the water around models lowers like normal water
						waterlogged = (blockFlags & F_WATERLOGGED) != 0 && !isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn);
					}
					catch (IndexOutOfBoundsException ignore)
					{
						// broken mappings are logged during color resolution, render flat here
					}
				}
				
				// when no data point contains the top block (IE merged across an air gap)
				// the data point renders flat
				break;
			}
			
			columnSource.setDataPointAttributes(sourceRelX, sourceRelZ, renderIndex, setId, blockId, fluidAmount, waterlogged);
		}
	}
	
	private static int rawvkGetBlockColor(TransformContext ctx, IClientLevelWrapper levelWrapper, DhBlockPosMutable pos,
			IBiomeWrapper biome, FullDataSourceV2 fullDataSource, IBlockStateWrapper block)
	{
		return getBlockColorCached(ctx, levelWrapper, pos, biome, fullDataSource, block);
	}
	private static int getBlockColorCached(TransformContext ctx, IClientLevelWrapper levelWrapper, DhBlockPosMutable pos,
			IBiomeWrapper biome, FullDataSourceV2 fullDataSource, IBlockStateWrapper block)
	{
		if (ctx != null)
		{
			CachedBlockColor cached = ctx.colorCache.get(block);
			if (cached != null)
			{
				if (cached.cacheable) { return cached.color; }
				return levelWrapper.getBlockColor(pos, biome, fullDataSource, block);
			}
			if (!block.allowApiColorOverride() && !levelWrapper.getBlockNeedsPostTinting(block))
			{
				int color = levelWrapper.getBlockColor(pos, biome, fullDataSource, block);
				ctx.colorCache.put(block, new CachedBlockColor(color, true));
				return color;
			}
			ctx.colorCache.put(block, new CachedBlockColor(0, false));
		}
		return levelWrapper.getBlockColor(pos, biome, fullDataSource, block);
	}
	private static boolean isDrawnAsModelCached(TransformContext ctx, int cacheId, IBlockStateWrapper block, boolean modelsInThisColumn)
	{
		if (!modelsInThisColumn) { return false; }
		if (ctx != null && cacheId >= 0) { return ctx.usesModelForId(cacheId, block); }
		return BlockRenderRegistry.usesModel(block);
	}
	
	/** Models are only drawn at block detail */
	private static boolean isDrawnAsModel(IBlockStateWrapper block, boolean modelsInThisColumn)
	{ return modelsInThisColumn && BlockRenderRegistry.usesModel(block); }
	
	/** Models without a full bottom */
	private static boolean canSeeBlockBelow(IBlockStateWrapper block, boolean modelsInThisColumn)
	{ return isDrawnAsModel(block, modelsInThisColumn) && !block.isFaceFull(EDhDirection.DOWN); }
	private static boolean canMergeBlocksCached(TransformContext ctx, int blockCacheId, IBlockStateWrapper block,
			int lastBlockCacheId, IBlockStateWrapper lastBlock, boolean modelsInThisColumn)
	{
		if (block == lastBlock)
		{
			return true;
		}
		return !isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn)
			&& !isDrawnAsModelCached(ctx, lastBlockCacheId, lastBlock, modelsInThisColumn);
	}
	
	/** Models only merge with the same block */
	private static boolean canMergeBlocks(IBlockStateWrapper block, IBlockStateWrapper lastBlock, boolean modelsInThisColumn)
	{
		if (block == lastBlock)
		{
			return true;
		}
		return !isDrawnAsModel(block, modelsInThisColumn)
			&& !isDrawnAsModel(lastBlock, modelsInThisColumn);
	}
	
	private static void setRenderColumnView(
			IClientLevelWrapper levelWrapper, boolean modelsInThisColumn, FullDataSourceV2 fullDataSource,
			int blockX, int blockZ,
			ColumnRenderView renderColumnData, LongArrayList fullColumnData, DhBlockPosMutable mutableBlockPos,
			TransformContext ctx)
	{
		//===============//
		// config values //
		//===============//
		
		boolean ignoreNonCollidingBlocks = ctx.ignoreNonCollidingBlocks;
		boolean colorBelowWithAvoidedBlocks = ctx.colorBelowWithAvoidedBlocks;
		
		final ObjectOpenHashSet<IBlockStateWrapper> blockStatesToIgnore = ctx.blockStatesToIgnore;
		final ObjectOpenHashSet<IBlockStateWrapper> caveBlockStatesToIgnore = ctx.caveBlockStatesToIgnore;
		final ObjectOpenHashSet<IBlockStateWrapper> waterSurfaceReplacementBlocks = ctx.waterSurfaceReplacementBlocks;
		final HashSet<IBlockStateWrapper> snowLayerBlockStates = ctx.snowLayerBlockStates;
		final IBlockStateWrapper water = ctx.water;
		int caveCullingMaxY = ctx.caveCullingMaxY;
		boolean caveCullingEnabled = ctx.caveCullingEnabled;
		int minHeight = ctx.minHeight;
		
		boolean isColumnVoid = true;
		
		int lastColor = 0;
		int lastBottom = -10_000;
		IBlockStateWrapper lastBlock = null;
		int lastBlockCacheId = -1;
		int lastBlockFlags = 0;
		byte lastBlockMaterial = 0;
		boolean airAfterLastBlock = false;
		
		// there are several instances where we'll want
		// to copy the top datapoint down and override the one below it
		int colorToApplyToNextBlock = -1;
		int skylightToApplyToNextBlock = -1;
		int blocklightToApplyToNextBlock = -1;
		
		int renderDataIndex = 0;
		
		
		
		//==================================//
		// convert full data to render data //
		//==================================//
		
		FullDataPointIdMap fullDataMapping = fullDataSource.mapping;
		
		mutableBlockPos.setX(blockX);
		mutableBlockPos.setZ(blockZ);
		
		// goes from the top down
		for (int fullDataIndex = 0; fullDataIndex < fullColumnData.size(); fullDataIndex++)
		{
			long fullData = fullColumnData.getLong(fullDataIndex);
			
			int bottomY = FullDataPointUtil.getBottomY(fullData);
			int blockHeight = FullDataPointUtil.getHeight(fullData);
			int topY = bottomY + blockHeight;
			int id = FullDataPointUtil.getId(fullData);
			int blockLight = FullDataPointUtil.getBlockLight(fullData);
			int skyLight = FullDataPointUtil.getSkyLight(fullData);
			
			boolean replacedWithWater = ctx.isReplacedWithWater(modelsInThisColumn, fullColumnData, fullDataIndex);
			int fullColumnSize = fullColumnData.size();
			if (fullColumnSize > ctx.waterReplacementCache.length)
			{
				ctx.waterReplacementCache = new byte[fullColumnSize];
			}
			ctx.waterReplacementCache[fullDataIndex] = (byte) (replacedWithWater ? 1 : 0);
			ctx.waterReplacementCacheLen = fullDataIndex + 1;
			
			// using the top Y provides better sampling for biomes and fixes an issue where
			// cave biomes are used instead of the surface biome
			mutableBlockPos.setY(topY - 1 + minHeight);
			
			IBiomeWrapper biome;
			IBlockStateWrapper block;
			int blockCacheId = id;
			try
			{
				biome = ctx.biomeById[id];
				block = ctx.blockById[id];
			}
			catch (IndexOutOfBoundsException e)
			{
				if (!BROKEN_POS_SET.contains(fullDataMapping.getPos()))
				{
					BROKEN_POS_SET.add(fullDataMapping.getPos());
					String levelId = levelWrapper.getDhIdentifier();
					LOGGER.warn("Unable to get data point with id ["+id+"] " +
							"(Max possible ID: ["+fullDataMapping.getMaxValidId()+"]) " +
							"for pos ["+fullDataMapping.getPos()+"] in level ["+levelId+"]. " +
							"Error: ["+e.getMessage()+"]. " +
							"Further errors for this position won't be logged.");
				}
				
				// don't render broken data
				continue;
			}
			int blockFlags = ctx.flagsById[id];
			byte blockMaterial = ctx.materialById[id];
			
			// can be un-commented for testing floating islands
			// it's recommended to place a single netherrack block as a marker 
			// and a glowstone block to trigger an LOD update
			//if (DhSectionPos.encode((byte)6, -8, 2) == fullDataSource.getPos()
			//	//&& block.getMaterialId() == EDhApiBlockMaterial.NETHER_STONE.index
			//	&& block.getSerialString().contains("glowstone")
			//)
			//{
			//	int k = 0;
			//}
			
			
			
			//==================//
			// special case:    // 
			// air gap leak fix //
			//==================//
			
			if ((blockFlags & F_AIR) != 0)
			{
				// we don't want to apply the last block over an air gap,
				// doing so can cause weird lighting behavior for cave berries
				// when hanging above water
				colorToApplyToNextBlock = -1;
				skylightToApplyToNextBlock = -1;
				blocklightToApplyToNextBlock = -1;
				airAfterLastBlock = true;
			}
			
			
			
			//=================//
			// special case:   //
			// water under ice //
			//=================//
			
			// is this block water and the one above it ice?
			if (blockMaterial == EDhApiBlockMaterial.WATER.index
				&& lastBlock != null
				&& (lastBlockFlags & F_ICE) != 0
				&& !airAfterLastBlock)
			{
				// Replace the water with ice to prevent rendering water
				// under the frozen lakes (which looks bad).
				block = lastBlock;
				blockCacheId = lastBlockCacheId;
				blockFlags = lastBlockFlags;
				blockMaterial = lastBlockMaterial;
			}
			
			
			
			//====================//
			// ignored block and  //
			// cave culling check //
			//====================//
			
			// Water-substitute blocks (seagrass/kelp) become plain water; their plant color is no
			// longer blended into the water color (it caused classic green water patches in LODs).
			if (replacedWithWater)
			{
				block = water;
				blockCacheId = -1;
				blockFlags = ctx.waterFlags;
				blockMaterial = ctx.waterMaterial;
			}
			
			boolean ignoreBlock = (blockFlags & F_IGNORED) != 0;
			boolean caveBlock = (blockFlags & F_CAVE_IGNORED) != 0;
			if (caveBlock
				// caves also ignore transparent/non-solid blocks (IE grass and plants) without each being defined
				|| (blockFlags & F_SOLID) == 0
				|| (blockFlags & F_LIQUID) != 0
				|| (blockFlags & F_OPAQUE) == 0
				|| isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn))
			{
				if (caveCullingEnabled
					// assume this data point is underground if it has no sky-light
					&& skyLight == LodUtil.MIN_MC_LIGHT
					// ignore caves above a certain height to prevent floating islands from having walls underneath them
					&& topY < caveCullingMaxY
					// cave culling shouldn't happen when at the top of the world
					&& renderDataIndex != 0 && fullDataIndex != 0
					// cave culling can't happen when at the bottom of the world
					&& (fullDataIndex + 1) < fullColumnData.size())
				{
					// we need to get the next sky/block lights because
					// the air block here will always have a light of 0/0 due to only the top of the LOD's light being saved.
					long nextFullData = fullColumnData.getLong(fullDataIndex + 1);
					int nextSkyLight = FullDataPointUtil.getSkyLight(nextFullData);
					
					if (nextSkyLight == LodUtil.MIN_MC_LIGHT
						&& ColorUtil.getAlpha(lastColor) == 255
						&& !isDrawnAsModelCached(ctx, lastBlockCacheId, lastBlock, modelsInThisColumn))
					{
						// replace the previous block with new bottom
						long columnData = renderColumnData.get(renderDataIndex - 1);
						columnData = RenderDataPointUtil.setYMin(columnData, bottomY);
						renderColumnData.set(renderDataIndex - 1, columnData);
					}
					
					continue;
				}
				
				
				if (ignoreBlock)
				{
					// if this is the bottom datapoint
					// save it so lighting appears properly for floating
					// islands over the void
					if (fullDataIndex == fullColumnData.size() - 1)
					{
						setVoidAir(
							renderColumnData, renderDataIndex,
							bottomY, blockHeight,
							skyLight, blockLight
						);
					}
					
					// this is a merged block and a cave block, so it shouldn't be rendered
					continue;
				}
			}
			else if (ignoreBlock)
			{
				// this is an ignored block, but shouldn't be merged like a cave block
				
				// applying this sky light to the next block should prevent black spots for opaque covering blocks 
				skylightToApplyToNextBlock = skyLight;
				continue;
			}
			
			
			
			//=======================//
			// non-solid block check //
			//=======================//
			
			// models are drawn instead of skipped
			boolean drawnAsModel = isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn);
			
			boolean ignoreNonSolidBlock =
				ignoreNonCollidingBlocks
				&& (blockFlags & F_SOLID) == 0
				&& (blockFlags & F_LIQUID) == 0
				&& (blockFlags & F_OPAQUE) == 0
				&& !drawnAsModel;
			
			// handle height reduction
			boolean isSnowLayer = (blockFlags & F_SNOW) != 0 && !drawnAsModel;
			boolean isWaterSurfaceReplacement = (blockFlags & F_WATER_SURFACE) != 0 && !drawnAsModel;
			if (isSnowLayer || isWaterSurfaceReplacement)
			{
				if (isWaterSurfaceReplacement)
				{
					// replace the block with water
					block = water;
					blockCacheId = -1;
					blockFlags = ctx.waterFlags;
					blockMaterial = ctx.waterMaterial;
				}
				
				// sometimes a datapoint will be multiple blocks tall,
				// in that case we just want to drop the top by 1
				blockHeight -= 1;
				if (blockHeight == 0)
				{
					// this block was entirely removed, just color the block below it
					ignoreNonSolidBlock = true;
					
					
					if (isSnowLayer)
					{
						// snow is a special case where it should always tint the block
						// below it, if not done grass will appear as gray
						int snowColor = rawvkGetBlockColor(ctx, levelWrapper, mutableBlockPos, biome, fullDataSource, block);
						colorToApplyToNextBlock = ColorUtil.setAlpha(snowColor, 255);
					}
					else //if (isWaterSurfaceReplacement)
					{
						// plain water color for the water below (no lily pad green tint)
						int waterColor = rawvkGetBlockColor(ctx, levelWrapper, mutableBlockPos, biome, fullDataSource, block);
						colorToApplyToNextBlock = waterColor;
					}
				}
			}
			
			if (ignoreNonSolidBlock)
			{
				int ignoredColor = rawvkGetBlockColor(ctx, levelWrapper, mutableBlockPos, biome, fullDataSource, block);
				int ignoredAlpha = ColorUtil.getAlpha(ignoredColor);
				
				// water surface replacements already tinted the water below
				if (colorBelowWithAvoidedBlocks && !isWaterSurfaceReplacement)
				{
					// don't transfer the color when alpha is 0
					// this prevents issues if grass is transparent
					if (ignoredAlpha != 0)
					{
						colorToApplyToNextBlock = ColorUtil.setAlpha(ignoredColor, 255);
					}
				}
				
				// Don't transfer the lighting when alpha is 0
				// (the block below should have its own lighting).
				if (ignoredAlpha != 0)
				{
					// Lighting is transferred even when "colorBelowWithAvoidedBlocks"
					// is false, since otherwise the blocks underneath may have a light value of "0"
					// which makes things look darker than they should.
					// This can specifically manifest as grid lines on LOD borders
					// (not entire sure why grid lines on LOD borders, maybe it has to do with the fact that those LODs aren't occluded?).
					skylightToApplyToNextBlock = skyLight;
					blocklightToApplyToNextBlock = blockLight;
				}
				
				
				// if this is the bottom datapoint
				// save it so lighting appears properly for floating
				// islands over the void
				if (fullDataIndex == fullColumnData.size() - 1)
				{
					setVoidAir(
						renderColumnData, renderDataIndex,
						bottomY, blockHeight,
						skyLight, blockLight
					);
				}
				
				// skip this non-colliding block
				continue;
			}
			
			
			int color;
			// use the override values if necessary
			if (colorToApplyToNextBlock == -1)
			{
				// use this block's color
				// waterlogged models are drawn inside water
				IBlockStateWrapper colorBlock = (drawnAsModel && (blockFlags & F_WATERLOGGED) != 0) ? water : block;
				color = rawvkGetBlockColor(ctx, levelWrapper, mutableBlockPos, biome, fullDataSource, colorBlock);
				
				// use the skylight override if present
				if (skylightToApplyToNextBlock != -1)
				{
					skyLight = skylightToApplyToNextBlock;
					// remove the override so we don't accidentally override the next datapoint
					skylightToApplyToNextBlock = -1;
				}
				
				if (blocklightToApplyToNextBlock != -1)
				{
					blockLight = blocklightToApplyToNextBlock;
					blocklightToApplyToNextBlock = -1;
				}
			}
			else
			{
				// use the previous block's info as available
				
				color = colorToApplyToNextBlock;
				colorToApplyToNextBlock = -1;
				
				// use the skylight override if present
				if (skylightToApplyToNextBlock != -1)
				{
					skyLight = skylightToApplyToNextBlock;
					// remove the override so we don't accidentally override the next datapoint
					skylightToApplyToNextBlock = -1;
				}
				
				if (blocklightToApplyToNextBlock != -1)
				{
					blockLight = blocklightToApplyToNextBlock;
					blocklightToApplyToNextBlock = -1;
				}
			}
			
			// models aren't lit from the side by the sky light pass
			if (skyLight == LodUtil.MIN_MC_LIGHT
				&& isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn))
			{
				skyLight = getSideSkyLight(fullDataSource, block, blockX, blockZ, topY - 1);
			}
			
			
			
			//=============================//
			// merge same-colored adjacent //
			//=============================//
			
			// check if they share a top-bottom face and if they have same color
			if (color == lastColor 
				&& bottomY + blockHeight == lastBottom  
				&& renderDataIndex > 0
				&& canMergeBlocksCached(ctx, blockCacheId, block, lastBlockCacheId, lastBlock, modelsInThisColumn))
			{
				//replace the previous block with new bottom
				long columnData = renderColumnData.get(renderDataIndex - 1);
				columnData = RenderDataPointUtil.setYMin(columnData, bottomY);
				renderColumnData.set(renderDataIndex - 1, columnData);
			}
			else
			{
				// add the block
				isColumnVoid = false;
				long columnData = RenderDataPointUtil.createDataPoint(bottomY + blockHeight, bottomY, color, skyLight, blockLight, blockMaterial);
				renderColumnData.set(renderDataIndex, columnData);
				renderDataIndex++;
			}
			lastBottom = bottomY;
			lastColor = color;
			lastBlock = block;
			lastBlockCacheId = blockCacheId;
			lastBlockFlags = blockFlags;
			lastBlockMaterial = blockMaterial;
			airAfterLastBlock = false;
			
			if (isDrawnAsModelCached(ctx, blockCacheId, block, modelsInThisColumn) && !block.isFaceFull(EDhDirection.DOWN))
			{
				skylightToApplyToNextBlock = skyLight;
				blocklightToApplyToNextBlock = blockLight;
			}
		}
		
		
		if (isColumnVoid)
		{
			renderColumnData.set(0, RenderDataPointUtil.EMPTY_DATA);
		}
	}
	
	/**
	 * Necessary to handle adjacent sky/block lighting
	 * over the void.
	 */
	private static void setVoidAir(
		ColumnRenderView renderColumnData, int renderDataIndex,
		int bottomY, int blockHeight,
		int skyLight, int blockLight)
	{
		// get the last render point (if present)
		long lastDatapoint = RenderDataPointUtil.EMPTY_DATA;
		if (renderDataIndex > 0)
		{
			lastDatapoint = renderColumnData.get(renderDataIndex - 1);
		}
		
		// Get the max y position from the previous render data point's bottom Y.
		// This is necessary for lighting to appear correctly for adjacent air data points over the void.
		int maxY = (bottomY + blockHeight);
		if (lastDatapoint != RenderDataPointUtil.EMPTY_DATA)
		{
			maxY = RenderDataPointUtil.getYMin(lastDatapoint);
		}
		
		long columnData = RenderDataPointUtil.createDataPoint(
			maxY, 0, // min Y since this datapoint should go all the way down to the void
			ColorUtil.INVISIBLE, skyLight, blockLight,
			// use air's material since this datapoint shouldn't be rendered, 
			// it's only present to handle sky/block lighting
			EDhApiBlockMaterial.AIR.index);
		renderColumnData.setVoid(columnData);
	}
	
	//endregion
	
	
	
}
