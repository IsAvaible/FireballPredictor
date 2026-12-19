# Fireball Predictor Mod - Agent Documentation

This file serves as a reference for AI coding agents and human developers working on the `Fireball Predictor` Minecraft mod. It describes the project structure, history, configuration, and developer environment.

## Project Overview

`Fireball Predictor` is a multi-loader Minecraft mod (**Fabric** and **NeoForge**) built on Minecraft **26.4.1** using **Stonecutter** (`0.9.8`) that predicts and visualizes the trajectory and explosion impact of fireballs (and wither skulls) in real-time, client-side.

### Architecture Flow

```mermaid
graph TD
    A[ExplosiveProjectileEntity Spawn / Modify / NBT Load] --> B[Server Event / Mixin Hook]
    B --> C[Retrieve explosion power & resolve ProjectileOwner]
    C --> D[Send FireballPowerPayload & FireballOwnerPayload to client via PlatformHelper]
    E[Client receives payload / entity spawn] --> F[Store in ClientPowerCache & ClientOwnerCache]
    F --> G[OwnerInferenceEngine 5-tier resolution & deflection check]
    G --> H[TrackedProjectile evaluates ModConfig filters & ServerTrackingRules mask]
    H -->|Enabled| I[Run TrajectoryPredictor]
    I --> J[Generate Flight Path, hitResult & damageHitResult]
    J --> K[Run ImpactPredictor if impact is found]
    K --> L[Compute predicted broken blocks]
    L --> M[Highlight broken blocks & trigger ambient particles]
    J --> Dmg[DamageCalculator evaluates line-of-sight & mitigation pipeline]
    Dmg --> DmgData[DamageEstimate: hearts lost & knockback b/s]
    N[LevelRendererMixin: submitFeatures] --> O[Queue rendering data via PredictionRenderer]
    O --> P[FeatureRenderDispatcher calls PredictionFeatureRenderer]
    P --> Q[Render Ribbon Trail & Shockwave Dome]
    HudWarn[HUD Layer: CHAT] --> WarnBadge[PredictionRenderer draws Impact Warning Badge & Readout]
    HudHearts[HUD Layer: HEALTH_BAR / PLAYER_HEALTH] --> HeartsOverlay[HeartOverlayRenderer draws Cracking Hearts Overlay]
    R[ServerConfig fireballpredictor-server.json] --> S[On JOIN / /fireballpredictor reload: send TrackingRulesPayload]
    S --> T[ServerTrackingRules mask on client]
    T --> H
```

---

## File Directory Map

Here are the key source files and resources in the project:

### 1. Main Entrypoint, Platform Abstraction & Configuration
* [PlatformHelper.java](src/main/java/com/simonconrad/fireballpredictor/platform/PlatformHelper.java): Stonecutter-switched (`//? if fabric` / `//? elif neoforge`) platform abstraction providing `getConfigDir()`, `isModLoaded(String)`, `isClient()`, `sendToPlayer(ServerPlayer, CustomPacketPayload)`, and `sendToTrackingPlayers(Entity, CustomPacketPayload)`. Safely checks channel availability on both loaders so unmodded vanilla clients are never disconnected.
* [FireballPredictor.java](src/main/java/com/simonconrad/fireballpredictor/FireballPredictor.java): Root server/mod entrypoint (`ModInitializer` on Fabric, `@Mod(FireballPredictor.MOD_ID)` on NeoForge). Syncs fireball size/power (`FireballPowerPayload`) and authoritative owner info (`FireballOwnerPayload`) to clients. Pushes server tracking restrictions (`TrackingRulesPayload` from `ServerConfig.disabledOwnerMask()`) and mobGriefing state (`MobGriefingPayload`) to players on join via `PlatformHelper`. Registers `/fireballpredictor reload` (game-master permission) to reload server config and re-broadcast restrictions live.
* [ModConfig.java](src/main/java/com/simonconrad/fireballpredictor/config/ModConfig.java): Annotation-based config handling via YetAnotherConfigLib (YACL) v3. Configures owner-based projectile tracking (global `@MasterTickBox` + mob master + per-source filters), fireball/wither/wind toggles, ribbon/dome colors (including separate white defaults for wind charges), global fallback fireball power (`globalFallbackFireballPower`), per-server power fallbacks (`serverFallbackPowers`), dynamic config GUI building via `createScreen`, HUD badge settings, damage heart overlay toggles (`renderDamageHeartsOverlay`), damage/knockback readout (`showKnockbackEstimator`), and ray power multipliers. (See [yacl3.md](docs/yacl3.md) for full YACL v3 navigation guide).
* [ServerConfig.java](src/main/java/com/simonconrad/fireballpredictor/config/ServerConfig.java): Dedicated-server-safe (plain Gson, no YACL/client classes) config at `config/fireballpredictor-server.json`. Lets server owners disable prediction tracking for the "other" owner category — master switch `disableOtherOwnerTracking` (whole group) or sub-options `disablePlayerTracking`, `disableDispenserTracking`, `disableCommandTracking` — and computes the `TrackingRules` bitmask broadcast to clients.
* [TrackingRules.java](src/main/java/com/simonconrad/fireballpredictor/tracking/TrackingRules.java): Side-agnostic bitmask model (`PLAYER`, `DISPENSER`, `COMMAND`, `OTHER_GROUP`) mapping `ProjectileOwner` values to restriction bits (`UNKNOWN` folds into `COMMAND`, mirroring the client config mapping).
* [VisualTheme.java](src/main/java/com/simonconrad/fireballpredictor/config/VisualTheme.java): Enum of 16 visual render themes (`DEFAULT`, `RAINBOW`, `CYBERPUNK`, `MATRIX`, `INFERNO`, `HEATMAP`, `CELESTIAL`, `GHOST`, `SCULK_VOID`, `ELECTRIC_ARC`, `TACTICAL_HUD`, `AURORA`, `SINGULARITY`, `SAKURA`, `CRYSTAL`, `ARCADE`) featuring zero-allocation bit-packed color math and precomputed LUTs.
* [TrajectoryStyle.java](src/main/java/com/simonconrad/fireballpredictor/config/TrajectoryStyle.java): Enum configuring ribbon render modes (`SOLID`, `DASHED`, `CORE_ONLY`).
* [ImpactWarningBadgeAnchor.java](src/main/java/com/simonconrad/fireballpredictor/config/ImpactWarningBadgeAnchor.java): Enum controlling HUD warning badge screen anchor alignment (`TOP_LEFT`, `TOP_CENTER`, `TOP_RIGHT`, `BOTTOM_LEFT`, `BOTTOM_CENTER`, `BOTTOM_RIGHT`).

### 2. Client Logic
* [FireballPredictorClient.java](src/main/java/com/simonconrad/fireballpredictor/client/FireballPredictorClient.java): Client entrypoint (`ClientModInitializer` on Fabric, `@Mod(value = FireballPredictor.MOD_ID, dist = Dist.CLIENT)` on NeoForge). Handles client ticks, owner-filtered tracking (fireballs, wither skulls, wind charges), runs synchronous unified prediction pipelines (generating trajectory ribbons, 1,352-ray explosion calculations, and dome meshes directly on the client tick), optimizes path checks with immediate 5-tick lookahead, checks collision shape emptiness (`getCollisionShape(world, hitPos).isEmpty()`) for fluid/replacement path invalidation, caches per-tick entity collisions (`getOrComputeDamageHit`), triggers ambient particles, manages block breaking overlays using reusable buffers to eliminate per-tick allocations, evaluates player threat levels (`isThreateningPlayer`), ranks incoming threats (tie-breaking equal damage by knockback velocity) to compute `currentDamageEstimate`, and registers HUD rendering hooks (`CHAT` for impact warning badge and `HEALTH_BAR` / `PLAYER_HEALTH` for cracking hearts), client resource reload listeners for preview caching, and NeoForge's `IConfigScreenFactory` extension point.
* [ModKeyBindings.java](src/main/java/com/simonconrad/fireballpredictor/client/ModKeyBindings.java): Keybinding registration (`KeyMappingHelper` on Fabric, `RegisterKeyMappingsEvent` on NeoForge) and input handling.
* [TrackedProjectile.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/TrackedProjectile.java): Per-entity prediction tracking container. Evaluates `ModConfig` owner/type filters and `ServerTrackingRules` restriction masks, preserves player deflection ownership (`ProjectileOwner.PLAYER`) and deflector entity when receiving server sync packets, tracks cached power / charging states to invalidate predictions, and manages bounding box lifecycles.
* [ProjectileOwner.java](src/main/java/com/simonconrad/fireballpredictor/tracking/ProjectileOwner.java): Enum of inferred projectile origins (`BLAZE`, `GHAST`, `ENDER_DRAGON`, `WITHER`, `BREEZE`, `PLAYER`, `DISPENSER`, `COMMAND`, `UNKNOWN`).
* [OwnerClassifier.java](src/main/java/com/simonconrad/fireballpredictor/tracking/OwnerClassifier.java): Side-agnostic entity→owner classification and dispenser adjacency shared by server sync and client inference.
* [OwnerInferenceEngine.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/OwnerInferenceEngine.java): Client five-tier owner inference (`NATIVE_NBT` → `SERVER_PACKET` → `ENVIRONMENTAL_SWEEP` → `DISPENSER_FALLBACK` → `UNKNOWN`/`COMMAND`) plus deflection re-attribution.
* [ServerTrackingRules.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/ServerTrackingRules.java): Client store of the active server's restriction mask, updated by `TrackingRulesPayload`; cleared on disconnect (`clear()`) so restrictions never leak between servers. Core mask accessors contain no client networking dependencies so they can be loaded safely in server or headless environments.
* [ClientOwnerCache.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/ClientOwnerCache.java): Client cache for `FireballOwnerPayload` with update listener for in-flight upgrades. Provides centralized `resolveOwner(AbstractHurtingProjectile)` consolidation across client networking and tracker classes. Pure cache storage kept side-safe from client networking types; cleared on disconnect.
* [ClientOwnerCacheReceiver.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/ClientOwnerCacheReceiver.java): Client receiver exposing loader-neutral `handlePayload` / `onDisconnect` methods (and `registerReceivers()` on Fabric) for `ClientOwnerCache`.
* [ServerTrackingRulesReceiver.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/ServerTrackingRulesReceiver.java): Client receiver exposing loader-neutral `handlePayload` / `onDisconnect` methods (and `registerReceivers()` on Fabric) for `ServerTrackingRules`.
* [MobGriefingReceiver.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/MobGriefingReceiver.java): Client receiver exposing loader-neutral `handlePayload` / `onDisconnect` methods (and `registerReceivers()` on Fabric) for `MobGriefingState`.
* [InferenceResult.java](src/main/java/com/simonconrad/fireballpredictor/client/tracking/InferenceResult.java): Record bundling `ProjectileOwner`, optional owner entity, and `InferenceSource` tier.
* [FireballOwnerPayload.java](src/main/java/com/simonconrad/fireballpredictor/network/FireballOwnerPayload.java): Server→client packet syncing owner type enum name (`ownerName`) + owner entity id via `ByteBufCodecs.STRING_UTF8`.
* [TrackingRulesPayload.java](src/main/java/com/simonconrad/fireballpredictor/network/TrackingRulesPayload.java): Server→client packet pushing the disabled "other" owner bitmask (`TrackingRules`) to clients on join and after server config reloads.
* [ModMenuIntegration.java](src/main/java/com/simonconrad/fireballpredictor/client/compat/ModMenuIntegration.java): Fabric-only (`//? if fabric`) ModMenu integration registering `ModConfig::createScreen`.

### 3. Projectile Profiling & Registry
* [ProjectileKind.java](src/main/java/com/simonconrad/fireballpredictor/projectile/ProjectileKind.java): Canonical enum of supported hurting projectile kinds (`LARGE_FIREBALL`, `SMALL_FIREBALL`, `DRAGON_FIREBALL`, `WITHER_SKULL`, `WIND_CHARGE`, `BREEZE_WIND_CHARGE`).
* [ProjectileProfile.java](src/main/java/com/simonconrad/fireballpredictor/projectile/ProjectileProfile.java): Immutable record encapsulating per-kind physics parameters (air/water drag, dangerous drag), explosion power rules (static vs dynamic), direct hit damage, block breaking ability, filter keys, warning categories, and default theme colors.
* [VanillaProfiles.java](src/main/java/com/simonconrad/fireballpredictor/projectile/VanillaProfiles.java): Central side-neutral registry mapping live `AbstractHurtingProjectile` entities to their `ProjectileProfile` and `ProjectileKind`, eliminating scattered `instanceof` branching across the mod.
* [ProjectileFilterKey.java](src/main/java/com/simonconrad/fireballpredictor/projectile/ProjectileFilterKey.java): Coarse filter enum mapping projectile kinds onto user config toggles (`FIREBALL`, `WITHER_SKULL`, `WIND_CHARGE`).
* [WarningProjectileType.java](src/main/java/com/simonconrad/fireballpredictor/projectile/WarningProjectileType.java): Side-neutral enum modeling projectile categories for the HUD impact warning badge (`FIREBALL` with `Items.FIRE_CHARGE`, `WITHER_SKULL` with `Items.WITHER_SKELETON_SKULL`, `WIND_CHARGE` with `Items.WIND_CHARGE`, and `DRAGON_FIREBALL` with `textures/entity/enderdragon/dragon_fireball.png`) alongside themed progress bar colors (including purple for dragon fireballs).

### 4. Math & Logic Simulators
* [TrajectoryPredictor.java](src/main/java/com/simonconrad/fireballpredictor/math/TrajectoryPredictor.java): Simulates projectile kinematics, raycasting, and profile-driven drag (`0.95` for fireballs in air, `0.73` for charged skulls in air, `0.8` for fireballs/skulls in water, `1.0` for wind charges). Distinguishes visual world collision (`hitResult` which continues past entities to display full paths on terrain) from entity collision (`damageHitResult`). Evaluates `canHitEntity` using `ProjectileAccessor`, provides `findDamageHitResult` to dynamically detect moving entities intersecting the remaining flight path on each tick, and `computeTrajectoryDomeIntercept` to calculate the exact incoming trajectory penetration vector on the shockwave dome sphere.
* [DamageCalculator.java](src/main/java/com/simonconrad/fireballpredictor/math/DamageCalculator.java): Client-safe simulation of Minecraft 26.3's explosion damage and knockback calculation. Evaluates deterministic line-of-sight exposure (`getSeenPercent`), profile-driven direct hit damage additions (6.0 for Large Fireballs, 5.0 for Small Fireballs, 8.0 for Wither Skulls), difficulty scaling, armor absorption (`CombatRules.getDamageAfterAbsorb`), Resistance effects, and client-side EPF computation (`getEnchantmentProtection` evaluating `EnchantmentEffectComponents.DAMAGE_PROTECTION` with equipment slot matching `holder.value().matchingSlot(slot)` and `CompositeLootItemConditionAccessor`), plus clamped non-negative knockback impulse magnitude (`computeKnockback`).
* [ImpactPredictor.java](src/main/java/com/simonconrad/fireballpredictor/math/ImpactPredictor.java): Replicates the vanilla explosion raycasting algorithm deterministically using custom config multipliers across 1352 outer boundary rays ($16^3 - 14^3$). Directly queries `ClientLevel` block and fluid states on the main thread, enforces a `power <= 50.0f` safety cap, defensively checks `profile == null`, and short-circuits block destruction for non-breaking projectiles (`List.of()`). Handles `WitherBoss.canDestroy` blast-resistance capping (`0.8F`) for charged wither skulls.
* [PredictionData.java](src/main/java/com/simonconrad/fireballpredictor/math/PredictionData.java): Data class encapsulating path, visual hit result, damage hit result, broken blocks, initial velocity, render mesh data, and prediction age.
* [PredictionRenderData.java](src/main/java/com/simonconrad/fireballpredictor/math/PredictionRenderData.java): Data container for pre-computed procedural dome mesh quads.

### 5. Networking & Mixins
* [FireballPowerPayload.java](src/main/java/com/simonconrad/fireballpredictor/network/FireballPowerPayload.java): Packet format for syncing fireball explosion power.
* [ClientPowerCache.java](src/main/java/com/simonconrad/fireballpredictor/client/network/ClientPowerCache.java): Pure cache storage encapsulating tracked entity powers client-side.
* [ClientPowerCacheReceiver.java](src/main/java/com/simonconrad/fireballpredictor/client/network/ClientPowerCacheReceiver.java): Client receiver exposing loader-neutral `handlePayload` / `onDisconnect` methods (and `registerReceivers()` on Fabric) for `ClientPowerCache`.
* [ClientPowerLookup.java](src/main/java/com/simonconrad/fireballpredictor/client/network/ClientPowerLookup.java): 4-tier power resolution router (`ClientPowerCache` -> `serverFallbackPowers` -> unexpired per-owner inference -> standard vanilla source mob/dispenser fallback -> `globalFallbackFireballPower`) with per-owner TTL-decayed inferences without cross-pollution, discrete canonical integer/half-integer snapping (`snapToCanonicalPower`), and multi-sample Exponential Moving Average (EMA, $\alpha = 0.65$) smoothing.
* [ExplosionInferenceHandler.java](src/main/java/com/simonconrad/fireballpredictor/client/network/ExplosionInferenceHandler.java): Infers fireball explosion power from incoming `ClientboundExplodePacket` radii or destroyed block count/spread, attributing power to `ProjectileOwner` with 180s (3 min) TTL. Consumes matched fireball records via `FireballInferenceTracker.consumeNearbyFireball` to prevent secondary nearby explosions from corrupting learned power. Validates bidirectional packet radius divergence (`estimatedBlockPower < radius * 0.75f || estimatedBlockPower > radius * 1.35f`) to reject inflated or deflated dummy packet radii, with air/water explosion safety (`estimatedBlockPower > 0.0f`). Normalizes broken block counts via $3\times3\times3$ local terrain solid angle enclosure ($f_{\text{solid}}$) and contact material blast resistance ($\bar{B}$).
* [FireballInferenceTracker.java](src/main/java/com/simonconrad/fireballpredictor/client/network/FireballInferenceTracker.java): Side-safe tracker managing `entityId`, `owner`, `lastPos`, and `hitPos` for fireballs with 3.0-block radius matching, active TTL touch refreshing, proactive expiration pruning, single-use record consumption (`consumeNearbyFireball`), and fallback location recording in `recordFinalFireballLocation` for untracked or long-distance flights. Includes explicit `isFireball` classification.
* [ClientPacketListenerMixin.java](src/main/java/com/simonconrad/fireballpredictor/mixin/ClientPacketListenerMixin.java): Intercepts `ClientboundExplodePacket` on main render thread (`client.isSameThread()`) and delegates to `ExplosionInferenceHandler` with active `client.level`.
* [ClientWorldEntityTracker.java](src/main/java/com/simonconrad/fireballpredictor/mixin/ClientWorldEntityTracker.java): Intercepts `ClientLevel.addEntity` and `removeEntity` calls to register/unregister tracked projectile entities automatically.
* [LevelRendererMixin.java](src/main/java/com/simonconrad/fireballpredictor/mixin/LevelRendererMixin.java): Loader-neutral client mixin injecting at `@At("TAIL")` of `LevelRenderer.submitFeatures` to submit custom 3D trajectory ribbons, shockwave domes, and preview gallery features to `SubmitNodeCollector` before `FeatureRenderDispatcher.prepareFrame()`.
* [CompositeLootItemConditionAccessor.java](src/main/java/com/simonconrad/fireballpredictor/mixin/CompositeLootItemConditionAccessor.java): Mixin accessor for `CompositeLootItemCondition.terms`, enabling recursive inspection of `AllOfCondition` and `AnyOfCondition` predicate terms for client-side enchantment protection calculations.
* [ProjectileAccessor.java](src/main/java/com/simonconrad/fireballpredictor/mixin/ProjectileAccessor.java): Mixin invoker exposing protected `Projectile.canHitEntity(Entity)` for client trajectory entity collision filtering.
* [FireballEntityAccessor.java](src/main/java/com/simonconrad/fireballpredictor/FireballEntityAccessor.java): Interface to extract and dynamically set `explosionPower` on fireball instances.
* [LargeFireballMixin.java](src/main/java/com/simonconrad/fireballpredictor/mixin/LargeFireballMixin.java): Mixin implementing `FireballEntityAccessor` to dynamically sync power modifications/NBT loads to tracking clients via `PlatformHelper.sendToTrackingPlayers`.
* [GameRulesMixin.java](src/main/java/com/simonconrad/fireballpredictor/mixin/GameRulesMixin.java): Mixin broadcasting `MobGriefingPayload` on mob griefing rule changes via `PlatformHelper.sendToPlayer`.

### 6. Client Rendering & Compatibility
* [PredictionPipelines.java](src/main/java/com/simonconrad/fireballpredictor/client/render/PredictionPipelines.java): Registers the mod-owned `PREDICTION` `RenderPipeline` (built from `RenderPipelinesAccessor#getDebugFilledSnippet()` with `POSITION_COLOR` format, `TRANSLUCENT` blend, `GREATER_THAN_OR_EQUAL` depth test, `depthWrite = false`, and `withCull(false)`).
* [IrisCompat.java](src/main/java/com/simonconrad/fireballpredictor/client/compat/IrisCompat.java): Soft-loaded Iris compatibility layer (checked via `PlatformHelper.isModLoaded("iris")`) that registers `PredictionPipelines.PREDICTION` with `ShaderKey.LIGHTNING` via reflection (falling back to public `IrisProgram.BASIC`) so shader packs render the overlay fullbright without dark shading, jagged alpha discards, or depth conflict with block break overlays.
* [PredictionRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/render/PredictionRenderer.java): Draws the translucent trajectory ribbon and shockwave dome using `PredictionPipelines.PREDICTION` with entity-specific colors and visual theme overrides, submitting trail and dome with decoupled depth-sorting keys (camera distance to `fireball.position()` vs `hitPos`) to eliminate translucent sorting artifacts. Renders HUD impact warning badge with `impactBadgePosition` alignment helper.
* [PredictionFeatureRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/render/PredictionFeatureRenderer.java): Feature renderer emitting standard 3D trajectory ribbons (outer shroud + inner core) and procedural Fresnel shockwave domes. Delegates theme passes and overlays to `PredictionThemeRenderer`, passing each segment's cumulative arc length (blocks from the trajectory start) so trail decorations can anchor to world-space distance instead of the per-tick segment index.
* [PredictionThemeRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/render/PredictionThemeRenderer.java): Handles all 3D world-space visual theme passes, animated particle/glyph overlays, and procedural geometry generation (lightning arcs radiating from trajectory entry intercepts, soul tendrils, flames, code rain, black hole accretion disk/void, cherry blossoms, arcade sprites, fighter jets). Trail decorations are anchored to cumulative arc length rather than the per-tick path segment index, so their world-space size and spacing stay identical on long/fast trajectories while the element count scales with path length.
* [HeartOverlayRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/render/HeartOverlayRenderer.java): Draws the "cracking fireball hearts" overlay on top of the vanilla health bar. Allocates damage to absorption first and then current health, rendering silhouette-adaptive 9x9 pixel-art crack overlays via `DynamicHeartOverlayManager` (with fallback to bundled static sprites). Also renders the text damage/knockback readout (`-X.X❤  ⚡Y.Yb/s`) positioned relative to the impact badge, or anchored flush with the health bar when the badge is hidden.
* [DynamicHeartOverlayManager.java](src/main/java/com/simonconrad/fireballpredictor/client/render/DynamicHeartOverlayManager.java): Synthesizes dynamic 9x9 pixel-art cracking overlays on resource reload. Samples the active resource pack's heart sprite alpha silhouette and masks a 9x9 master crack network that extends across the full 7x7 icon bounds (including dedicated Thermal Scorch frozen master textures). Strips dark outer borders via `HeartMaskHelper` and cross-references `container.png` to protect custom resource pack border outlines. Manages leak-safe off-heap `NativeImage` lifecycles via top-level disposal. Registers synthesized textures with `TextureManager` as `DynamicTexture` objects.
* [HeartMaskHelper.java](src/main/java/com/simonconrad/fireballpredictor/client/render/HeartMaskHelper.java): Environment-agnostic utility for 9x9 heart icon silhouette extraction, standard 20-pixel outer border coordinate detection, and dark border pixel filtering (`isDarkBorderPixel`) to protect custom resource pack health borders.
* [ThemePreviewGallery.java](src/main/java/com/simonconrad/fireballpredictor/client/render/ThemePreviewGallery.java): Circular 3D exhibition gallery spawning all 16 visual themes simultaneously with raycast click-selection, line-of-sight targeting, generic Brigadier command registration (`registerCommands(CommandDispatcher<S>)`), and decoupled translucent depth sorting for dome and trajectory trail.
* [ModConfigGui.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/ModConfigGui.java): Custom YACL3 GUI generator constructing the configuration screen with group collapsing, server restriction availability masks, visual theme dropdown selection with 3D preview gallery trigger button, and dynamic option availability disabling for color options overridden by non-default visual themes.
* [FeatureRenderDispatcherMixin.java](src/main/java/com/simonconrad/fireballpredictor/mixin/FeatureRenderDispatcherMixin.java): Mixin registering `PredictionFeatureRenderer` with Minecraft's `FeatureRenderDispatcher`.
* [RenderPipelinesAccessor.java](src/main/java/com/simonconrad/fireballpredictor/mixin/RenderPipelinesAccessor.java): Mixin accessor and invoker exposing `DEBUG_FILLED_SNIPPET` and `register(RenderPipeline)` on `RenderPipelines`.
* [ConfigPreviewRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/ConfigPreviewRenderer.java): YACL3 `ImageRenderer` SPI implementation that draws live 2D schematic previews in the config description side panel. Bound via `@CustomImage(factory = …)` on visual options; each frame reads related options' `pendingValue()` through `OptionAccess` so ribbon/dome/HUD edits update immediately.
* Modular Preview Rendering Pipeline (`com.simonconrad.fireballpredictor.client.gui.preview`):
  - [Painter.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/Painter.java): Clipping and drawing primitive wrapper for GUI graphics context.
  - [Arc.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/Arc.java): Quadratic/cubic bezier arc utility for schematic trajectory curves.
  - [TrajectoryRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/TrajectoryRenderer.java): Draws animated 2D trajectory path with width, color, pulse, core glow, style (`SOLID`/`DASHED`/`CORE_ONLY`), and delegates active `VisualTheme` overlays to `PreviewThemeDecorations`.
  - [ShockwaveRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/ShockwaveRenderer.java): Draws animated 3x3 block grid, shockwave dome disc via banded horizontal scanlines, Fresnel rim shading, crack overlays, and delegates active `VisualTheme` overlays to `PreviewThemeDecorations`.
  - [PreviewThemeDecorations.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/PreviewThemeDecorations.java): Renders theme-specific 2D trajectory and dome overlays (arcs, tendrils, flames, code rain, radar sweeps, blossoms, arcade sprites) and 2D drawing primitives.
  - [HudRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/HudRenderer.java): Draws miniature screen frame showing HUD anchor position, X/Y pixel offsets, and dynamic progress bar.
  - [DamageEstimatorRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/DamageEstimatorRenderer.java): Renders animated cracking damage hearts using dynamic master-synthesized textures on a 10-heart health bar with rising fiery embers, and the impact badge with damage/knockback readout.
  - [TrackingRenderer.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/TrackingRenderer.java): Helper renderer drawing master chip overviews, mob-master chip overviews, and single target lock-on badges for the YACL config preview panel.
  - [RenderUtils.java](src/main/java/com/simonconrad/fireballpredictor/client/gui/preview/RenderUtils.java): Color math, interpolation, and alpha blending utilities with dynamic icon texture cache invalidation on resource reload.

### 7. Automated Testing (GameTest)
* Dedicated GameTest source set (`src/gametest/java` and `src/gametest/resources/fabric.mod.json`) split across [`TrajectoryTests.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/TrajectoryTests.java), [`DamageTests.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/DamageTests.java), [`OwnerTests.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/OwnerTests.java), [`ThemeTests.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/ThemeTests.java), and [`HeartTextureTests.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/HeartTextureTests.java) (sharing [`GameTestBase.java`](src/gametest/java/com/simonconrad/fireballpredictor/gametest/GameTestBase.java) with `resetGlobalState()`): Comprehensive regression test suite of 79 automated GameTests checking predicted trajectories, trajectory dome boundary intercepts, block destruction against real explosions, owner inference, server restriction masks, the visual theme roster, zero-allocation color math pipeline, preview gallery procedural dome meshes, power-cache sentinel handling (server `-1.0f` fallthrough), theme time/color pins (frozen pulse factor, DEFAULT core color), extreme-power snapshot safety & graceful degradation, non-breaking projectile snapshot bypass, sparse state retrieval, the full explosion damage estimation pipeline with equipment-slot EPF matching, and heart overlay texture dimensions, half-unit transparency constraints, master crack coverage, border outline detection, and dynamic synthesis mask accuracy.

### 8. Build, Stonecutter & Publishing Infrastructure
* [settings.gradle](settings.gradle): Configures Stonecutter (`dev.kikugie.stonecutter:0.9.8`) with `26.4.1-fabric` (`vcsVersion`) and `26.4.1-neoforge` subprojects.
* [stonecutter.gradle](stonecutter.gradle): Root Stonecutter controller setting `stonecutter.active "26.4.1-fabric"`, defining `fabric` / `neoforge` constants for each subproject, and registering root-level aggregate tasks (`build`, `check`, `clean`, `publishMods`, `runGameTest`, `runClient`, `runClientWithShaders`, `runServer`).
* [versions/26.4.1-fabric/gradle.properties](versions/26.4.1-fabric/gradle.properties) & [versions/26.4.1-neoforge/gradle.properties](versions/26.4.1-neoforge/gradle.properties): Per-target loader properties (`loader=fabric` / `loader=neoforge`).
* [libs.versions.toml](gradle/libs.versions.toml): Central Gradle version catalog for Minecraft `26.4.1`, Fabric Loom (`1.19.7`), Fabric API (`0.170.0+26.4.1`), NeoForge (`26.4.1.3-beta`), ModDevGradle (`2.0.151`), Stonecutter (`0.9.8`), YACL (`fabric` & `neoforge`), Sodium, Iris, ModMenu, and publishing plugins.
* [build.gradle](build.gradle): Multi-loader subproject build script conditionally applying `net.fabricmc.fabric-loom` or `net.neoforged.moddev`, filtering `fabric.mod.json` vs `META-INF/neoforge.mods.toml`, and configuring `publishMods` for each loader.
* [neoforge.mods.toml](src/main/resources/META-INF/neoforge.mods.toml): NeoForge mod metadata descriptor.
* [CHANGELOG.md](CHANGELOG.md): Keep a Changelog document parsed automatically by `build.gradle` (`getLatestChangelog()`) to extract version release notes.
* [publish.yml](.github/workflows/publish.yml): GitHub Actions release pipeline triggered on version tags (`v*`) to build and publish both Fabric and NeoForge artifacts to Modrinth, CurseForge, and GitHub Releases.
* [build.yml](.github/workflows/build.yml): Continuous Integration workflow verifying PRs and branch pushes across both loaders with Gradle action caching.

---

## Build and Run Details

* **JDK Target**: Java 25 (configured in [build.gradle](build.gradle) under source and target compatibility, as well as compile release options).
* **Gradle Toolchain**: Uses Gradle 9.8.0 wrapper + Stonecutter 0.9.8.
* **Commands**:
  * Build All Loaders (Fabric + NeoForge + GameTests): `.\gradlew build`
  * Build Specific Loader: `.\gradlew :26.4.1-fabric:build` or `.\gradlew :26.4.1-neoforge:build`
  * Run Client (Active Stonecutter Version): `.\gradlew runClient` (or `.\gradlew :26.4.1-neoforge:runClient`)
  * Run Client (Sodium + Iris + Shaders): `.\gradlew runClient -Pshaders` or `.\gradlew runClientWithShaders`
  * Run Server: `.\gradlew runServer` (or `.\gradlew :26.4.1-neoforge:runServer`)
  * Run GameTests: `.\gradlew runGameTest` (or `.\gradlew :26.4.1-fabric:runGameTest`)
  * Switch Active Stonecutter Version: `.\gradlew "Reset active project"` or edit `stonecutter.active` in `stonecutter.gradle`
  * Publish Release (All Loaders): `.\gradlew publishMods` (Requires `MODRINTH_TOKEN` & `CURSEFORGE_TOKEN` environment variables)

### Troubleshooting Guidelines
* **Gradle Clean / Output Folder Lock Recovery**: If `.\gradlew clean` or Gradle build tasks fail to clean output directories (e.g., due to Windows file locks on `build/`), do not loop `.\gradlew clean`. Instead, force-delete the build output directory directly (e.g. via `Remove-Item -Recurse -Force build`).

---

## Fast Class & Method Discovery Workflows

When searching for mapped Minecraft classes, methods, or package paths across version updates (e.g., Fabric Loom / Yarn / Mojang mappings in `~/.gradle/caches/fabric-loom/`):

1. **Native CLI Fast Scan (`tar.exe`)**:
   Windows includes `tar.exe` natively, which inspects ZIP header tables in milliseconds without PowerShell pipeline overhead:
   ```powershell
   tar -tf "C:\Users\simon\.gradle\caches\fabric-loom\26.3\minecraft-merged.jar" | Select-String "WindCharge"
   ```

2. **In-Memory .NET Filtering**:
   If using PowerShell, avoid `ForEach-Object` loops over large ZIP archives. Use direct in-memory `.Where()` filtering to prevent performance bottlenecks:
   ```powershell
   $zip = [System.IO.Compression.ZipFile]::OpenRead('C:\Users\simon\.gradle\caches\fabric-loom\26.3\minecraft-merged.jar')
   $zip.Entries.Where({ $_.FullName -like '*WindCharge*' }).FullName
   $zip.Dispose()
   ```

3. **Decompiled Workspace Sources (`genSources`)**:
   Run `./gradlew genSources` once to generate full decompiled `.java` source JARs (`minecraft-merged-26.3-sources.jar`). This enables direct text and symbol searches across full source files rather than raw `.class` entry names or trial-and-error compilation.
