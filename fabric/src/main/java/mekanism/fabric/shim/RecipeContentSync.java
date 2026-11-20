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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import org.slf4j.Logger;

/**
 * Syncs the recipes of the types requested via {@link mekanism.shim.neoforged.neoforge.event.OnDatapackSyncEvent#sendRecipes} to clients, which then fire
 * {@link mekanism.shim.neoforged.neoforge.client.event.RecipesReceivedEvent} (like NeoForge's {@code RecipeContentPayload}).
 */
public final class RecipeContentSync {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final StreamCodec<ByteBuf, ResourceKey<Recipe<?>>> RECIPE_ID_CODEC = ResourceKey.streamCodec(Registries.RECIPE);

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

    /**
     * Unlike NeoForge, Fabric doesn't sync the raw ids of the recipe type and recipe serializer registries (vanilla stopped syncing recipes), so a client with
     * extra mods (for example client side recipe viewer addons) can have different raw ids than the server. Recipe types and serializers are therefore written
     * by name instead of using {@link RecipeHolder#STREAM_CODEC}. Additionally, as Fabric mods never expect their recipes to be sent over the network, their
     * stream codecs may be broken; so each recipe is encoded into its own length-prefixed chunk, and recipes that fail to encode or decode are skipped and
     * logged instead of failing the entire payload (and disconnecting the client).
     */
    public record Payload(Set<RecipeType<?>> recipeTypes, List<RecipeHolder<?>> recipes) implements CustomPacketPayload {

        public static final Type<Payload> TYPE = new Type<>(Identifier.fromNamespaceAndPath("mekanism_shim", "recipe_content"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Payload> STREAM_CODEC = StreamCodec.of((buffer, payload) -> payload.write(buffer), Payload::read);

        static Payload create(Set<RecipeType<?>> recipeTypes, Collection<RecipeHolder<?>> recipes) {
            Set<RecipeType<?>> types = Set.copyOf(recipeTypes);
            if (types.isEmpty()) {
                return new Payload(types, List.of());
            }
            return new Payload(types, recipes.stream().filter(holder -> types.contains(holder.value().getType())).toList());
        }

        private void write(RegistryFriendlyByteBuf buffer) {
            buffer.writeVarInt(recipeTypes.size());
            for (RecipeType<?> recipeType : recipeTypes) {
                buffer.writeIdentifier(BuiltInRegistries.RECIPE_TYPE.getKey(recipeType));
            }
            List<RecipeHolder<?>> written = new ArrayList<>(recipes.size());
            List<Identifier> serializers = new ArrayList<>(recipes.size());
            List<byte[]> encoded = new ArrayList<>(recipes.size());
            for (RecipeHolder<?> recipe : recipes) {
                ByteBuf raw = Unpooled.buffer();
                try {
                    Identifier serializer = BuiltInRegistries.RECIPE_SERIALIZER.getKey(recipe.value().getSerializer());
                    if (serializer == null) {
                        LOGGER.warn("Skipping syncing recipe {} ({}) to clients as its serializer is not registered", recipe.id().identifier(),
                              recipe.value().getClass().getName());
                        continue;
                    }
                    encodeRecipe(recipe.value().getSerializer(), new RegistryFriendlyByteBuf(raw, buffer.registryAccess()), recipe.value());
                    byte[] bytes = new byte[raw.readableBytes()];
                    raw.readBytes(bytes);
                    written.add(recipe);
                    serializers.add(serializer);
                    encoded.add(bytes);
                } catch (Exception e) {
                    LOGGER.warn("Skipping syncing recipe {} ({}) to clients as it failed to encode", recipe.id().identifier(), recipe.value().getClass().getName(), e);
                } finally {
                    raw.release();
                }
            }
            buffer.writeVarInt(encoded.size());
            for (int i = 0; i < encoded.size(); i++) {
                RECIPE_ID_CODEC.encode(buffer, written.get(i).id());
                buffer.writeIdentifier(serializers.get(i));
                buffer.writeByteArray(encoded.get(i));
            }
        }

        @SuppressWarnings("unchecked")
        private static <RECIPE extends Recipe<?>> void encodeRecipe(RecipeSerializer<RECIPE> serializer, RegistryFriendlyByteBuf buffer, Recipe<?> recipe) {
            serializer.streamCodec().encode(buffer, (RECIPE) recipe);
        }

        private static Payload read(RegistryFriendlyByteBuf buffer) {
            int typeCount = buffer.readVarInt();
            Set<RecipeType<?>> recipeTypes = new HashSet<>(typeCount);
            for (int i = 0; i < typeCount; i++) {
                Identifier typeId = buffer.readIdentifier();
                BuiltInRegistries.RECIPE_TYPE.getOptional(typeId).ifPresentOrElse(recipeTypes::add,
                      () -> LOGGER.warn("Ignoring unknown synced recipe type {}", typeId));
            }
            int count = buffer.readVarInt();
            List<RecipeHolder<?>> recipes = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                ResourceKey<Recipe<?>> id = RECIPE_ID_CODEC.decode(buffer);
                Identifier serializerId = buffer.readIdentifier();
                ByteBuf raw = Unpooled.wrappedBuffer(buffer.readByteArray());
                try {
                    RecipeSerializer<?> serializer = BuiltInRegistries.RECIPE_SERIALIZER.getValue(serializerId);
                    if (serializer == null) {
                        LOGGER.warn("Skipping synced recipe {} as its serializer {} is not present on the client", id.identifier(), serializerId);
                        continue;
                    }
                    Recipe<?> recipe = serializer.streamCodec().decode(new RegistryFriendlyByteBuf(raw, buffer.registryAccess()));
                    if (raw.isReadable()) {
                        LOGGER.warn("Skipping synced recipe {} as {} bytes were left over after decoding it", id.identifier(), raw.readableBytes());
                    } else {
                        recipes.add(new RecipeHolder<>(id, recipe));
                    }
                } catch (Exception e) {
                    LOGGER.warn("Skipping synced recipe {} as it failed to decode", id.identifier(), e);
                } finally {
                    raw.release();
                }
            }
            return new Payload(recipeTypes, recipes);
        }

        @Override
        public Type<Payload> type() {
            return TYPE;
        }
    }
}
