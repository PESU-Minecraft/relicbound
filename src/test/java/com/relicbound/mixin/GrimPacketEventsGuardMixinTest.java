package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the pure name/exception helpers in
 * {@link GrimPacketEventsGuardRules}. PacketEvents itself is not on the test
 * classpath, so these tests model its exception simple names and packet-type
 * enums with local fakes.
 */
class GrimPacketEventsGuardMixinTest {

    @Test
    void realPacketTypeNamesAreRecognised() {
        List<String> names = List.of(
                "REGISTRY_DATA",
                "CONFIGURATION_END",
                "UPDATE_TAGS",
                "TAGS",
                "WINDOW_ITEMS",
                "SET_SLOT",
                "ENTITY_EQUIPMENT",
                "ENTITY_METADATA",
                "SPAWN_ENTITY",
                "CHUNK_DATA",
                "DECLARE_RECIPES",
                "UPDATE_RECIPES",
                "UPDATE_ADVANCEMENTS",
                "JOIN_GAME"
        );
        for (String name : names) {
            assertTrue(GrimPacketEventsGuardRules.isKnownModdedOutboundPacket(name),
                    name + " should be a known modded outbound packet");
        }
    }

    @Test
    void wrapperListenerClassNamesAreNotPacketTypeNames() {
        // These are the old allowlist entries. getPacketType().getName() never
        // returns them, which is exactly the bug this guard fixes.
        assertFalse(GrimPacketEventsGuardRules.isKnownModdedOutboundPacket("PacketServerTags"));
        assertFalse(GrimPacketEventsGuardRules.isKnownModdedOutboundPacket("CompensatedInventory"));
        assertFalse(GrimPacketEventsGuardRules.isKnownModdedOutboundPacket("PacketEntityReplication"));
        assertFalse(GrimPacketEventsGuardRules.isKnownModdedOutboundPacket(null));
    }

    @Test
    void outboundForwardingIsSafeForEveryPacketType() {
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                true, "SOME_FUTURE_PACKET", new NullPointerException("decode failed")));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                true, "REGISTRY_DATA", new PacketProcessException(new NbtCodecException("modded"))));
    }

    @Test
    void inboundForwardingStaysRestrictedToInventoryLikePackets() {
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", new PacketProcessException(new NbtCodecException("modded"))));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", new NullPointerException(
                        "StateTypes.getMappedById returned null")));
        // Movement/attack/bad packets must never be swallowed.
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "PLAYER_POSITION", new PacketProcessException(new NbtCodecException("modded"))));
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "ATTACK", new PacketProcessException(new NbtCodecException("modded"))));
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", new IllegalArgumentException("not a decode failure")));
    }

    @Test
    void packetTypeNameUsesGetNameNotToString() {
        FakeEvent event = new FakeEvent();
        assertEquals("REGISTRY_DATA", GrimPacketEventsGuardRules.resolvePacketTypeName(event));
    }

    @Test
    void encoderSafetyNetOnlySuppressesModdedPacketProcessFailures() {
        assertTrue(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new PacketProcessException(new NbtCodecException("betterend:amber_sphere"))));
        assertTrue(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new PacketProcessException(new NullPointerException(
                        "Cannot invoke StateTypes.getMappedById"))));
        // Real protocol failures and protected disconnect semantics stay intact.
        assertFalse(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new IllegalStateException("unrelated server bug")));
        assertFalse(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new PacketProcessException(new CancelPacketException())));
        assertFalse(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new InvalidDisconnectPacketSend()));
    }

    @Test
    void grimPluginGatesBothGuardMixinsOnGrimPresence() {
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimPacketEventsGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("PacketEventsEncoderGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimItemConversionGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "PacketEventsInventoryReencodeGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.PacketEventsEncoderGuardMixin"));
        assertFalse(RelicboundMixinPlugin.isGrimPacketEventsMixin("ServerExplosionMixin"));
    }

    // ------------------------------------------------------------------
    // S5/x: modded conversion must never erase a real item with AIR
    // ------------------------------------------------------------------

    @Test
    void itemCarryingOutboundPacketsAreForcedBackToRawBytes() {
        for (String name : List.of("SET_SLOT", "WINDOW_ITEMS",
                "SET_PLAYER_INVENTORY", "ENTITY_EQUIPMENT")) {
            assertTrue(GrimPacketEventsGuardRules.isInventoryResyncPacket(name), name);
            assertTrue(GrimPacketEventsGuardRules.shouldBypassWrapperReencode(name), name);
        }
        // Unrelated packets keep PacketEvents' normal re-encode semantics.
        assertFalse(GrimPacketEventsGuardRules.isInventoryResyncPacket("PLAYER_POSITION"));
        assertFalse(GrimPacketEventsGuardRules.shouldBypassWrapperReencode("SET_TITLE_TEXT"));
        assertFalse(GrimPacketEventsGuardRules.shouldBypassWrapperReencode(null));
    }

    @Test
    void corruptEmptyConversionIsOnlyAnAirResultFromARealItem() {
        assertTrue(GrimPacketEventsGuardRules.isCorruptEmptyConversion(false, true));
        assertFalse(GrimPacketEventsGuardRules.isCorruptEmptyConversion(true, true));
        assertFalse(GrimPacketEventsGuardRules.isCorruptEmptyConversion(false, false));
        // A real item that converted successfully is left alone.
        assertFalse(GrimPacketEventsGuardRules.isCorruptEmptyConversion(true, false));
    }

    @Test
    void reflectiveStackHelpersRecogniseEmptyAndDescribeSafely() {
        assertTrue(GrimPacketEventsGuardRules.isStackEmpty(null));
        assertTrue(GrimPacketEventsGuardRules.isStackEmpty(new FakeEmptyStack()));
        assertFalse(GrimPacketEventsGuardRules.isStackEmpty(new FakeFullStack()));
        assertEquals("empty", GrimPacketEventsGuardRules.describeStack(new FakeEmptyStack()));
        assertEquals("relicbound:soulreaper_bow", GrimPacketEventsGuardRules.describeStack(
                new FakeFullStack("relicbound:soulreaper_bow")));
        assertEquals("null", GrimPacketEventsGuardRules.describeStack(null));
    }

    @Test
    void vanillaResyncRequestsAreThrottledPerPlayer() {
        UUID player = UUID.randomUUID();
        long now = 10_000L;
        assertTrue(GrimPacketEventsGuardRules.shouldRequestVanillaResync(player, now));
        assertFalse(GrimPacketEventsGuardRules.shouldRequestVanillaResync(player, now + 500L));
        assertTrue(GrimPacketEventsGuardRules.shouldRequestVanillaResync(player, now + 1500L));
        assertFalse(GrimPacketEventsGuardRules.shouldRequestVanillaResync(null, now));
    }

    @Test
    void lastUsedWrapperIsResolvedReflectively() {
        Object wrapper = new Object();
        FakeEventWithWrapper event = new FakeEventWithWrapper(null, wrapper);
        assertEquals(wrapper, GrimPacketEventsGuardRules.lastUsedWrapper(event));
        assertEquals(null, GrimPacketEventsGuardRules.lastUsedWrapper(new Object()));
    }

    @Test
    void windowItemsAndSetSlotAreCoveredForP0() {
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                true, "WINDOW_ITEMS", new PacketProcessException(new NbtCodecException("modded"))));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                true, "SET_SLOT", new PacketProcessException(new NullPointerException(
                        "StateTypes.getMappedById"))));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", new PacketProcessException(new NbtCodecException("modded"))));
    }

    /**
     * Exact S2.8 regression shape: clicking a modded item in the /relics testkit
     * chest sends CLICK_WINDOW whose hashed stack carries the modded item id.
     * PacketEvents' {@code IRegistry.getByIdOrThrow} throws
     * {@code IllegalArgumentException("Can't resolve #1539 (V_26_2) in
     * 'minecraft:item'")}, PacketWrapper wraps it in a PacketProcessException,
     * and both the inbound dispatch guard and the encoder safety net must
     * treat it as a modded decode rather than an "Invalid packet" kick.
     */
    @Test
    void moddedItemRegistryResolutionFailureIsForwardedInbound() {
        PacketProcessException s28 = new PacketProcessException(
                new IllegalArgumentException(
                        "Can't resolve #1539 (V_26_2) in 'minecraft:item'"));

        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", s28));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CREATIVE_INVENTORY_ACTION", s28));
        assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "USE_ITEM", s28));
        assertTrue(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(s28));

        // The same registry failure on movement/attack packets must still be
        // rethrown so GrimAC's movement/anti-cheat checks stay untouched.
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "PLAYER_POSITION", s28));
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "ATTACK", s28));
    }

    @Test
    void allModdedRegistryResolutionFailuresAreRecognised() {
        for (String registry : List.of(
                "minecraft:item",
                "minecraft:block",
                "minecraft:entity_type",
                "minecraft:particle_type",
                "minecraft:data_component_type")) {
            PacketProcessException failure = new PacketProcessException(
                    new IllegalArgumentException(
                            "Can't resolve #1539 (V_26_2) in '" + registry + "'"));
            assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                    false, "CLICK_WINDOW", failure), registry);
            assertTrue(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(failure),
                    registry);
        }
        // A genuinely malformed inventory packet whose decoder fails for a
        // non-registry reason must still keep vanilla/PacketEvents protection.
        assertFalse(GrimPacketEventsGuardRules.shouldForwardFailure(
                false, "CLICK_WINDOW", new PacketProcessException(
                        new IllegalArgumentException("Slot 99 out of range"))));
        assertFalse(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(
                new PacketProcessException(
                        new IllegalArgumentException("Slot 99 out of range"))));
    }

    @Test
    void namedAndAlternateRegistryResolutionMessagesAreRecognised() {
        for (String message : List.of(
                // getByNameOrThrow form (named id, no '#')
                "Can't resolve 'betterend:amber_sphere' in 'minecraft:item'",
                "Cannot resolve 'mythicmetals:orichalcum_ingot' in 'minecraft:item'",
                "Unable to resolve 'relic:relic' in 'minecraft:block'",
                // numeric form with another version token
                "Cannot resolve #9999 (1.21.4) in 'minecraft:block'",
                "can't resolve #42 (V_1_21_4) in 'minecraft:enchantment'")) {
            PacketProcessException failure = new PacketProcessException(
                    new IllegalArgumentException(message));
            assertTrue(GrimPacketEventsGuardRules.shouldForwardFailure(
                    false, "CLICK_WINDOW", failure), message);
            assertTrue(GrimPacketEventsGuardRules.shouldSuppressEncoderClose(failure),
                    message);
        }
    }

    @Test
    void guardRulesMustLiveOutsideTheMixinPackage() {
        // P0: Mixin refuses to load helpers from the configured mixin package,
        // which made the redirect throw before WINDOW_ITEMS could be forwarded.
        assertEquals("com.relicbound.compat",
                GrimPacketEventsGuardRules.class.getPackageName());
    }

    @Test
    void readerIndexSnapshotRestoresAfterPartialModdedDecode() {
        FakeBuffer buffer = new FakeBuffer(11);
        int snapshot = GrimPacketEventsGuardRules.captureReaderIndex(buffer);
        assertEquals(11, snapshot);

        // PacketEvents advanced the reader over an unknown modded item id
        // before throwing; the original bytes must still be readable.
        buffer.readerIndex(37);
        assertTrue(GrimPacketEventsGuardRules.restoreReaderIndex(buffer, snapshot));
        assertEquals(11, buffer.readerIndex());
    }

    @Test
    void readerIndexHelpersAreSafeWhenBufferIsUnavailable() {
        assertEquals(-1, GrimPacketEventsGuardRules.captureReaderIndex(null));
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(null, 4));
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(new Object(), 4));
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(new FakeBuffer(0), -1));
    }

    @Test
    void eventBufferIsResolvedReflectively() {
        FakeBuffer buffer = new FakeBuffer(5);
        FakeEventWithBuffer event = new FakeEventWithBuffer(buffer);
        assertEquals(buffer, GrimPacketEventsGuardRules.eventBuffer(event));
        assertEquals(5, GrimPacketEventsGuardRules.captureReaderIndex(
                GrimPacketEventsGuardRules.eventBuffer(event)));
        assertEquals(null, GrimPacketEventsGuardRules.eventBuffer(null));
    }

    // --- local stand-ins for PacketEvents types (not on the test classpath) ---

    static class PacketProcessException extends RuntimeException {
        PacketProcessException(Throwable cause) {
            super(cause);
        }
    }

    static class NbtCodecException extends RuntimeException {
        NbtCodecException(String message) {
            super(message);
        }
    }

    static class CancelPacketException extends RuntimeException {
    }

    static class InvalidDisconnectPacketSend extends RuntimeException {
    }

    public static final class FakeEvent {
        public FakeType getPacketType() {
            return new FakeType();
        }
    }

    public static final class FakeType {
        public String getName() {
            return "REGISTRY_DATA";
        }

        @Override
        public String toString() {
            return "PacketServerTags";
        }
    }

    /** Minimal Netty ByteBuf reader-index stand-in. */
    public static final class FakeBuffer {
        private int readerIndex;

        FakeBuffer(int readerIndex) {
            this.readerIndex = readerIndex;
        }

        public int readerIndex() {
            return readerIndex;
        }

        public FakeBuffer readerIndex(int readerIndex) {
            this.readerIndex = readerIndex;
            return this;
        }
    }

    public static final class FakeEventWithBuffer {
        private final Object byteBuf;

        FakeEventWithBuffer(Object byteBuf) {
            this.byteBuf = byteBuf;
        }

        public Object getByteBuf() {
            return byteBuf;
        }
    }

    public static class FakeEmptyStack {
        public boolean isEmpty() {
            return true;
        }
    }

    public static class FakeFullStack {
        private final String label;

        FakeFullStack() {
            this("relicbound:soulreaper_bow");
        }

        FakeFullStack(String label) {
            this.label = label;
        }

        public boolean isEmpty() {
            return false;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** Buffered event that also exposes a cached PacketEvents-style wrapper. */
    public static final class FakeEventWithWrapper {
        private final Object byteBuf;
        private final Object lastUsedWrapper;

        FakeEventWithWrapper(Object lastUsedWrapper) {
            this(null, lastUsedWrapper);
        }

        FakeEventWithWrapper(Object byteBuf, Object lastUsedWrapper) {
            this.byteBuf = byteBuf;
            this.lastUsedWrapper = lastUsedWrapper;
        }

        public Object getByteBuf() {
            return byteBuf;
        }

        public Object getLastUsedWrapper() {
            return lastUsedWrapper;
        }
    }
}
