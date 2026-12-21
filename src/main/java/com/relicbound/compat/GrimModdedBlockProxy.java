package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * PacketEvents/GrimAC compatibility bridge for modded block states.
 *
 * <p>GrimAC's PacketEvents copy only ships vanilla block-state mappings.
 * Chunk palettes and outbound block updates carrying a modded global state id
 * decode to {@code WrappedBlockState.AIR}; GrimAC then believes modded
 * terrain is air, rejecting movement on it and cancelling block breaks via
 * checks such as {@code AirLiquidBreak}.</p>
 *
 * <p>Because PacketEvents cannot construct arbitrary modded collision shapes,
 * each modded block state is matched against a catalog of neutral vanilla
 * collision shapes and proxied with the closest matching vanilla state. Every
 * proxy carries the mixin-added {@code relicbound$moddedProxy} marker so the
 * GrimAC break guard can exempt modded targets directly from the decoded
 * block state without touching the server level on the Netty thread.</p>
 */
public final class GrimModdedBlockProxy {
    private static final Logger LOGGER = Logger.getLogger("relicbound");
    private static final String MINECRAFT_NAMESPACE = "minecraft";
    private static final String PROXY_MARKER_FIELD = "relicbound$moddedProxy";
    private static final String PROXY_SOURCE_ID_FIELD = "relicbound$sourceGlobalId";

    private static final ConcurrentHashMap<Integer, ProxyDecision> STATE_DECISIONS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ProxyKey, Object> PROXY_PROTOTYPES =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Object> AIR_PROXIES =
            new ConcurrentHashMap<>();
    private record ExactCollisionTemplate(Object box, boolean usesOffset, BlockState state) {
    }

    private static final ConcurrentHashMap<Integer, ExactCollisionTemplate> EXACT_COLLISION_BOXES =
            new ConcurrentHashMap<>();
    /** Modded states whose block.entityInside applies a custom velocity effect. */
    private static final ConcurrentHashMap<Integer, InsideEffect> MODDED_INSIDE_EFFECTS =
            new ConcurrentHashMap<>();
    /** Modded states whose Block.stepOn multiplies horizontal delta each tick. */
    private static final ConcurrentHashMap<Integer, double[]> MODDED_STEP_ON_EFFECTS =
            new ConcurrentHashMap<>();
    private static volatile Field grimStuckSpeedField;
    private static volatile Constructor<?> indexedVectorCtor;
    private static volatile boolean stuckSpeedBridgeResolved;
    private static volatile boolean stepOnBridgeResolved;
    private static volatile Field grimOnGroundField;
    private static volatile Field grimXField;
    private static volatile Field grimYField;
    private static volatile Field grimZField;
    private static volatile Field grimCompensatedWorldField;
    private static volatile Field grimClientVelocityField;
    private static volatile Method grimWorldGetBlock;
    private static volatile Method vectorGetX;
    private static volatile Method vectorGetY;
    private static volatile Method vectorGetZ;
    private static volatile Method vectorSetX;
    private static volatile Method vectorSetY;
    private static volatile Method vectorSetZ;

    /** Empty-collision water source state (StateType SEAGRASS is a water source). */
    private static final ModdedBlockShapeCatalog.ProxySpec WATER_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("SEAGRASS", List.of(),
                    "minecraft:seagrass", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec LAVA_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("LAVA", List.of(),
                    "minecraft:lava", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec BUBBLE_COLUMN_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("BUBBLE_COLUMN", List.of(),
                    "minecraft:bubble_column", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec CLIMBABLE_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("LADDER", List.of(),
                    "minecraft:ladder[facing=north,waterlogged=false]", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec CLIMBABLE_WATER_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("LADDER",
                    List.of(new ModdedBlockShapeCatalog.ProxyProperty(
                            "setWaterlogged", ModdedBlockShapeCatalog.PropertyKind.BOOL,
                            null, "true")),
                    "minecraft:ladder[facing=north,waterlogged=true]", 0);
    /** VINE is both in minecraft:climbable and minecraft:can_glide_through. */
    private static final ModdedBlockShapeCatalog.ProxySpec CLIMBABLE_GLIDE_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("VINE", List.of(),
                    "minecraft:vine", 0);
    /** Leaves StateType prevents Grim treating modded leaves as suffocating blocks. */
    private static final ModdedBlockShapeCatalog.ProxySpec LEAVES_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("OAK_LEAVES", List.of(),
                    "minecraft:oak_leaves[waterlogged=false]", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec LEAVES_WATER_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("OAK_LEAVES",
                    List.of(new ModdedBlockShapeCatalog.ProxyProperty(
                            "setWaterlogged", ModdedBlockShapeCatalog.PropertyKind.BOOL,
                            null, "true")),
                    "minecraft:oak_leaves[waterlogged=true]", 0);
    /** Non-air empty proxy so Grim visits entityInside effects for empty plants. */
    private static final ModdedBlockShapeCatalog.ProxySpec SLOW_PLANT_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("SHORT_GRASS", List.of(),
                    "minecraft:short_grass", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec STUCK_PLANT_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("SWEET_BERRY_BUSH", List.of(),
                    "minecraft:sweet_berry_bush", 0);
    /** Vanilla movement-physics donors for modded friction/bounce overrides. */
    private static final ModdedBlockShapeCatalog.ProxySpec ICE_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("ICE", List.of(),
                    "minecraft:ice", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec BLUE_ICE_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("BLUE_ICE", List.of(),
                    "minecraft:blue_ice", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec SLIME_BLOCK_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("SLIME_BLOCK", List.of(),
                    "minecraft:slime_block", 0);
    private static final ModdedBlockShapeCatalog.ProxySpec BED_BOUNCE_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("WHITE_BED", List.of(),
                    "minecraft:white_bed", 0);
    /** HONEY_BLOCK is Grim's 0.4x speed-factor donor for modern clients. */
    private static final ModdedBlockShapeCatalog.ProxySpec HONEY_BLOCK_PROXY =
            new ModdedBlockShapeCatalog.ProxySpec("HONEY_BLOCK", List.of(),
                    "minecraft:honey_block", 0);

    /**
     * Modded blocks whose entityInside modifies movement. {@code stuck=true}
     * mirrors makeStuckInBlock (cobweb-style); {@code stuck=false} mirrors
     * setDeltaMovement(delta.multiply(...)) and is applied to Grim's velocity
     * after movement, matching vanilla's post-move block effects.
     */
    public record InsideEffect(double[] speed, boolean stuck) {
    }

    private static final java.util.Map<String, InsideEffect> BLOCK_INSIDE_EFFECTS = java.util.Map.of(
            "biomesoplenty:high_grass_plant", new InsideEffect(new double[]{0.8, 1.0, 0.8}, false),
            "biomesoplenty:stringy_cobweb", new InsideEffect(new double[]{0.75, 1.0, 0.75}, false),
            "biomesoplenty:webbing", new InsideEffect(new double[]{0.625, 0.75, 0.625}, false),
            "biomesoplenty:hanging_cobweb", new InsideEffect(new double[]{0.75, 0.5, 0.75}, true),
            "biomesoplenty:hanging_cobweb_strand", new InsideEffect(new double[]{0.75, 0.5, 0.75}, true)
    );

    /**
     * Modded blocks whose {@code Block.stepOn} dampens horizontal delta
     * movement each tick while the entity stands on them. Biomes O' Plenty's
     * {@code FleshBlock} (used for both flesh and porous flesh) applies
     * {@code delta.multiply(0.95, 1.0, 0.95)}; Grim has no vanilla equivalent
     * to predict, so its velocity must be damped at the same point as vanilla
     * {@code Entity.applyEffectsFromBlocks}.
     */
    private static final java.util.Map<String, double[]> BLOCK_STEP_ON_EFFECTS = java.util.Map.of(
            "biomesoplenty:flesh", new double[]{0.95, 1.0, 0.95},
            "biomesoplenty:porous_flesh", new double[]{0.95, 1.0, 0.95}
    );

    /** Modded bubble-column clones (entityInside mirrors vanilla bubble columns). */
    private static final java.util.Set<String> BUBBLE_COLUMN_BLOCKS = java.util.Set.of(
            "betterend:vent_bubble_column"
    );
    private static final Set<Object> MARKED_MODDED_BREAKS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile boolean bridgeResolved;
    private static volatile Class<?> stateTypesClass;
    private static volatile Method createBlockState;
    private static volatile Method cloneState;
    private static volatile Method getType;
    private static volatile Object airStateType;

    private static volatile Field proxyMarkerField;
    private static volatile Field proxySourceIdField;

    private static volatile boolean collisionBridgeResolved;
    private static volatile Constructor<?> simpleCollisionBoxCtor;
    private static volatile Constructor<?> complexCollisionBoxCtor;
    private static volatile Method addSimpleCollisionBox;
    private static volatile Method collisionBoxCopy;
    private static volatile Method collisionBoxOffset;
    private static volatile Method complexDownCastList;
    private static volatile Class<?> collisionBoxClass;

    public enum DecisionKind {
        VANILLA,
        EMPTY,
        EXACT,
        NEAREST,
        FALLBACK_FULL,
        DYNAMIC
    }

    private record ProxyDecision(DecisionKind kind,
                                 ModdedBlockShapeCatalog.ProxySpec spec,
                                 double mismatch) {
    }

    private record ProxyKey(Object clientVersion, ModdedBlockShapeCatalog.ProxySpec spec) {
    }

    public record ProxyAudit(String kind, String proxyDisplay, double mismatch,
                             boolean dynamic, boolean moddedProxy) {
    }

    private static final ProxyDecision VANILLA_DECISION =
            new ProxyDecision(DecisionKind.VANILLA, null, 0.0);

    private GrimModdedBlockProxy() {
    }

    /**
     * Returns {@code mapped} for vanilla/unknown entries, otherwise a freshly
     * cloned, marked proxy state whose collision geometry matches the modded
     * block's collision shape as closely as the neutral proxy catalog allows.
     */
    public static Object proxyModdedBlockState(Object clientVersion, int globalId,
                                               Object mapped, boolean copy) {
        if (clientVersion == null || globalId <= 0) return mapped;
        if (!isProxyMarkerAvailable()) return mapped;
        ProxyDecision decision = STATE_DECISIONS.get(globalId);
        if (decision == null) {
            BlockState state = blockStateById(globalId);
            if (state == null) return mapped;
            if (!isModdedBlock(state)) {
                STATE_DECISIONS.putIfAbsent(globalId, VANILLA_DECISION);
                return mapped;
            }
            // Warm-up classifies every registered modded state on the server
            // thread. If a decision is still missing here (for example warm-up
            // was skipped because the bridge could not resolve), stay safe on
            // Netty threads and never invoke arbitrary modded shape code.
            decision = new ProxyDecision(DecisionKind.FALLBACK_FULL,
                    ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
        }
        if (decision.kind == DecisionKind.VANILLA) return mapped;

        Object prototype;
        if (decision.kind == DecisionKind.EMPTY) {
            prototype = decision.spec == null
                    ? airProxy(clientVersion, mapped)
                    : proxyPrototype(clientVersion, decision.spec);
        } else {
            prototype = proxyPrototype(clientVersion, decision.spec);
        }
        if (prototype == null) return mapped;

        // Always clone: PacketEvents callers must never receive or mutate a
        // shared prototype; mark and stamp the source id on every returned clone
        // explicitly as well (belt-and-braces with the clone mixin).
        Object cloned = cloneProxy(prototype);
        if (cloned == null) return mapped;
        if (!setModdedProxyMarker(cloned)) return mapped;
        setProxySourceGlobalId(cloned, globalId);
        return cloned;
    }

    /** Package-private for unit testing the proxy-selection policy. */
    static boolean shouldProxyModdedBlock(boolean modded, boolean collisionEmpty) {
        return modded && !collisionEmpty;
    }

    /**
     * True when the target of a GrimAC {@code BlockBreak} is a modded block.
     * Uses only the proxy marker on the already-decoded block state, so it is
     * safe to call from the Netty packet thread.
     */
    public static boolean isModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return false;
        try {
            Object block = GrimPacketEventsGuardRules.readField(blockBreak, "block");
            return isModdedProxy(block);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Exact collision box override for GrimAC. Returns an offset copy of the
     * precomputed modded collision shape, or {@code null} when the state is not
     * a marked modded proxy or its shape is dynamic/unregistered.
     */
    public static Object exactCollisionBox(Object state, int x, int y, int z) {
        if (state == null || !isModdedProxy(state)) return null;
        int sourceId = getProxySourceGlobalId(state);
        if (sourceId <= 0) return null;
        ExactCollisionTemplate template = EXACT_COLLISION_BOXES.get(sourceId);
        if (template == null) return null;
        Method copy = collisionBoxCopy;
        Method offset = collisionBoxOffset;
        if (copy == null || offset == null) return null;
        try {
            Object box = copy.invoke(template.box());
            if (box == null) return null;
            double dx = x;
            double dy = y;
            double dz = z;
            if (template.usesOffset()) {
                // Some modded plants (for example BetterNether barrel cactus)
                // include the state's position-seeded horizontal offset in
                // their collision shape. The stored template is normalised to
                // local block coordinates, so add the actual block offset here.
                Vec3 offsetAt = template.state().getOffset(new BlockPos(x, y, z));
                dx += offsetAt.x;
                dy += offsetAt.y;
                dz += offsetAt.z;
            }
            if (dx != 0.0 || dy != 0.0 || dz != 0.0) {
                offset.invoke(box, dx, dy, dz);
            }
            return box;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Copies marker/source-id fields onto a freshly cloned PacketEvents state. */
    public static void copyProxyIdentity(Object source, Object target) {
        if (source == null || target == null || source == target) return;
        if (!isModdedProxy(source)) return;
        setModdedProxyMarker(target);
        int sourceId = getProxySourceGlobalId(source);
        if (sourceId > 0) setProxySourceGlobalId(target, sourceId);
    }

    /**
     * Wraps ComplexCollisionBox so the array downCast variant safely fits
     * 15-slot caller arrays (some modded chair/couch shapes have up to 19
     * boxes), while the List downCast used by movement keeps every box.
     */
    private static Object safeComplexBox(Object complexBox) {
        if (complexBox == null || collisionBoxClass == null) return complexBox;
        ClassLoader loader = collisionBoxClass.getClassLoader();
        if (loader == null) loader = GrimModdedBlockProxy.class.getClassLoader();
        return Proxy.newProxyInstance(loader, new Class<?>[]{collisionBoxClass},
                new SafeComplexCollisionHandler(complexBox));
    }

    private static final class SafeComplexCollisionHandler implements InvocationHandler {
        private final Object delegate;

        SafeComplexCollisionHandler(Object delegate) {
            this.delegate = delegate;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("downCast".equals(name) && args != null && args.length == 1
                    && args[0] != null && args[0].getClass().isArray()) {
                List<Object> boxes = new ArrayList<>();
                Method listDownCast = complexDownCastList;
                if (listDownCast == null) {
                    listDownCast = collisionBoxClass.getMethod("downCast", List.class);
                    complexDownCastList = listDownCast;
                }
                invokeUnwrapped(listDownCast, delegate, new Object[]{boxes});
                int max = java.lang.reflect.Array.getLength(args[0]);
                int count = Math.min(max, boxes.size());
                for (int i = 0; i < count; i++) {
                    java.lang.reflect.Array.set(args[0], i, boxes.get(i));
                }
                return count;
            }
            if ("copy".equals(name) && (args == null || args.length == 0)) {
                Object copied = invokeUnwrapped(method, delegate, null);
                return copied == null ? null : safeComplexBox(copied);
            }
            if ("offset".equals(name) && args != null && args.length == 3) {
                invokeUnwrapped(method, delegate, args);
                return proxy;
            }
            return invokeUnwrapped(method, delegate, args);
        }

        private static Object invokeUnwrapped(Method method, Object target, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static int getProxySourceGlobalId(Object state) {
        Field field = proxySourceIdField();
        if (field == null) return 0;
        try {
            return field.getInt(state);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static void registerEmptyExactCollisionShape(int globalId, BlockState state) {
        if (globalId <= 0 || state == null || !resolveCollisionBridge()) return;
        try {
            Object empty = complexCollisionBoxCtor.newInstance(0);
            EXACT_COLLISION_BOXES.put(globalId, new ExactCollisionTemplate(empty, false, state));
        } catch (Throwable ignored) {
            // Keep the vanilla empty collision fallback if the bridge is unavailable.
        }
    }

    /** Returns the custom inside-block effect for a marked proxy, or null. */
    public static InsideEffect insideEffectForProxy(Object state) {
        if (state == null || !isModdedProxy(state)) return null;
        int sourceId = getProxySourceGlobalId(state);
        if (sourceId <= 0) return null;
        return MODDED_INSIDE_EFFECTS.get(sourceId);
    }

    /** Returns the modded stepOn velocity multiplier for a marked proxy, or null. */
    public static double[] stepOnEffectForProxy(Object state) {
        if (state == null || !isModdedProxy(state)) return null;
        int sourceId = getProxySourceGlobalId(state);
        if (sourceId <= 0) return null;
        return MODDED_STEP_ON_EFFECTS.get(sourceId);
    }

    /**
     * Applies a modded {@code Block.stepOn} horizontal damping to Grim's
     * end-of-tick predicted velocity before block effects run, matching
     * vanilla {@code Entity.applyEffectsFromBlocks}. Runs on the Netty/server
     * prediction path so it must never throw or log.
     */
    public static void applyModdedStepOnEffect(Object grimPlayer) {
        if (grimPlayer == null || MODDED_STEP_ON_EFFECTS.isEmpty()) return;
        if (!resolveStepOnBridge(grimPlayer.getClass())) return;
        try {
            if (!grimOnGroundField.getBoolean(grimPlayer)) return;
            double x = grimXField.getDouble(grimPlayer);
            double y = grimYField.getDouble(grimPlayer);
            double z = grimZField.getDouble(grimPlayer);
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) return;
            Object world = grimCompensatedWorldField.get(grimPlayer);
            Object velocity = grimClientVelocityField.get(grimPlayer);
            if (world == null || velocity == null) return;
            int bx = (int) Math.floor(x);
            int by = (int) Math.floor(y - (double) 0.2f);
            int bz = (int) Math.floor(z);
            Object state = grimWorldGetBlock.invoke(world, bx, by, bz);
            double[] effect = stepOnEffectForProxy(state);
            if (effect != null) multiplyVelocity(velocity, effect);
        } catch (Throwable ignored) {
            // Prediction simply keeps vanilla behavior if Grim shape changes.
        }
    }

    private static boolean resolveStepOnBridge(Class<?> playerClass) {
        if (stepOnBridgeResolved) return true;
        synchronized (GrimModdedBlockProxy.class) {
            if (stepOnBridgeResolved) return true;
            try {
                Field onGround = playerClass.getField("onGround");
                Field x = playerClass.getField("x");
                Field y = playerClass.getField("y");
                Field z = playerClass.getField("z");
                Field world = playerClass.getField("compensatedWorld");
                Field velocity = playerClass.getField("clientVelocity");
                Method getBlock = world.getType().getMethod(
                        "getBlock", int.class, int.class, int.class);
                grimOnGroundField = onGround;
                grimXField = x;
                grimYField = y;
                grimZField = z;
                grimCompensatedWorldField = world;
                grimClientVelocityField = velocity;
                grimWorldGetBlock = getBlock;
                stepOnBridgeResolved = true;
            } catch (Throwable ignored) {
                grimOnGroundField = null;
                grimXField = null;
                grimYField = null;
                grimZField = null;
                grimCompensatedWorldField = null;
                grimClientVelocityField = null;
                grimWorldGetBlock = null;
            }
        }
        return stepOnBridgeResolved;
    }

    /** Multiplies a Grim velocity vector in-place for setDeltaMovement-style effects. */
    public static void multiplyVelocity(Object velocity, double[] speed) {
        if (velocity == null || speed == null || speed.length != 3) return;
        if (!resolveVectorBridge(velocity.getClass())) return;
        try {
            double x = (Double) vectorGetX.invoke(velocity);
            double y = (Double) vectorGetY.invoke(velocity);
            double z = (Double) vectorGetZ.invoke(velocity);
            vectorSetX.invoke(velocity, x * speed[0]);
            vectorSetY.invoke(velocity, y * speed[1]);
            vectorSetZ.invoke(velocity, z * speed[2]);
        } catch (Throwable ignored) {
            // Prediction simply keeps vanilla behavior if Grim shape changes.
        }
    }

    private static boolean resolveVectorBridge(Class<?> velocityClass) {
        Method getX = vectorGetX;
        if (getX != null && getX.getDeclaringClass() == velocityClass) return true;
        synchronized (GrimModdedBlockProxy.class) {
            if (vectorGetX != null && vectorGetX.getDeclaringClass() == velocityClass) return true;
            try {
                vectorGetX = velocityClass.getMethod("getX");
                vectorGetY = velocityClass.getMethod("getY");
                vectorGetZ = velocityClass.getMethod("getZ");
                vectorSetX = velocityClass.getMethod("setX", double.class);
                vectorSetY = velocityClass.getMethod("setY", double.class);
                vectorSetZ = velocityClass.getMethod("setZ", double.class);
            } catch (Throwable ignored) {
                vectorGetX = null;
                vectorGetY = null;
                vectorGetZ = null;
                vectorSetX = null;
                vectorSetY = null;
                vectorSetZ = null;
            }
        }
        return vectorGetX != null;
    }

    /** Applies a modded entityInside slowdown to GrimAC's stuck-speed prediction field. */
    public static void applyCustomStuckSpeed(Object grimPlayer, double[] speed) {
        if (grimPlayer == null || speed == null || speed.length != 3) return;
        if (!resolveStuckSpeedBridge()) return;
        try {
            // Grim indexes stuck-speed states by bit; use the sweet-berry slot
            // because every slowdown proxy is represented by that state type.
            Object stuck = indexedVectorCtor.newInstance("relicbound_modded_slow", 4,
                    speed[0], speed[1], speed[2]);
            grimStuckSpeedField.set(grimPlayer, stuck);
        } catch (Throwable ignored) {
            // Prediction simply keeps vanilla behavior if Grim shape changes.
        }
    }

    private static boolean resolveStuckSpeedBridge() {
        if (stuckSpeedBridgeResolved) return true;
        synchronized (GrimModdedBlockProxy.class) {
            if (stuckSpeedBridgeResolved) return true;
            try {
                Class<?> grimPlayer = Class.forName("ac.grim.grimac.player.GrimPlayer");
                Field field = grimPlayer.getField("stuckSpeedMultiplier");
                field.setAccessible(true);
                Class<?> indexed = Class.forName("ac.grim.grimac.utils.data.IndexedVector3d");
                Constructor<?> ctor = indexed.getConstructor(
                        String.class, int.class, double.class, double.class, double.class);
                grimStuckSpeedField = field;
                indexedVectorCtor = ctor;
                stuckSpeedBridgeResolved = true;
            } catch (Throwable ignored) {
                grimStuckSpeedField = null;
                indexedVectorCtor = null;
            }
        }
        return stuckSpeedBridgeResolved;
    }

    private static void registerExactCollisionShape(int globalId, List<AABB> boxes,
                                                      boolean usesOffset, BlockState state) {
        if (globalId <= 0 || boxes == null || boxes.isEmpty()) return;
        if (!resolveCollisionBridge()) return;
        try {
            List<AABB> valid = new ArrayList<>(boxes.size());
            for (AABB box : boxes) {
                if (box == null
                        || !Double.isFinite(box.minX) || !Double.isFinite(box.minY) || !Double.isFinite(box.minZ)
                        || !Double.isFinite(box.maxX) || !Double.isFinite(box.maxY) || !Double.isFinite(box.maxZ)
                        || box.maxX <= box.minX || box.maxY <= box.minY || box.maxZ <= box.minZ) {
                    return;
                }
                valid.add(box);
            }
            Object template;
            if (valid.size() == 1) {
                AABB box = valid.get(0);
                template = simpleCollisionBoxCtor.newInstance(
                        box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            } else {
                Object complex = complexCollisionBoxCtor.newInstance(valid.size());
                for (AABB box : valid) {
                    Object simple = simpleCollisionBoxCtor.newInstance(
                            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
                    addSimpleCollisionBox.invoke(complex, simple);
                }
                template = valid.size() > 15 ? safeComplexBox(complex) : complex;
            }
            if (template != null) {
                EXACT_COLLISION_BOXES.put(globalId,
                        new ExactCollisionTemplate(template, usesOffset, state));
            }
        } catch (Throwable ignored) {
            // Keep the approximate proxy collision if exact boxes cannot be built.
        }
    }

    private static List<AABB> translatedBoxes(List<AABB> boxes, Vec3 shift) {
        List<AABB> out = new ArrayList<>(boxes.size());
        for (AABB box : boxes) {
            out.add(new AABB(box.minX - shift.x, box.minY - shift.y, box.minZ - shift.z,
                    box.maxX - shift.x, box.maxY - shift.y, box.maxZ - shift.z));
        }
        out.sort((a, b) -> {
            int cmp = Double.compare(a.minX, b.minX);
            if (cmp != 0) return cmp;
            cmp = Double.compare(a.minY, b.minY);
            if (cmp != 0) return cmp;
            cmp = Double.compare(a.minZ, b.minZ);
            if (cmp != 0) return cmp;
            cmp = Double.compare(a.maxX, b.maxX);
            if (cmp != 0) return cmp;
            cmp = Double.compare(a.maxY, b.maxY);
            if (cmp != 0) return cmp;
            return Double.compare(a.maxZ, b.maxZ);
        });
        return out;
    }

    private static boolean sameBoxes(List<AABB> a, List<AABB> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            AABB x = a.get(i);
            AABB y = b.get(i);
            if (Math.abs(x.minX - y.minX) > 1e-6 || Math.abs(x.minY - y.minY) > 1e-6
                    || Math.abs(x.minZ - y.minZ) > 1e-6 || Math.abs(x.maxX - y.maxX) > 1e-6
                    || Math.abs(x.maxY - y.maxY) > 1e-6 || Math.abs(x.maxZ - y.maxZ) > 1e-6) {
                return false;
            }
        }
        return true;
    }

    private static boolean resolveCollisionBridge() {
        if (collisionBridgeResolved) return true;
        synchronized (GrimModdedBlockProxy.class) {
            if (collisionBridgeResolved) return true;
            try {
                Class<?> simple = Class.forName(
                        "ac.grim.grimac.utils.collisions.datatypes.SimpleCollisionBox");
                Class<?> complex = Class.forName(
                        "ac.grim.grimac.utils.collisions.datatypes.ComplexCollisionBox");
                Class<?> collisionBox = Class.forName(
                        "ac.grim.grimac.utils.collisions.datatypes.CollisionBox");
                collisionBoxClass = collisionBox;
                Constructor<?> simpleCtor = simple.getConstructor(
                        double.class, double.class, double.class,
                        double.class, double.class, double.class);
                Constructor<?> complexCtor = complex.getConstructor(int.class);
                Method addMethod = complex.getMethod("add", simple);
                Method copyMethod = collisionBox.getMethod("copy");
                Method offsetMethod = collisionBox.getMethod(
                        "offset", double.class, double.class, double.class);
                simpleCollisionBoxCtor = simpleCtor;
                complexCollisionBoxCtor = complexCtor;
                addSimpleCollisionBox = addMethod;
                collisionBoxCopy = copyMethod;
                collisionBoxOffset = offsetMethod;
                collisionBridgeResolved = true;
            } catch (Throwable ignored) {
                simpleCollisionBoxCtor = null;
                complexCollisionBoxCtor = null;
                addSimpleCollisionBox = null;
                collisionBoxCopy = null;
                collisionBoxOffset = null;
                collisionBoxClass = null;
            }
        }
        return collisionBridgeResolved;
    }

    /** True when the state carries the marker added by the PacketEvents mixin. */
    public static boolean isModdedProxy(Object state) {
        if (state == null) return false;
        Field field = proxyMarkerField();
        if (field == null) return false;
        try {
            return field.getBoolean(state);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Diagnostic helper: whether the mixin-added marker field is resolvable. */
    public static boolean isProxyMarkerAvailable() {
        return proxyMarkerField() != null;
    }

    /** Diagnostic helper: whether PacketEvents StateType proxy creation is ready. */
    public static boolean isProxyBridgeReady() {
        resolveBridge();
        return bridgeResolved;
    }

    /** True when the exact GrimAC collision-box override is available. */
    public static boolean isExactCollisionOverrideActive() {
        return resolveCollisionBridge();
    }

    /** True when this modded block state has a precomputed exact collision box. */
    public static boolean hasExactCollisionBox(BlockState state) {
        if (state == null) return false;
        return EXACT_COLLISION_BOXES.containsKey(Block.getId(state));
    }

    /** Number of modded states with exact collision boxes registered. */
    public static int exactCollisionBoxCount() {
        return EXACT_COLLISION_BOXES.size();
    }

    /**
     * Remembers a modded digging event so its deferred post-flying checks are
     * also skipped even if the server has already turned the block into air.
     */
    public static void markModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return;
        synchronized (MARKED_MODDED_BREAKS) {
            MARKED_MODDED_BREAKS.add(blockBreak);
        }
    }

    /** Returns and clears the modded marker for this exact digging event. */
    public static boolean consumeModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return false;
        synchronized (MARKED_MODDED_BREAKS) {
            return MARKED_MODDED_BREAKS.remove(blockBreak);
        }
    }

    /**
     * Builds the vanilla proxy catalog and precomputes decisions for every
     * loaded modded block state on the server thread during startup, before
     * players join and chunk decoding begins on Netty threads.
     */
    public static void warmUp() {
        try {
            if (!isProxyMarkerAvailable()) {
                LOGGER.warning("relicbound: modded block proxy marker unavailable; skipping shape cache warmup");
                return;
            }
            resolveBridge();
            if (!bridgeResolved) {
                LOGGER.warning("relicbound: PacketEvents block-state bridge unavailable; skipping shape cache warmup");
                return;
            }

            long start = System.nanoTime();
            ModdedBlockShapeCatalog.warmUp();
            List<Identifier> ids = new ArrayList<>(BuiltInRegistries.BLOCK.keySet());
            ids.sort(Comparator.comparing(Identifier::toString));
            int[] counts = new int[DecisionKind.values().length];
            int blocks = 0;
            int states = 0;
            for (Identifier id : ids) {
                Block block = BuiltInRegistries.BLOCK.getValue(id);
                if (block == null) continue;
                if (MINECRAFT_NAMESPACE.equals(id.getNamespace())) {
                    for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                        STATE_DECISIONS.put(Block.getId(state), VANILLA_DECISION);
                    }
                    continue;
                }
                boolean moddedBlock = false;
                for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                    ProxyDecision decision = decisionForState(state);
                    if (decision.kind != DecisionKind.VANILLA) {
                        counts[decision.kind.ordinal()]++;
                        states++;
                        moddedBlock = true;
                    }
                }
                if (moddedBlock) blocks++;
            }
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            LOGGER.info("relicbound: [ModdedBlockDiag] shape-aware proxy cache warmed: blocks="
                    + blocks + " states=" + states
                    + " exact=" + counts[DecisionKind.EXACT.ordinal()]
                    + " nearest=" + counts[DecisionKind.NEAREST.ordinal()]
                    + " fallback=" + counts[DecisionKind.FALLBACK_FULL.ordinal()]
                    + " dynamic=" + counts[DecisionKind.DYNAMIC.ordinal()]
                    + " empty=" + counts[DecisionKind.EMPTY.ordinal()]
                    + " exactBoxes=" + EXACT_COLLISION_BOXES.size()
                    + " in " + elapsedMs + "ms");
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "relicbound: modded block shape-aware proxy warmup failed", t);
        }
    }

    /** Audit helper used by /relics blocktest report. */
    public static ProxyAudit auditBlockState(BlockState state) {
        ProxyDecision decision = decisionForState(state);
        String display = decision.spec == null ? null : decision.spec.displayName();
        return new ProxyAudit(decision.kind.name(), display, decision.mismatch,
                decision.kind == DecisionKind.DYNAMIC, decision.kind != DecisionKind.VANILLA);
    }

    private static ProxyDecision decisionForState(BlockState state) {
        if (state == null) return new ProxyDecision(DecisionKind.VANILLA, null, 0.0);
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (id == null || MINECRAFT_NAMESPACE.equals(id.getNamespace())) {
            return new ProxyDecision(DecisionKind.VANILLA, null, 0.0);
        }
        int globalId = Block.getId(state);
        ProxyDecision existing = STATE_DECISIONS.get(globalId);
        if (existing != null) return existing;
        ProxyDecision computed = classifyState(state);
        ProxyDecision prior = STATE_DECISIONS.putIfAbsent(globalId, computed);
        return prior != null ? prior : computed;
    }

    private static ProxyDecision classifyState(BlockState state) {
        try {
            ProbeBlockGetter probe = new ProbeBlockGetter();
            VoxelShape shape;
            try {
                shape = state.getCollisionShape(probe, BlockPos.ZERO);
            } catch (Throwable ignored) {
                return new ProxyDecision(DecisionKind.DYNAMIC,
                        ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
            }
            if (probe.dynamic) {
                return new ProxyDecision(DecisionKind.DYNAMIC,
                        ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
            }
            Identifier blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            String idString = blockId == null ? "" : blockId.toString();
            InsideEffect insideEffect = BLOCK_INSIDE_EFFECTS.get(idString);
            int globalId = Block.getId(state);
            if (insideEffect != null) {
                MODDED_INSIDE_EFFECTS.put(globalId, insideEffect);
            }
            double[] stepOnEffect = BLOCK_STEP_ON_EFFECTS.get(idString);
            if (stepOnEffect != null) {
                MODDED_STEP_ON_EFFECTS.put(globalId, stepOnEffect);
            }
            boolean waterFluid = false;
            boolean lavaFluid = false;
            try {
                FluidState fluidState = state.getFluidState();
                if (fluidState != null && !fluidState.isEmpty()) {
                    waterFluid = fluidState.is(FluidTags.WATER);
                    lavaFluid = fluidState.is(FluidTags.LAVA);
                }
            } catch (Throwable ignored) {
                // Treat unknown fluid lookup as non-liquid; collision still applies.
            }
            boolean bubbleColumn = BUBBLE_COLUMN_BLOCKS.contains(idString);
            boolean climbable = false;
            boolean canGlideThrough = false;
            boolean leaves = false;
            try {
                climbable = state.is(BlockTags.CLIMBABLE);
                canGlideThrough = climbable && state.is(BlockTags.CAN_GLIDE_THROUGH);
                leaves = state.is(BlockTags.LEAVES);
            } catch (Throwable ignored) {
                // Tags may be unbound in isolated unit tests; fall back to shape proxy.
            }
            ModdedBlockShapeCatalog.ProxySpec physicsSpec = null;
            try {
                float friction = state.getBlock().getFriction();
                float speedFactor = state.getBlock().getSpeedFactor();
                float bounce = state.getBlock().getBounceRestitution();
                if (friction >= 0.985f) {
                    physicsSpec = BLUE_ICE_PROXY;
                } else if (friction >= 0.97f) {
                    physicsSpec = ICE_PROXY;
                } else if (bounce >= 0.9f) {
                    physicsSpec = SLIME_BLOCK_PROXY;
                } else if (bounce > 0.1f) {
                    physicsSpec = BED_BOUNCE_PROXY;
                } else if (Math.abs(speedFactor - 1.0f) > 1e-4f && speedFactor <= 0.5f) {
                    physicsSpec = HONEY_BLOCK_PROXY;
                }
            } catch (Throwable ignored) {
                // Fall through to tag/shape-based proxy selection.
            }
            ModdedBlockShapeCatalog.ProxySpec special = null;
            if (bubbleColumn) {
                special = BUBBLE_COLUMN_PROXY;
            } else if (climbable) {
                if (waterFluid) {
                    special = CLIMBABLE_WATER_PROXY;
                } else {
                    special = canGlideThrough ? CLIMBABLE_GLIDE_PROXY : CLIMBABLE_PROXY;
                }
            } else if (physicsSpec != null) {
                special = physicsSpec;
            } else if (leaves) {
                special = waterFluid ? LEAVES_WATER_PROXY : LEAVES_PROXY;
            } else if (waterFluid) {
                special = WATER_PROXY;
            } else if (lavaFluid) {
                special = LAVA_PROXY;
            } else if (insideEffect != null) {
                special = insideEffect.stuck() ? STUCK_PLANT_PROXY : SLOW_PLANT_PROXY;
            }
            if (!shouldProxyModdedBlock(true, shape == null || shape.isEmpty())) {
                if (special == null) {
                    return new ProxyDecision(DecisionKind.EMPTY, null, 0.0);
                }
                registerEmptyExactCollisionShape(globalId, state);
                return new ProxyDecision(DecisionKind.EMPTY, special, 0.0);
            }
            List<AABB> boxes = shape.toAabbs();
            List<AABB> exactBoxes = boxes;
            boolean usesOffset = false;
            boolean positionDependent = false;
            // Detect collision shapes that change with the block position.
            // Vanilla/modded offsetType plants (e.g. BetterNether barrel
            // cactus) move their collision box by a position-seeded offset;
            // others can implement a fully dynamic shape. Probe a handful of
            // positions with differing seeds without touching world state.
            BlockPos[] probePositions = {
                    new BlockPos(1, 0, 1),
                    new BlockPos(2, 3, 5),
                    new BlockPos(-7, 4, 11),
                    new BlockPos(19, -5, 37)
            };
            boolean hasOffset = false;
            Vec3 zeroOffset = Vec3.ZERO;
            try {
                hasOffset = state.hasOffsetFunction();
                if (hasOffset) zeroOffset = state.getOffset(BlockPos.ZERO);
            } catch (Throwable ignored) {
                hasOffset = false;
                zeroOffset = Vec3.ZERO;
            }
            List<AABB> normalisedAtZero = translatedBoxes(boxes, zeroOffset);
            boolean sawDifferentShape = false;
            for (BlockPos probePos : probePositions) {
                probe.dynamic = false;
                VoxelShape other;
                try {
                    other = state.getCollisionShape(probe, probePos);
                } catch (Throwable ignored) {
                    return new ProxyDecision(DecisionKind.DYNAMIC,
                            special != null ? special : ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
                }
                if (probe.dynamic) {
                    return new ProxyDecision(DecisionKind.DYNAMIC,
                            special != null ? special : ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
                }
                List<AABB> otherBoxes = other == null ? List.of() : other.toAabbs();
                if (sameBoxes(translatedBoxes(boxes, Vec3.ZERO),
                        translatedBoxes(otherBoxes, Vec3.ZERO))) {
                    continue;
                }
                sawDifferentShape = true;
                if (hasOffset) {
                    Vec3 offsetAt = state.getOffset(probePos);
                    if (sameBoxes(normalisedAtZero, translatedBoxes(otherBoxes, offsetAt))) {
                        usesOffset = true;
                        exactBoxes = normalisedAtZero;
                        continue;
                    }
                }
                // Shape varies by position without matching the offset
                // function; cannot use a single static exact template.
                positionDependent = true;
                break;
            }
            if (positionDependent) {
                return new ProxyDecision(DecisionKind.DYNAMIC,
                        special != null ? special : ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
            }
            if (sawDifferentShape && !usesOffset) {
                // Should be unreachable because static shapes matched above,
                // but keep the safe fallback if a shape changed in a way not
                // explained by the offset function.
                return new ProxyDecision(DecisionKind.DYNAMIC,
                        special != null ? special : ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
            }
            registerExactCollisionShape(globalId, exactBoxes, usesOffset, state);
            ModdedBlockShapeCatalog.Match match = ModdedBlockShapeCatalog.find(shape);
            DecisionKind kind = switch (match.kind()) {
                case EXACT -> DecisionKind.EXACT;
                case NEAREST -> DecisionKind.NEAREST;
                case FALLBACK_FULL -> DecisionKind.FALLBACK_FULL;
            };
            ModdedBlockShapeCatalog.ProxySpec chosen = special != null ? special : match.spec();
            double mismatch = special != null ? 0.0 : match.mismatch();
            return new ProxyDecision(kind, chosen, mismatch);
        } catch (Throwable ignored) {
            return new ProxyDecision(DecisionKind.FALLBACK_FULL,
                    ModdedBlockShapeCatalog.FULL_CUBE, 1.0);
        }
    }

    private static BlockState blockStateById(int globalId) {
        try {
            return Block.BLOCK_STATE_REGISTRY.byId(globalId);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isModdedBlock(BlockState state) {
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id != null && !MINECRAFT_NAMESPACE.equals(id.getNamespace());
    }

    private static Object airProxy(Object clientVersion, Object mapped) {
        Object cached = AIR_PROXIES.get(clientVersion);
        if (cached != null) return cached;
        Object source = mapped;
        if (source == null) {
            resolveBridge();
            if (!bridgeResolved || airStateType == null || createBlockState == null) return null;
            try {
                // StateType.AIR.createBlockState(version) returns the shared AIR instance;
                // cloneProxy below ensures that shared instance is never mutated/marked.
                source = createBlockState.invoke(airStateType, clientVersion);
            } catch (Throwable ignored) {
                return null;
            }
        }
        Object created = cloneProxy(source);
        if (created == null) return null;
        if (!setModdedProxyMarker(created)) return null;
        Object existing = AIR_PROXIES.putIfAbsent(clientVersion, created);
        return existing != null ? existing : created;
    }

    private static Object proxyPrototype(Object clientVersion,
                                         ModdedBlockShapeCatalog.ProxySpec spec) {
        if (spec == null) spec = ModdedBlockShapeCatalog.FULL_CUBE;
        ProxyKey key = new ProxyKey(clientVersion, spec);
        Object cached = PROXY_PROTOTYPES.get(key);
        if (cached != null) return cached;
        Object created = createProxyState(clientVersion, spec);
        if (created == null) return null;
        if (!setModdedProxyMarker(created)) return null;
        Object existing = PROXY_PROTOTYPES.putIfAbsent(key, created);
        return existing != null ? existing : created;
    }

    private static Object createProxyState(Object clientVersion,
                                           ModdedBlockShapeCatalog.ProxySpec spec) {
        resolveBridge();
        if (!bridgeResolved) return null;
        try {
            Object stateType = stateTypesClass.getField(spec.stateTypeField()).get(null);
            if (stateType == null || stateType == airStateType) return null;
            Object created = createBlockState.invoke(stateType, clientVersion);
            if (created == null) return null;
            // PacketEvents returns the shared static AIR/default state when a
            // type is unmapped for this client version. Clone before applying
            // any properties so shared cached states are never mutated.
            Object proxy = cloneProxy(created);
            if (proxy == null) return null;
            for (ModdedBlockShapeCatalog.ProxyProperty property : spec.properties()) {
                applyProperty(proxy, property);
            }
            Object resultingType = getType.invoke(proxy);
            if (resultingType != stateType) return null;
            return proxy;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void applyProperty(Object proxy,
                                      ModdedBlockShapeCatalog.ProxyProperty property)
            throws ReflectiveOperationException {
        Class<?> parameterType;
        Object argument;
        switch (property.kind()) {
            case BOOL -> {
                parameterType = boolean.class;
                argument = Boolean.parseBoolean(property.value());
            }
            case INT -> {
                parameterType = int.class;
                argument = Integer.parseInt(property.value());
            }
            case ENUM -> {
                Class<?> enumType = Class.forName(property.enumType());
                parameterType = enumType;
                argument = enumType.getField(property.value()).get(null);
            }
            default -> throw new IllegalStateException("Unexpected property kind");
        }
        Method setter = proxy.getClass().getMethod(property.setterName(), parameterType);
        setter.invoke(proxy, argument);
    }

    private static boolean setModdedProxyMarker(Object proxy) {
        if (proxy == null) return false;
        Field field = proxyMarkerField();
        if (field == null) return false;
        try {
            field.setBoolean(proxy, true);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean setProxySourceGlobalId(Object proxy, int globalId) {
        if (proxy == null || globalId <= 0) return false;
        Field field = proxySourceIdField();
        if (field == null) return false;
        try {
            field.setInt(proxy, globalId);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Field proxyMarkerField() {
        Field local = proxyMarkerField;
        if (local != null) return local;
        synchronized (GrimModdedBlockProxy.class) {
            if (proxyMarkerField != null) return proxyMarkerField;
            try {
                Class<?> wrappedState = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState");
                Field found = null;
                for (Field candidate : wrappedState.getDeclaredFields()) {
                    if (candidate.getType() == boolean.class
                            && (candidate.getName().equals(PROXY_MARKER_FIELD)
                            || candidate.getName().contains("moddedProxy"))) {
                        found = candidate;
                        break;
                    }
                }
                if (found != null) {
                    found.setAccessible(true);
                    proxyMarkerField = found;
                }
            } catch (Throwable ignored) {
                // Leave unresolved so a later call after PacketEvents loads can retry.
            }
        }
        return proxyMarkerField;
    }

    private static Field proxySourceIdField() {
        Field local = proxySourceIdField;
        if (local != null) return local;
        synchronized (GrimModdedBlockProxy.class) {
            if (proxySourceIdField != null) return proxySourceIdField;
            try {
                Class<?> wrappedState = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState");
                Field found = null;
                for (Field candidate : wrappedState.getDeclaredFields()) {
                    if (candidate.getType() == int.class
                            && (candidate.getName().equals(PROXY_SOURCE_ID_FIELD)
                            || candidate.getName().contains("sourceGlobalId"))) {
                        found = candidate;
                        break;
                    }
                }
                if (found != null) {
                    found.setAccessible(true);
                    proxySourceIdField = found;
                }
            } catch (Throwable ignored) {
                // Leave unresolved so a later call after PacketEvents loads can retry.
            }
        }
        return proxySourceIdField;
    }

    private static Object cloneProxy(Object proxy) {
        if (proxy == null) return null;
        resolveBridge();
        Method clone = cloneState;
        if (clone == null) return null;
        try {
            return clone.invoke(proxy);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void resolveBridge() {
        if (bridgeResolved) return;
        synchronized (GrimModdedBlockProxy.class) {
            if (bridgeResolved) return;
            try {
                Class<?> stateTypes = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.type.StateTypes");
                Class<?> stateType = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.type.StateType");
                Class<?> clientVersionClass = Class.forName(
                        "com.github.retrooper.packetevents.protocol.player.ClientVersion");
                Class<?> wrappedState = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState");
                Method create = stateType.getMethod("createBlockState", clientVersionClass);
                Method clone = wrappedState.getMethod("clone");
                Method typeGetter = wrappedState.getMethod("getType");
                Object airType = stateTypes.getField("AIR").get(null);
                stateTypesClass = stateTypes;
                createBlockState = create;
                cloneState = clone;
                getType = typeGetter;
                airStateType = airType;
                bridgeResolved = true;
            } catch (Throwable ignored) {
                stateTypesClass = null;
                createBlockState = null;
                cloneState = null;
                getType = null;
                airStateType = null;
            }
        }
    }

    private static final class ProbeBlockGetter implements BlockGetter {
        boolean dynamic;

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            dynamic = true;
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            dynamic = true;
            return Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            dynamic = true;
            return Blocks.AIR.defaultBlockState().getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }
}
