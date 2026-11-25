/*
 * Copyright (c) Mekanism contributors
 * SPDX-License-Identifier: LGPL-2.1-only
 */

package mekanism.shim.neoforged.neoforge.client.extensions;

import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.util.context.ContextMap;

/**
 * Mekanism shim: Subset of NeoForge's {@code UnbakedModelExtension}, injected into {@link UnbakedModel}.
 * <p>
 * Unlike NeoForge's, it doesn't extend {@link ResolvableModel}: {@link #resolveDependencies} would then override vanilla's method and keep its name,
 * and the NeoForge shims of other ports inject the same default into {@link UnbakedModel}, so models that don't implement it themselves (e.g.
 * Create's) would throw {@link IncompatibleClassChangeError} ("Conflicting default methods"). As a method of this interface only, it is renamed to
 * {@code mekanism$resolveDependencies} on Fabric like the other injected methods (docs/fabric-port-status.md, "Member prefixing").
 */
public interface UnbakedModelExtension {

    /**
     * Appends additional properties for this model to the builder.
     *
     * @apiNote Mekanism shim: Additional properties are only used by the model geometry that requests them.
     */
    default void fillAdditionalProperties(ContextMap.Builder propertiesBuilder) {
    }

    /**
     * Can be overridden to request the resolution of additional models.
     *
     * @apiNote Mekanism shim: Called by the loader backend when the model is discovered (NeoForge patches {@code ModelDiscovery}).
     */
    default void resolveDependencies(ResolvableModel.Resolver resolver) {
    }
}
