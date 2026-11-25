package mekanism.fabric.mixin.client;

import mekanism.fabric.shim.client.LevelAwareBlockStateModel;
import mekanism.shim.neoforged.neoforge.client.model.DynamicBlockStateModel;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Makes Fabric's renderer pass the level to NeoForge's level aware {@code collectParts} (model data), see {@link LevelAwareBlockStateModel}.
 * <p>
 * Applied to Mekanism's own {@link DynamicBlockStateModel} (every Mekanism model that overrides the level aware {@code collectParts} implements it), not
 * to vanilla's {@code BlockStateModel}: another port adding its own {@code emitQuads} default to {@code BlockStateModel} (AE2's did) would give every
 * block state model two conflicting default {@code emitQuads} and rendering would fail with an {@code IncompatibleClassChangeError}.
 */
@Mixin(DynamicBlockStateModel.class)
public interface BlockStateModelMixin extends LevelAwareBlockStateModel {
}
