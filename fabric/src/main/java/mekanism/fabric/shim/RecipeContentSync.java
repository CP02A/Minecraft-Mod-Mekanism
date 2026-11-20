package mekanism.fabric.shim;

import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableMultimap;
import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import mekanism.fabric.mixin.hooks.RecipeMapAccessor;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;
import org.slf4j.Logger;

/**
 * Syncs the recipes of the types requested via {@link mekanism.shim.neoforged.neoforge.event.OnDatapackSyncEvent#sendRecipes} to clients, which then fire
 * {@link mekanism.shim.neoforged.neoforge.client.event.RecipesReceivedEvent} (like NeoForge's {@code RecipeContentPayload}).
 */
public final class RecipeContentSync {

    private static final Logger LOGGER = LogUtils.getLogger();

    private RecipeContentSync() {
    }

    public static void register() {
        PayloadTypeRegistry.clientboundPlay().registerLarge(Payload.TYPE, Payload.STREAM_CODEC, 64 * 1024 * 1024);
    }

    public static void send(ServerPlayer player, Set<RecipeType<?>> recipeTypes, Collection<RecipeHolder<?>> recipes) {
        if (ServerPlayNetworking.canSend(player, Payload.TYPE)) {
            ServerPlayNetworking.send(player, Payload.create(recipeTypes, recipes));
        }
    }

    /**
     * Creates a client side recipe map from the received recipes (NeoForge's {@code RecipeMap#createClient}).
     */
    public static RecipeMap createClientMap(List<RecipeHolder<?>> recipes) {
        ImmutableMultimap.Builder<RecipeType<?>, RecipeHolder<?>> byType = ImmutableMultimap.builder();
        ImmutableMap.Builder<ResourceKey<Recipe<?>>, RecipeHolder<?>> byKey = ImmutableMap.builder();
        for (RecipeHolder<?> recipe : recipes) {
            byType.put(recipe.value().getType(), recipe);
            byKey.put(recipe.id(), recipe);
        }
        return RecipeMapAccessor.mekanism$create(byType.build(), byKey.build());
    }

    public record Payload(Set<RecipeType<?>> recipeTypes, List<RecipeHolder<?>> recipes) implements CustomPacketPayload {

        public static final Type<Payload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("mekanism_shim", "recipe_content"));
        /**
         * Unlike NeoForge, Fabric mods never expect their recipes to be sent over the network (vanilla stopped syncing recipes), so the stream codecs of
         * other mods' crafting/smelting recipes may be broken or asymmetric. To keep one bad recipe from failing the whole payload (and disconnecting the
         * client), each recipe is encoded into its own length-prefixed chunk, and recipes that fail to encode or decode are skipped and logged.
         */
        private static final StreamCodec<RegistryFriendlyByteBuf, List<RecipeHolder<?>>> RECIPES_CODEC = StreamCodec.of(
              Payload::encodeRecipes, Payload::decodeRecipes
        );
        public static final StreamCodec<RegistryFriendlyByteBuf, Payload> STREAM_CODEC = StreamCodec.composite(
              ByteBufCodecs.registry(Registries.RECIPE_TYPE).apply(ByteBufCodecs.collection(HashSet::new)), Payload::recipeTypes,
              RECIPES_CODEC, Payload::recipes,
              Payload::new
        );

        private static void encodeRecipes(RegistryFriendlyByteBuf buffer, List<RecipeHolder<?>> recipes) {
            List<RecipeHolder<?>> written = new ArrayList<>(recipes.size());
            List<byte[]> encoded = new ArrayList<>(recipes.size());
            for (RecipeHolder<?> recipe : recipes) {
                ByteBuf raw = Unpooled.buffer();
                try {
                    RecipeHolder.STREAM_CODEC.encode(new RegistryFriendlyByteBuf(raw, buffer.registryAccess()), recipe);
                    byte[] bytes = new byte[raw.readableBytes()];
                    raw.readBytes(bytes);
                    written.add(recipe);
                    encoded.add(bytes);
                } catch (Exception e) {
                    LOGGER.warn("Skipping syncing recipe {} ({}) to clients as it failed to encode", recipe.id().identifier(), recipe.value().getClass().getName(), e);
                } finally {
                    raw.release();
                }
            }
            buffer.writeVarInt(encoded.size());
            for (int i = 0; i < encoded.size(); i++) {
                ResourceKey.streamCodec(Registries.RECIPE).encode(buffer, written.get(i).id());
                buffer.writeByteArray(encoded.get(i));
            }
        }

        private static List<RecipeHolder<?>> decodeRecipes(RegistryFriendlyByteBuf buffer) {
            int count = buffer.readVarInt();
            List<RecipeHolder<?>> recipes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                ResourceKey<Recipe<?>> id = ResourceKey.streamCodec(Registries.RECIPE).decode(buffer);
                ByteBuf raw = Unpooled.wrappedBuffer(buffer.readByteArray());
                try {
                    RecipeHolder<?> recipe = RecipeHolder.STREAM_CODEC.decode(new RegistryFriendlyByteBuf(raw, buffer.registryAccess()));
                    if (raw.isReadable()) {
                        LOGGER.warn("Skipping synced recipe {} as {} bytes were left over after decoding it", id.identifier(), raw.readableBytes());
                    } else {
                        recipes.add(recipe);
                    }
                } catch (Exception e) {
                    LOGGER.warn("Skipping synced recipe {} as it failed to decode", id.identifier(), e);
                } finally {
                    raw.release();
                }
            }
            return recipes;
        }

        static Payload create(Set<RecipeType<?>> recipeTypes, Collection<RecipeHolder<?>> recipes) {
            Set<RecipeType<?>> types = Set.copyOf(recipeTypes);
            if (types.isEmpty()) {
                return new Payload(types, List.of());
            }
            return new Payload(types, recipes.stream().filter(holder -> types.contains(holder.value().getType())).toList());
        }

        @Override
        public Type<Payload> type() {
            return TYPE;
        }
    }
}
