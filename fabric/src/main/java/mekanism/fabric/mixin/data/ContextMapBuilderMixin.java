package mekanism.fabric.mixin.data;

import com.google.common.collect.Sets;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import java.util.Set;
import mekanism.shim.neoforged.neoforge.common.loot.NeoForgeLootContextParams;
import net.minecraft.util.context.ContextKey;
import net.minecraft.util.context.ContextMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Lets the loot context params NeoForge registers (through {@code RegisterLootContextParamsEvent}) be used in any param set, as on NeoForge.
 * Mekanism adds {@link NeoForgeLootContextParams#QUERIED_STACK} to the {@code CONTAINER_PROCESS} context it builds to look up the burn time of
 * a fuel item (heat generator, fuel slots); vanilla rejects params a set doesn't list, which crashed the server as soon as a solid fuel like
 * charcoal was burned. Only our own param objects are added, so other loot contexts are unaffected.
 */
@Mixin(ContextMap.Builder.class)
public abstract class ContextMapBuilderMixin {

    @Unique
    private static final Set<ContextKey<?>> mekanism$PARAMS_ALLOWED_EVERYWHERE = Set.of(NeoForgeLootContextParams.QUERIED_STACK);

    @ModifyExpressionValue(method = "buildAndValidate", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/context/ContextKeySet;allowed()Ljava/util/Set;"),
          require = 1)
    private Set<ContextKey<?>> mekanism$allowNeoForgeParams(Set<ContextKey<?>> allowed) {
        return Sets.union(allowed, mekanism$PARAMS_ALLOWED_EVERYWHERE);
    }
}
