package mekanism.fabric.shim;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Bridges NeoForge's item extension hooks to the equivalent {@code FabricItem} methods of Fabric API: {@code IItemExtension#shouldCauseReequipAnimation}
 * (Fabric only asks when the components or count of the held stack changed, vanilla always plays the animation when the item changed) and
 * {@code IItemExtension#shouldCauseBlockBreakReset}.
 * <p>
 * Not a mixin into {@link Item}: other ports' shims (e.g. AE2's) bridge the same hooks, and Mixin would keep only one mod's {@code FabricItem} methods
 * on {@link Item}. Instead, the member prefixing (fabric/member-prefix.gradle, docs/fabric-port-status.md) generates the {@code FabricItem} method in each
 * of Mekanism's items that override the NeoForge hook, calling the method of the same name here.
 */
public final class ItemHookBridges {

    private ItemHookBridges() {
    }

    public static boolean allowComponentsUpdateAnimation(Item item, Player player, InteractionHand hand, ItemStack oldStack, ItemStack newStack) {
        //Note: The selected slot didn't change, as Fabric only calls this when the item in the hand stayed the same
        return item.shouldCauseReequipAnimation(oldStack, newStack, false);
    }

    public static boolean allowContinuingBlockBreaking(Item item, Player player, ItemStack oldStack, ItemStack newStack) {
        return !item.shouldCauseBlockBreakReset(oldStack, newStack);
    }
}
