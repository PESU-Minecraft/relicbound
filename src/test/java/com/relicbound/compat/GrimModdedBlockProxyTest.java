package com.relicbound.compat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrimModdedBlockProxyTest {

    @Test
    void proxyPolicyKeepsVanillaAndNonCollidingModdedBlocksUnchanged() {
        assertFalse(GrimModdedBlockProxy.shouldProxyModdedBlock(false, false));
        assertFalse(GrimModdedBlockProxy.shouldProxyModdedBlock(false, true));
        assertFalse(GrimModdedBlockProxy.shouldProxyModdedBlock(true, true));
        assertTrue(GrimModdedBlockProxy.shouldProxyModdedBlock(true, false));
    }

    @Test
    void invalidOrMissingLookupInputsLeaveOriginalMappingUntouched() {
        Object mapped = new Object();
        assertSame(mapped, GrimModdedBlockProxy.proxyModdedBlockState(null, 1, mapped, true));
        assertSame(mapped, GrimModdedBlockProxy.proxyModdedBlockState(new Object(), 0, mapped, true));
        assertSame(mapped, GrimModdedBlockProxy.proxyModdedBlockState(new Object(), -1, mapped, true));
    }

    @Test
    void nullBlockBreakIsNotModded() {
        assertFalse(GrimModdedBlockProxy.isModdedBlockBreak(null));
        assertFalse(GrimModdedBlockProxy.isModdedProxy(null));
        assertFalse(GrimModdedBlockProxy.isModdedProxy(new Object()));
    }

    @Test
    void moddedBreakMarkerIsKeyedByIdentityAndConsumedOnce() {
        Object first = new Object();
        Object second = new Object();
        assertFalse(GrimModdedBlockProxy.consumeModdedBlockBreak(first));

        GrimModdedBlockProxy.markModdedBlockBreak(first);
        assertFalse(GrimModdedBlockProxy.consumeModdedBlockBreak(second));
        assertTrue(GrimModdedBlockProxy.consumeModdedBlockBreak(first));
        assertFalse(GrimModdedBlockProxy.consumeModdedBlockBreak(first));
    }
}
