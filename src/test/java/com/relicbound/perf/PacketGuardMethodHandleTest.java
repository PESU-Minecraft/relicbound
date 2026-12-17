package com.relicbound.perf;

import com.relicbound.compat.GrimPacketEventsGuardRules;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.util.ProgressionGuard;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests the cached {@code ClassValue}/{@code MethodHandle} buffer and event
 * helpers in {@link GrimPacketEventsGuardRules} plus the allocation-free
 * identifier/key parkour checks in {@link ProgressionGuard}.
 */
class PacketGuardMethodHandleTest {

    @Test
    void happyPathCapturesAndInvokesWithoutCallingReaderIndexSetter() {
        FakeBuffer buffer = new FakeBuffer(17);
        FakeEvent event = new FakeEvent(buffer, "wrapper-instance");

        assertSame(buffer, GrimPacketEventsGuardRules.eventBuffer(event));
        assertEquals("wrapper-instance", GrimPacketEventsGuardRules.lastUsedWrapper(event));
        assertEquals("REGISTRY_DATA", GrimPacketEventsGuardRules.resolvePacketTypeName(event));

        int snapshot = GrimPacketEventsGuardRules.captureReaderIndex(
                GrimPacketEventsGuardRules.eventBuffer(event));
        assertEquals(17, snapshot, "capture must return the current reader index");
        assertEquals(1, buffer.getterCalls, "capture must invoke the cached readerIndex() getter");
        assertEquals(0, buffer.setterCalls,
                "the happy-path capture/read flow must never call readerIndex(int) setter");

        // Second call uses the same cached ClassValue/MethodHandle path cleanly.
        assertEquals(17, GrimPacketEventsGuardRules.captureReaderIndex(buffer));
        assertEquals(2, buffer.getterCalls);
        assertEquals(0, buffer.setterCalls);
        assertEquals(17, buffer.readerIndex());
    }

    @Test
    void errorRecoveryInvokesReaderIndexSetterCleanly() {
        FakeBuffer buffer = new FakeBuffer(23);
        int snapshot = GrimPacketEventsGuardRules.captureReaderIndex(buffer);
        assertEquals(23, snapshot);
        assertEquals(0, buffer.setterCalls);

        // Simulate PacketEvents advancing the reader over a modded id before
        // throwing; the recovery restore must invoke readerIndex(int).
        buffer.advanceWithoutCounting(91);
        assertEquals(91, buffer.readerIndex());
        assertTrue(GrimPacketEventsGuardRules.restoreReaderIndex(buffer, snapshot),
                "restore must succeed for a valid snapshot");
        assertEquals(23, buffer.readerIndex(),
                "error recovery must restore the captured reader index");
        assertEquals(1, buffer.setterCalls,
                "error recovery must invoke readerIndex(int) exactly once");

        // Invalid inputs stay no-ops and never touch the setter.
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(null, 1));
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(buffer, -1));
        assertFalse(GrimPacketEventsGuardRules.restoreReaderIndex(new Object(), 1));
        assertEquals(1, buffer.setterCalls);
        assertEquals(-1, GrimPacketEventsGuardRules.captureReaderIndex(null));
        assertNull(GrimPacketEventsGuardRules.eventBuffer(null));
        assertNull(GrimPacketEventsGuardRules.lastUsedWrapper(null));
        assertEquals("UNKNOWN", GrimPacketEventsGuardRules.resolvePacketTypeName(null));
    }

    @Test
    void cachedEventAndContainerHandlesInvokeCleanly() {
        FakeEvent event = new FakeEvent(new FakeBuffer(3), "cached-wrapper");
        assertTrue(GrimPacketEventsGuardRules.clearLastUsedWrapper(event),
                "clearLastUsedWrapper must invoke setLastUsedWrapper(null)");
        assertNull(GrimPacketEventsGuardRules.lastUsedWrapper(event),
                "wrapper must be cleared after error recovery");
        assertEquals(1, event.setWrapperCalls);
        assertFalse(GrimPacketEventsGuardRules.clearLastUsedWrapper(null));
        assertFalse(GrimPacketEventsGuardRules.clearLastUsedWrapper(new Object()));

        FakeContainer container = new FakeContainer();
        AtomicInteger resetCalls = new AtomicInteger();
        GrimPacketEventsGuardRules.invokeCallEvent(container, event,
                resetCalls::incrementAndGet);
        assertEquals(1, container.callEventCalls,
                "invokeCallEvent must dispatch through cached callEvent handle");
        assertSame(event, container.lastEvent);
        assertEquals(1, resetCalls.get(), "resetBuffer callback must be forwarded");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> GrimPacketEventsGuardRules.invokeCallEvent(null, event, () -> {
                }));
        assertTrue(failure.getMessage().contains("cannot dispatch"),
                "null container must fail with a clear dispatch error");
    }

    @Test
    void progressionGuardIdentifierAndResourceKeyChecksMatchStringParity() {
        Identifier parkour = Identifier.fromNamespaceAndPath("relicbound", "parkour");
        assertTrue(ProgressionGuard.isParkourDimension(parkour),
                "Identifier check must accept relicbound:parkour");
        assertTrue(ProgressionGuard.isParkourDimension("relicbound:parkour"),
                "String check must accept relicbound:parkour");
        assertFalse(ProgressionGuard.isParkourDimension((Identifier) null));
        assertFalse(ProgressionGuard.isParkourDimension((String) null));

        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, parkour);
        assertTrue(TournamentManager.PARKOUR_DIMENSION.equals(key),
                "ResourceKey created from the identifier must equal PARKOUR_DIMENSION");
        assertTrue(ProgressionGuard.isParkourDimension(
                        TournamentManager.PARKOUR_DIMENSION.identifier()),
                "the live PARKOUR_DIMENSION identifier must pass the allocation-free check");
        assertFalse(ProgressionGuard.isParkourDimension(
                ResourceKey.create(Registries.DIMENSION,
                        Identifier.fromNamespaceAndPath("relicbound", "overworld")).identifier()));

        String[][] cases = {
                {"", "minecraft:overworld", "relicbound:parkour",
                        "relicbound:parkour_extra", "relicbound:Parkour",
                        "other:parkour", "minecraft:relicbound:parkour"},
                {"relicbound:parkour", "relicbound:parkour", "relicbound:parkour",
                        "relicbound:parkour", "relicbound:parkour", "relicbound:parkour",
                        "relicbound:parkour"}
        };
        for (int i = 0; i < cases[0].length; i++) {
            String id = cases[0][i];
            boolean expected = id.equals(cases[1][i]);
            boolean fromString = ProgressionGuard.isParkourDimension(id);
            assertEquals(expected, fromString, "String parkour check for " + id);
            Identifier parsed = Identifier.tryParse(id);
            if (parsed != null) {
                assertEquals(fromString, ProgressionGuard.isParkourDimension(parsed),
                        "Identifier and String parkour checks must agree for " + id);
            }
            assertEquals(expected, ProgressionGuard.evaluateProgressionSuppression(
                            false, false, false, false, false, false, id),
                    "String overload suppression for " + id);
            assertEquals(ProgressionGuard.evaluateProgressionSuppression(
                            false, false, false, false, false, false, expected),
                    ProgressionGuard.evaluateProgressionSuppression(
                            false, false, false, false, false, false, id),
                    "boolean parkour overload must match the dimension-id overload for " + id);
        }
        // Repeated evaluation stays stable with no parsed/allocation side effects.
        boolean expectedParkour = ProgressionGuard.isParkourDimension(parkour);
        for (int i = 0; i < 1000; i++) {
            assertEquals(expectedParkour, ProgressionGuard.isParkourDimension(parkour));
            assertEquals(expectedParkour,
                    ProgressionGuard.isParkourDimension(parkour.getNamespace() + ":"
                            + parkour.getPath()));
        }
    }

    // --- local stand-ins for PacketEvents / Netty types (not on test classpath) ---

    public static final class FakeBuffer {
        private int readerIndex;
        int getterCalls;
        int setterCalls;

        FakeBuffer(int readerIndex) {
            this.readerIndex = readerIndex;
        }

        public int readerIndex() {
            this.getterCalls++;
            return this.readerIndex;
        }

        public FakeBuffer readerIndex(int readerIndex) {
            this.setterCalls++;
            this.readerIndex = readerIndex;
            return this;
        }

        void advanceWithoutCounting(int index) {
            this.readerIndex = index;
        }
    }

    public static final class FakePacketType {
        public String getName() {
            return "REGISTRY_DATA";
        }

        @Override
        public String toString() {
            return "PacketServerTags";
        }
    }

    public static final class FakeEvent {
        private final FakeBuffer byteBuf;
        private Object lastUsedWrapper;
        int setWrapperCalls;

        FakeEvent(FakeBuffer byteBuf, Object lastUsedWrapper) {
            this.byteBuf = byteBuf;
            this.lastUsedWrapper = lastUsedWrapper;
        }

        public FakePacketType getPacketType() {
            return new FakePacketType();
        }

        public Object getByteBuf() {
            return this.byteBuf;
        }

        public Object getLastUsedWrapper() {
            return this.lastUsedWrapper;
        }

        public void setLastUsedWrapper(Object wrapper) {
            this.setWrapperCalls++;
            this.lastUsedWrapper = wrapper;
        }
    }

    public static final class FakeContainer {
        int callEventCalls;
        Object lastEvent;

        public void callEvent(Object event, Runnable resetBuffer) {
            this.callEventCalls++;
            this.lastEvent = event;
            if (resetBuffer != null) resetBuffer.run();
        }
    }
}
