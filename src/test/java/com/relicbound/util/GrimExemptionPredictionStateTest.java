package com.relicbound.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Verifies that GrimAC's accumulated prediction advantage is cleared both on
 * grant and on restore, using a fake reflective holder that mimics the exact
 * GrimAC 2.3.75 field/method contracts.
 */
class GrimExemptionPredictionStateTest {

    public static final class FakeOffsetHandler {
        private double advantageGained = 4.0;
    }

    public static final class FakeCheckManager {
        final FakeOffsetHandler offsetHandler = new FakeOffsetHandler();

        public Object get(Class<?> type) {
            return type == FakeOffsetHandler.class ? offsetHandler : null;
        }
    }

    public static final class FakeGrimPlayer {
        public final FakeCheckManager checkManager = new FakeCheckManager();
        public boolean disableGrim;
        int transactions;

        public void sendTransaction() {
            transactions++;
        }
    }

    private static final String[] FIELDS = {
            "grimPlayerCheckManager", "sendTransactionMethod", "offsetHandlerClass",
            "checkManagerGet", "offsetHandlerAdvantageGained", "disableGrimField"
    };

    private final Object[] saved = new Object[FIELDS.length];

    @AfterEach
    void restoreReflectionFields() throws Exception {
        for (int i = 0; i < FIELDS.length; i++) {
            Field field = GrimExemption.class.getDeclaredField(FIELDS[i]);
            field.setAccessible(true);
            field.set(null, saved[i]);
        }
    }

    @Test
    void restoreToActiveCheckingResetsAdvantageAndSendsTransaction() throws Exception {
        installFakeHooks();
        FakeGrimPlayer player = new FakeGrimPlayer();
        player.disableGrim = false;

        GrimExemption.resetPredictionState(player);

        assertEquals(0.0, player.checkManager.offsetHandler.advantageGained, 1.0E-9,
                "advantageGained must be zeroed so offsets never linger");
        assertEquals(1, player.transactions,
                "active checking must start with a fresh transaction boundary");
    }

    @Test
    void resetWhileStillDisabledClearsAdvantageWithoutTransaction() throws Exception {
        installFakeHooks();
        FakeGrimPlayer player = new FakeGrimPlayer();
        player.disableGrim = true;

        GrimExemption.resetPredictionState(player);

        assertEquals(0.0, player.checkManager.offsetHandler.advantageGained, 1.0E-9);
        assertEquals(0, player.transactions,
                "no transaction is sent while disableGrim is still true");
    }

    @Test
    void resetIsSafeWithMissingInternalsOrNullPlayer() {
        GrimExemption.resetPredictionState(null);
        GrimExemption.resetPredictionState(new FakeGrimPlayer());
    }

    private void installFakeHooks() throws Exception {
        captureField("grimPlayerCheckManager");
        captureField("sendTransactionMethod");
        captureField("offsetHandlerClass");
        captureField("checkManagerGet");
        captureField("offsetHandlerAdvantageGained");
        captureField("disableGrimField");

        Field checkManagerField = FakeGrimPlayer.class.getField("checkManager");
        Field disableField = FakeGrimPlayer.class.getField("disableGrim");
        Method sendTransaction = FakeGrimPlayer.class.getMethod("sendTransaction");
        Method checkManagerGet = FakeCheckManager.class.getMethod("get", Class.class);
        Field advantage = FakeOffsetHandler.class.getDeclaredField("advantageGained");
        advantage.setAccessible(true);

        setStatic("grimPlayerCheckManager", checkManagerField);
        setStatic("sendTransactionMethod", sendTransaction);
        setStatic("offsetHandlerClass", FakeOffsetHandler.class);
        setStatic("checkManagerGet", checkManagerGet);
        setStatic("offsetHandlerAdvantageGained", advantage);
        setStatic("disableGrimField", disableField);
    }

    private void captureField(String name) throws Exception {
        int index = indexOf(name);
        Field field = GrimExemption.class.getDeclaredField(name);
        field.setAccessible(true);
        saved[index] = field.get(null);
    }

    private void setStatic(String name, Object value) throws Exception {
        Field field = GrimExemption.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    private static int indexOf(String name) {
        for (int i = 0; i < FIELDS.length; i++) {
            if (FIELDS[i].equals(name)) return i;
        }
        throw new IllegalArgumentException(name);
    }
}
