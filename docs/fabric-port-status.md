# Fabric port status (branch `multiloader-fabric`)

## Architecture
- `shim/`: Fabric-only implementation of the NeoForge APIs Mekanism uses (copied from NeoForge, LGPL-2.1), relocated from `net.neoforged.*`
  to `mekanism.shim.neoforged.*` (same sub-packages) so it can't clash with another mod's NeoForge shim or Sinytra Connector's NeoForge
  classes. Its libraries (NeoForge's event bus, typetools, maven-artifact) are shaded into the shim jar by the Shadow plugin and relocated to
  `mekanism.shim.neoforged.bus`, `mekanism.shim.lib.typetools` and `mekanism.shim.lib.maven`; `:fabric` consumes that jar (also for
  compiling) and nests it. The shared code keeps NeoForge's real packages (the NeoForge build is unchanged): `:fabric`'s `sync*Sources` tasks
  rewrite the copied sources' references to the classes the shim provides (`relocateShimReferences`, built from the shim's source tree);
  other `net.neoforged` classes keep their names (NeoForge's config API: `net.neoforged.fml.config.*`, `ModConfigSpec`, `TranslatableEnum`
  and `ConfigurationScreen`, which Forge Config API Port provides). `fabric/src` uses the relocated names directly.
  Loader specifics go through ServiceLoader backends in `mekanism.shim.neoforged.neoforge.shim` (`ShimServices`).
- `common/src`: the shared sources and resources (and the generated data), compiled by both `:neoforge` and `:fabric` (see docs/multiloader.md).
  Loader specific classes have the same name in `neoforge/src` and `fabric/src` (`VirtualRecipeBookComponent`, `BlockPlasticFenceGate`).
- `fabric/`: compiles `common/src/{api,main}/java` (and the modules, see Working) against the shim.
  - `mekanism/fabric/shim/`: backends (transactions, registries, network, attachments, data maps, biome modifiers),
    `ShimModLoader` (constructs mods from the `mekanism_shim` / `mekanism_shim_client` entrypoints and fires the mod bus events),
    `GameEventBridge` (Fabric events -> NeoForge game events), `ServerHooks` (server side hooks called from mixins), `RecipeContentSync`
    (`OnDatapackSyncEvent#sendRecipes` / `RecipesReceivedEvent`), `AdvancedMenuOpening` (menu extra data from
    `IMenuProviderExtension#writeClientSideData` passed to `IContainerFactory`), `transfer/` (NeoForge item/fluid/energy block and item
    capabilities <-> Fabric Transfer API and Team Reborn Energy, `ItemAccess` <-> `ContainerItemContext`).
  - `mekanism/fabric/shim/client/`: `ClientShimLoader` (client registration events -> Fabric client APIs), `FabricClientBackend`,
    `BlockStateModelBridge` (NeoForge custom blockstate models), `ModelPropertiesBridge` (root transform, part visibility; passed to geometries
    by `bakeTopGeometry` callers), NeoForge's `neoforge:fluid_container` (with its unlit render pipelines and `item_unlit` shader) and
    `neoforge:trimmed_armor` item models, `ClientGameEventBridge` (client tick, entity join, recipe sync, HUD layer, custom geometry and menu
    screen events), `BlockOutlineBridge` (custom block outline renderers, tracked by identity as vanilla's `BlockOutlineRenderState` can't hold
    them), `LevelAwareBlockStateModel` (Fabric's `emitQuads` uses NeoForge's level aware `collectParts`, i.e. model data), NeoForge's
    `ModelDataManager` (per client level, snapshotted per meshing region by `RenderRegionCacheMixin`), `ItemLayerFaceData` (item layer
    `neoforge_data` light emission).
  - `mekanism/fabric/mixin/`: `data/` (NeoForge ingredient/holder set/conditions formats), `hooks/` (server and common hooks: block entity
    lifecycle, capability invalidation, ticks, damage, fall, jump, attributes, break speed, crafting, menus, recipe book settings, chunk tickets,
    datapack registry callbacks and default keys, `ItemUseHooks` and the extension hooks in the table below), `client/` (level/login events,
    input, fog, arm, sound, block outlines, NeoForge's model `loader`/`transform`/`visibility`/`neoforge_data` json keys, model baking/atlas/fluid
    model/particle/tint events, recipe book search, water tint, fluid overlay), and generated `shim/` (interface injection + enum extensions).
- `fabric/gen_fabric_glue.py <merged MC jar>`: regenerates the access widener, injected interfaces and shim mixins. Re-run after changing ATs
  (including `fabric/fabric-accesstransformer.cfg`), `shim-injected-interfaces.json` or `enumextensions.json`.
- `fabric/check_injected_interfaces.py` (`./gradlew :fabric:checkInjectedInterfaces`, part of `check`): finds injected default methods that
  conflict at runtime (IncompatibleClassChangeError/IllegalAccessError) between the shim's interfaces and those of Fabric API, the other mods on
  the compile classpath (`loom:injected_interfaces` and class tweaker `inject-interface`s, incl. nested jars) or vanilla, taking the mixins into
  account. Conflicts are resolved by a mixin implementing the method on the class (`TooltipFlagDefaultMixin`, `ItemStackDefaultMixin`).

## Verification
- `./gradlew :neoforge:build :neoforge:runGameTestServer`: 72 tests pass.
- `./gradlew :fabric:build` passes fully, including Loom's `validateAccessWidener` (`gen_fabric_glue.py` expands AT wildcards, normalizes dotted
  descriptors and skips members that don't exist in vanilla, such as signatures changed by NeoForge's patches) and `checkInjectedInterfaces`
  (0 conflicting default methods; needs Python 3 as `python` or `$PYTHON`).
- `./gradlew :fabric:runGameTestServer`: 88 tests pass (`fabric/src/gametest`):
  - `TransferBridgeTests`, `InteropTests`: Fabric Transfer API and Team Reborn Energy interop (blocks and items, both directions), machine
    processing, ore gen.
  - `TransmitterTests`: cables, transporters and pipes connecting to cubes, machines, tanks and chests placed after them; energy flow.
  - `ServerHookTests`: forced chunk persistence, ticket level/passenger tick events, FinalizeSpawnEvent cancellation, SpawnPlacementCheck,
    existing creative tabs, tooltip appenders, grindstone merging.
  - `GameplayTests`: dynamic tank, induction matrix, thermal evaporation, boiler, SPS, chemicals through tubes, digital miner, QIO, teleporter,
    cardboard box, configurator, bounding blocks, block entity/item persistence, configs.
  - `ExtensionHookTests`, `HookCallSiteTests`: the extension hooks in the table below (explosion resistance, pick block, fluid light, ore
    experience, piglin currency, powder snow, electric bow flame and enchantment support, robit damage and removal, obsidian TNT ignition,
    destroyed item drops, MekaSuit glide energy, robit skin registry default).
  - `GeneratorsTests`, `AdditionsToolsTests`: generators produce energy, fusion/fission/turbine form, path type of formed casings, meltdown;
    baby mobs (biome and structure spawns), modifiers in the `mekanism_shim` registries, plastic fence gate and beacon colors, paxel, FinalizeSpawnEvent.
  - `InjectedInterfaceTests`: formerly conflicting injected defaults.
  - `LookingAtTests` (8): the server data providers of Jade (its block data request handler), The One Probe (its probe info builder, with a
    probe) and WTHIT for energy cubes, fluid and chemical tanks and a formed dynamic tank (multiblock contents from a casing), checking the
    synced energy/fluid/chemical elements after a network round trip.
  - `ComputerCraftTests` (7, CC: Tweaked is only in this run and the client run, via `fabric.addMods`): peripherals of an energy cube, an
    enrichment chamber, fluid and chemical tanks, an induction port, a fission reactor logic adapter and digital miner bounding blocks found
    through CC's `PeripheralLookup`; types, method calls (energy, redstone mode getter/setter, Lua errors) and item/fluid/chemical conversion;
    a computer running a ROM autorun Lua script that uses an energy cube and the `mekanismFilterHelper` API.
- `./gradlew :fabric:runGameTestClient` (`MekanismClientTests`, `GameplayClientTests`, `GeneratorsClientTests`): loads a world, checks
  model/atlas/fluid model events, recipe book settings and recipe sync, opens machine and generator GUIs and changes side config (checked on the
  server), opens Mekanism's recipe book, renders fluid tanks and buckets, emissive item layers and connected transmitters (model data checked
  against the server and the ModelDataManager), composite and trimmed armor models, the armor layer, tooltips, chunk update tags (fluid tank
  scale) and a portable teleporter frequency. `JeiClientTests` (JEI is only on the client runs' classpath, via `fabric.addMods`): Mekanism's and
  Generators' plugins, the chemical ingredient type, recipe categories and recipes (fluid slots), catalysts, item subtypes, exclusion areas,
  ghost ingredient and recipe transfer handlers, `ScreenEvent.Opening` marking a GUI as switching to JEI, and screenshots of JEI's recipe view.
  `LookingAtClientTests`: the Jade, WTHIT and TOP client registrations (tooltip renderers, configs, bounding block redirection, element
  factories), and an energy cube's server synced energy in Jade's and WTHIT's overlays (screenshots, TOP's overlay shows as well).
  `TransporterRenderClientTests`: items in logistical transporters (stack clusters, facing and lighting) from all four sides, close up, wide
  and diagonally (screenshots only).
  Screenshots in `fabric/runs/gametestclient/screenshots`.
  The user's real keyboard and mouse can't disturb the run: Fabric's client game test API already drops real key, text, mouse, scroll, drop and
  window focus/enter/resize events (only the tests' TestInput, which calls the keyboard/mouse handlers directly, gets through), keeps the window
  focused (no pause on focus loss) and never grabs the cursor. The test mod's `MouseHandlerMixin` (gametest source set, client only) also stops
  `MouseHandler#resyncMousePosition` from replacing the simulated cursor position with the real one. `InputIsolationClientTests` pushes real
  key/mouse/wheel/text/focus events into SDL's queue and checks they are polled but ignored, while TestInput still walks, turns, scrolls, types and
  opens the pause menu.
- `./gradlew :fabric:runServer`: the dedicated server boots (`fabric/runs/server/eula.txt` is gitignored and must be created locally).

## Working
- Server boots with all Mekanism content. Generators, Additions and Tools are separate Fabric mods (`generators`/`additions`/`tools` source sets
  in `:fabric`, compiled from `common/src/<module>` with per module overrides in `fabric/src/<module>`, own jars via `<module>Jar`). No defense
  module exists in this repo; datagen stays NeoForge-only.
- Recipes, tags, conditions, data maps, biome modifiers (all but climate/special effects; `BiomeModifierBridge`, server configs load before
  Fabric's biome modification) and structure modifiers (`StructureMixin`) load. All shim registries, including these two datapack registries,
  are in the `mekanism_shim` namespace (other mods' NeoForge shims may register the `neoforge:` ones, and duplicates crash), so modifiers live in
  `data/<namespace>/mekanism_shim/{biome,structure}_modifier/`: the Fabric build's resource processing moves Mekanism's generated
  `data/<namespace>/neoforge/{biome,structure}_modifier/` files there (NeoForge resources/datagen unchanged); serializer type ids such as
  `neoforge:add_features` are unchanged. Datapacks using NeoForge's layout (`neoforge/biome_modifier`) don't apply on Fabric. Datapack registries get their `RegistryBuilder` bake callbacks
  and default key (`ShimBackend.addDatapackRegistry` -> `RegistryLoadTaskMixin` creates a `DefaultedMappedRegistry`; robit skins).
  The shim's own Fabric payloads (`advanced_open_screen`, `recipe_content`, `sync_data_maps`), reload listeners (`data_maps`, client
  `obj_loader`), biome modification (`biome_modifiers`), entries in vanilla registries (attributes `swim_speed`/`creative_flight`/
  `gliding_flight`, ticket types `entity`/`entity_with_natural_spawning`, slot displays `fluid`/`fluid_stack`/`fluid_tag`) and render pipeline
  locations use `mekanism_shim:` ids too (OIT pipeline sets: `mekanism_shim_` suffixes); translation keys stay NeoForge's (`neoforge.swim_speed`,
  English names in `assets/mekanism_shim/lang`). Data format ids (serializer/condition/ingredient/holder set/model loader/item model ids,
  `neoforge:core/item_unlit` shader, `data/neoforge/data_maps`) keep NeoForge's names.
- Item/fluid interop with the Fabric Transfer API and energy interop with Team Reborn Energy (1:1, bundled jar-in-jar), blocks and items, both
  directions.
- Forced chunks of Mekanism's chunk loaders persist and are validated on load; ChunkTicketLevelUpdatedEvent, RegisterSpawnPlacementsEvent,
  server/passenger EntityTickEvents, FinalizeSpawnEvent cancellation, SpawnPlacementCheck, BuildCreativeModeTabContentsEvent and NeoForge's
  tooltip appenders (`ItemStackTooltipMixin`, after vanilla's component tooltips) work. Block friction, beacon colors, `isDamageable`,
  `shouldCauseReequipAnimation` and `shouldCauseBlockBreakReset` are honored.
- Equipment attribute modifiers from ItemAttributeModifierEvent apply (`ItemStackMixin` now targets both `forEachModifier` overloads, it used
  to target only the first), so the MekaSuit's and free runners' conditional attributes work.
- Main module multiblocks, chemicals in tubes, digital miner, QIO, teleporters, cardboard box, configurator, bounding block drops, persistence,
  configs, item-held GUIs (portable teleporter) and their packets.
- Client: joins a world and renders Mekanism blocks and items (custom energy cube model, NeoForge composite/OBJ loaders, model data and part
  visibility, fluid containers, emissive layers); model baking/atlas/fluid model/particle/tint/render pipeline events; machine GUIs with NeoForge
  menu extra data and side config; Mekanism's recipe book with saved/synced settings; synced recipes; EntityRenderersEvent.AddLayers.
- Logistical transporter items (shared code, so NeoForge gets the same changes; `RenderLogisticalTransporter`, `LogisticalTransporterBase`):
  - Rendering: stacks render as clusters like dropped items (vanilla's copy counts and spread), with the offset copies stacked towards the
    viewer so they show on top. Items turn continuously around the y axis to face the camera, but keep the unrotated normals so they are lit
    the same from every side (east/west facing items were much darker otherwise). Stacks of the same item, color and progress render once, with
    the largest of their sizes.
  - Smooth handoff between transporters: a stack moving into a transporter that hasn't ticked yet is still moved again that tick (like
    upstream: skipping that move slowed transport down and broke NeoForge's `shorterDestinationRemoved` timing). The client hides the resulting
    jump: `LogisticalTransporterBase#addSyncedStack` compares a newly synced stack with where the client rendered it in the previous transporter
    (still in transit there, or just removed) and renders it with a lag (`TransporterStack#getRenderLag`) that shrinks to zero over a few ticks,
    at most half a step per tick faster or slower; server movement and packets are unchanged (`TransporterRenderClientTests` asserts no snap
    either way). If the next transporter already ticked (it only syncs the stack next tick), the client removal is held back a tick so
    the stack doesn't vanish. Client stacks move one step past the end of a transporter while waiting for the handoff (clamped in
    `TransporterUtils.getStackPosition`, so no overshoot and snap back), and a synced progress of 0 is no longer bumped to 5 in
    `TransporterStack.STREAM_CODEC`.
- JEI (31.17.0.109): the integration's sources are shared in `common/src/integration/jei/<module>` (also compiled by `:neoforge`) and compiled
  into the `jei`/`<module>Jei` source sets with the Fabric `JeiFluidHelper` (`src/jei`; converts Mekanism's fluid stacks to JEI's Fabric fluid
  ingredients, and resolves NeoForge's fluid slot displays itself as JEI's Fabric fluid helper can't), packaged into the module jars and
  registered through `jei_mod_plugin` entrypoints (`MekanismFabricJeiPlugin` registers the screen hooks, using the shim's `ScreenEvent.Opening`).
  All categories, catalysts, transfer handlers, GUI handlers, subtypes and aliases. JEI on Fabric only sees crafting recipes whose serializer is registered with Fabric's
  `RecipeSynchronization` (JEI registers the `minecraft` ones), so `MekanismShimMod`/`ToolsShimMod` register `mek_data`, the special recipes and `paxel`. Mekanism's recipe book window opening mostly off-screen at
  small resolutions is shared code (`GuiRecipeBookWindowTab` places it below the GUI, unclamped), so not Fabric specific.
- Jade (26.3.5), The One Probe (26.3-16.0.2) and WTHIT (21.0.0): the integrations' sources are shared in `common/src/integration/{jade,
  the_one_probe,wthit}` (also compiled by `:neoforge`; TOP's IMC registration `MekanismTOPIntegration` stays in `neoforge/src`), compiled into
  the `integration{Jade,TheOneProbe,Wthit}` source sets and packaged into the main jar. Registered through the `jade` entrypoint, the
  `theoneprobe` entrypoint (`MekanismTOPPlugin` in `fabric/src/integration/the_one_probe`) and WTHIT's `wthit_plugins.json`; all three are
  `suggests` and in the dev runs/game tests (Modrinth maven). Energy, fluid and chemical elements, multiblock contents, robit energy, builtin
  energy/fluid line removal and bounding block redirection, unchanged from NeoForge. WTHIT refuses to start when `net.neoforged.fml.ModList`
  exists, which the relocated shim no longer provides.
- CC: Tweaked (1.121.0): the integration's sources are shared in `common/src/integration/computer_craft` (also compiled by `:neoforge`), compiled
  into the `integrationComputerCraft` source set and packaged into the main jar. `CCPeripheralCapability` is loader specific: CC's
  `PeripheralCapability` on NeoForge; on Fabric a shim block capability whose providing blocks (including the bounding block proxies) are
  registered with CC's `PeripheralLookup` at common setup, keeping Mekanism's capability resolvers. `MekanismComputerCraft` is constructed through
  the `mekanism:computercraft` entrypoint, which `MekanismShimMod` only loads when CC: Tweaked is present (NeoForge's `@Mod(depends)`). All
  computer integrated blocks (machines, multiblock ports, logic adapters), their methods, the Lua converters and the `mekanismFilterHelper` API;
  Mekanism queues no CC events. Only in the client and game test server runs, so the dedicated server and client game tests run without it.

## Extension hooks Mekanism overrides
Default methods of the shim's extension interfaces that Mekanism or its modules override, and where Fabric calls them (mixins in `mixin/hooks`
unless noted; the call sites are the ones of NeoForge's patches).

| Hook | Mekanism override(s) | Fabric status |
|---|---|---|
| Block `getExplosionResistance` | `BlockBase` (custom resistance), `BlockBounding` (main block's) | `ExplosionDamageCalculatorMixin`, tested |
| Block `onBlockExploded` | `BlockMekanism` (meltdowns) | `BlockBehaviourExplosionMixin` (`onExplosionHit`), tested (`GeneratorsTests` meltdown) |
| Block `getLightEmission` | `BlockFluidTank` (fluid light) | `BlockLightEngineMixin`, `LevelChunkLightMixin`, `LightCoordsUtilMixin` (render light), tested via render light |
| Block `getCloneItemStack` | `BlockMekanism` (block data), `BlockBounding` (main block) | `ServerGamePacketListenerImplMixin`, tested |
| Block `getExpDrop` | `BlockOre` | `BlockExperienceMixin` (`Block#dropResources`), tested |
| Block `onDestroyedByPlayer` | `BlockBounding` | `ServerPlayerGameModeDestroyMixin`/`MultiPlayerGameModeDestroyMixin`, tested |
| Block `getFriction`, `getBeaconColorMultiplier` | additions plastic blocks (beacon) | `EntityFrictionMixin` etc., `BeaconBlockEntityMixin`, tested |
| Block `getRelocability` | `BlockMekanism`, `BlockBounding` | NeoForge only API, nothing to call |
| Block `getPistonPushReaction` | `BlockMekanism` (immovable block entities) | not called; vanilla never pushes block entities |
| Block `rotate` (level aware) | `BlockMekanism` | NeoForge 26.3 has no call site either, nothing to call |
| Block `getBlockPathType` | `BlockBase` | `WalkNodeEvaluatorMixin`, tested |
| Block `shouldDisplayFluidOverlay` | `BlockTileGlass`, generators' laser focus matrix | `client.FluidRendererOverlayMixin` (OR-ed into the `LeavesBlock` check; Fabric API replaces the `HalfTransparentBlock` one), untested |
| Block `onCaughtFire` | additions' obsidian TNT | `TntBlockMixin`, `FireBlockIgnitionMixin`, `FlintAndSteelDispenseMixin`, tested |
| BlockEntity `handleUpdateTag`, `onDataPacket` | `TileEntityUpdateable` and most tiles (reduced update tag) | `LevelChunkUpdateTagMixin`, `client.ClientPacketListenerBlockEntityMixin`; chunk update tags tested by the client test (fluid tank scale), `onDataPacket` only exercised (Mekanism uses its own `PacketUpdateTile` at runtime) |
| BlockEntity `onLoad`, `onChunkUnloaded`, `getModelData` | various | already called |
| Item `onItemUseFirst`, `doesSneakBypassUse` | cardboard box, configurator, turbine blade | `ServerPlayerGameModeMixin`/`MultiPlayerGameModeMixin`, tested |
| Item `getEnchantmentLevel`, `getAllEnchantments` | Meka-Tool, MekaSuit (module enchantments), electric bow (flame) | `EnchantmentHelperMixin`, `EnchantmentsPredicateMixin` (server registries only), tested |
| Item `isPiglinCurrency` | refined glowstone ingot | `PiglinAiMixin`, tested |
| Item `canWalkOnPowderedSnow` | free runners, MekaSuit boots | `PowderSnowBlockMixin`, tested |
| Item `onDestroyed` (damage source) | QIO dashboard, robit, Meka-Tool, MekaSuit, block items | `ItemEntityMixin`, tested |
| Item `onGlideDamage` | MekaSuit | `LivingEntityGlideMixin`, tested; its `canGlideUsing` also accepts items whose slot modifiers give `GLIDING_FLIGHT` |
| Item `shouldCauseReequipAnimation`, `shouldCauseBlockBreakReset`, `isDamageable` | various | already called |
| Item `supportsEnchantment` | armor, tools, bow, flamethrower | `SupportsEnchantmentMixin` (enchanting table, `isPrimaryItemFor`), `AnvilMenuMixin`, `EnchantCommandMixin`, `EnchantRandomlyFunctionMixin`, tested |
| Item `canPerformAction` | configurator, Meka-Tool | still not called (only where the shim calls it); vanilla's tool behaviour is item class/tag based |
| Item `isNotReplaceableByPickAction` | Meka-Tool, MekaSuit | NeoForge 26.3 has no call site either, nothing to call |
| Entity `onRemovedFromLevel` | robit (chunk ticket while following) | Fabric's `ENTITY_UNLOAD` events (`GameEventBridge`), tested |
| LivingEntity `onDamageTaken` | robit (energy) | `LivingEntityMixin` (only when the damage was applied), tested |

## Not done yet
1. Integrations: JEI, Jade, The One Probe, WTHIT and CC: Tweaked are ported (see Working). The other integration source sets (`neoforge/src/integration/*`:
   crafttweaker, curios, emi, framedblocks, nerb, open_computers, projecte, recipe_stages) aren't compiled for Fabric. Main code only reaches them through optional
   services (null on Fabric) behind `MekanismHooks` mod loaded checks, and their plugins are discovered through NeoForge-only means, so nothing
   loads or crashes with or without the mods. Fabric 26.3 builds exist (Modrinth, 2026-11-11) for JEI, Jade, WTHIT, CC: Tweaked and The One
   Probe; not for EMI, Curios, CraftTweaker, FramedBlocks, ProjectE (or Trinkets/Accessories).
2. Interop: Mekanism chemicals have no Fabric equivalent (not exposed); `ItemAccess` can't distinguish a container item's main slot from
   overflow, so Fabric `ContainerItemContext` main slot insertions of a matching item may overflow; energy amounts are saturated to `int` per
   operation (NeoForge's `EnergyHandler`).
3. Server side:
   - NeoForge's server side canGlide checks only the entity's `GLIDING_FLIGHT` attribute. Fabric keeps vanilla's per item check, so the elytra
     unit's shift-to-disengage modifier doesn't apply.
   - Uncalled hooks: `canPerformAction`, `getPistonPushReaction` (see the table). The server's light engine runs off thread, where
     `Level#getBlockEntity` returns null (also on NeoForge), so a fluid tank's fluid light only spreads on the client.
   - MobSpawnEvent.PositionCheck is not fired (unused by Mekanism); FinalizeSpawnEvent has no spawner and fires inside `Mob#finalizeSpawn`;
     spawn cancellation is stored in the event (no `Mob#setSpawnCancelled`).
   - Biome modifier climate/special effect changes and attribute removals aren't applied (warned once); direct (unregistered) features/carvers
     can't be added through Fabric's API. Datapack registry add/clear callbacks aren't supported (Mekanism uses none).
   - Vanilla's attribute tooltips are used instead of NeoForge's `AttributeUtil` ones.
   - Not supported by the shim: tool modification events, enchantment level event, block drops experience, custom permission handlers,
     explosion events, BooleanAttribute/PercentageAttribute tooltip formatting.
4. Client side: RenderLevelStageEvent, ScreenEvent and tooltip events (RenderTooltipEvent, ItemTooltipEvent, ...) are not fired (Mekanism
   doesn't subscribe to them). Vanilla's `AbstractContainerScreen#extractSlot` doesn't call `renderSlotContents` (Mekanism's screens call it
   themselves). The `neoforge:conditional` model loader isn't ported. Only the light emission of NeoForge's `ExtraFaceData` is applied (vanilla's
   face baking has no colour/per face light/ambient occlusion support, `BakedQuad.MaterialInfo` has no AO flag). Client side EntityTickEvent for
   non-passengers isn't fired.
5. Test gaps: forced chunk persistence is tested via a codec round trip, not an actual server restart; `shouldDisplayFluidOverlay`,
   `onDataPacket`, respawn (Clone) and fog/arm events are wired but not asserted.

## Next steps
1. Expose chemicals to Fabric (e.g. a Fabric API lookup for Mekanism's chemical handlers).
2. Remove the `int` energy cap of the energy bridge.
3. Server side canGlide parity for the elytra unit; the remaining uncalled hooks (`canPerformAction`).
4. Client models: `ExtraFaceData` colour/AO and the `neoforge:conditional` model loader.
5. RenderLevelStage, Screen and tooltip events (unused by Mekanism) if other shim users need them.
6. Close the test gaps above.

## Isolation from other mods
Other mods can bundle their own NeoForge shim or run through Sinytra Connector, and Fabric Loader puts every mod on one class path (keeping one copy
of a nested jar per mod id), so nothing Mekanism ships may use names another mod could also use:
- Shim classes (`mekanism.shim.neoforged.*`) and the libraries shaded into the shim jar (event bus, typetools, maven-artifact, relocated
  under `mekanism.shim`) live in Mekanism-specific packages, in a nested jar with the mod id `mekanism_shim`. Only allowlisted real Fabric mods (Forge Config API Port,
  Team Reborn Energy) are nested under their own ids, which Fabric Loader dedupes against other mods' copies.
- Shim registries, payload ids and datapack folders use the `mekanism_shim:` namespace; mod content keeps its `mekanism:` (and module) ids.
  Service files (`mekanism.shim.neoforged.*`) and custom entrypoint keys (`mekanism_shim`, `mekanism_shim_client`) are Mekanism-specific as
  well.
- Injected interfaces keep NeoForge's method names in the sources, but are `mekanism$<name>` at runtime (isolation rule 4), see
  [Member prefixing](#member-prefixing). `checkInjectedInterfaces` runs on the prefixed classes with `--prefix mekanism$`.
- Mixins use `@Inject`/MixinExtras (`@WrapOperation`, `@ModifyReturnValue`...) rather than `@Overwrite`/`@Redirect`, `@Unique` on added
  fields and helper methods (not on methods implementing injected interfaces), and Mekanism-specific mixin config/refmap/access widener names
  and mixin packages.
- Interop with other mods goes through shared APIs only: Team Reborn Energy, the Fabric Transfer API and `c:` tags.
- `./gradlew :fabric:checkJarIsolation` (part of `check`, `fabric/check_jar_isolation.py`) inspects the built jars (main, modules and the all
  in one jar, recursively including nested jars) and fails on classes outside `mekanism/`, nested jars that aren't allowlisted,
  `data/*/neoforge/` folders, non-Mekanism mixin config/refmap/access widener names or mixin packages, and foreign service files or entrypoint
  keys. The allowlists (owned prefixes, third-party mod ids, foreign entrypoint keys) are at the top of the script.

## Member prefixing

Isolation rule 4 (`docs/Isolation-rules.md`): every member Mekanism adds to a vanilla or other foreign class carries the prefix `mekanism$`.
Other ports with their own NeoForge shim (AE2, MineColonies/Domum Ornamentum, ...) inject the same NeoForge extension interfaces with the same
default methods into the same classes, and two unrelated defaults with the same signature make the JVM throw `IncompatibleClassChangeError:
Conflicting default methods` when the method is called (seen: `UnbakedModelExtension#resolveDependencies` with AE2 on Create's `ObjModel`, a black
screen; `IBlockExtension#getSoundType` with Domum Ornamentum's `IMateriallyTexturedBlock` on a MineColonies block, a server crash). Same mechanism as
the AE2 port (its `docs/fabric-port.md`, "Member prefixing"):

- The shared sources keep NeoForge's names; the renaming happens in the compiled classes (`buildSrc`, `mekanism.prefix.MemberPrefixer`, ASM).
- `:shim:prefixShimJar` (`shim/member-prefix.gradle`) renames the methods of the interfaces in `shim-injected-interfaces.json` (and their shim super
  interfaces) in the shaded jar and stores the list in it (`META-INF/mekanism-prefixed-members.txt`; report:
  `shim/build/reports/memberPrefix/report.txt`). The shim's `apiElements` (compiling) stay unprefixed, its `runtimeElements` (dev runs, nested jar)
  are the prefixed jar.
- Every `JavaCompile` task of `:fabric` (main, modules, integrations, game tests; `fabric/member-prefix.gradle`) renames the overrides, call sites
  and method references in its classes right after compiling. Reports: `fabric/build/reports/memberPrefix/<task>.txt`.
- A reference `owner.name desc` is renamed when a renamed interface method is among `owner`'s supertypes, unless a foreign type among them declares
  it too (then it really is that method, e.g. Fabric's `FabricItemStack#getCraftingRemainder()`). Interface methods implemented by a vanilla class
  keep their names (`MutableDataComponentHolder#set/update/...` on `ItemStack`); they are in `ALLOWED_MEMBERS` of `check_injected_interfaces.py`.
- The shim's `UnbakedModelExtension` does not extend `ResolvableModel` (unlike NeoForge's), so `resolveDependencies` is renamed as well and
  `ModelDiscoveryMixin` calls `mekanism$resolveDependencies`.
- `FabricItem`'s `allowComponentsUpdateAnimation`/`allowContinuingBlockBreaking` are no longer mixed into `Item` (another port adds the same):
  `MemberPrefixer` generates them in each Mekanism item that overrides `shouldCauseReequipAnimation`/`shouldCauseBlockBreakReset`, calling
  `mekanism.fabric.shim.ItemHookBridges`. `ItemStackDefaultMixin` and `TooltipFlagDefaultMixin` are gone: the shim's defaults are prefixed now.
- NeoForge's `loader` key in model json: the shim's `UnbakedModelParser#deserializeWithLoader` returns null (instead of throwing) for a loader in a
  namespace it has no loaders in, so that another port's deserializer hook (AE2's runs first) can't reject Mekanism's models or vice versa.
- Classes compiled by IntelliJ itself are not prefixed: run the Fabric runs through Gradle.
- Gap: `checkInjectedInterfaces` only looks at the classes the interfaces are injected into, not at other mods' subclasses implementing their own
  interfaces (the Domum Ornamentum case); prefixing everything is what prevents those.
