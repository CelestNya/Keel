package dev.ascherslink.legacy.hook;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoReconnectTest {
    @AfterEach void clearState() throws Exception {
        set("stage", 0);
        set("activeKey", "");
        set("autoAttempt", false);
        set("userCancelled", false);
    }

    @Test void manualAttemptStartsNewRetryBudget() throws Exception {
        set("stage", 2);
        set("activeKey", "example.test:25565");
        set("userCancelled", true);

        AutoReconnect.noteAttemptStarted();

        assertEquals(0, get("stage"), "a manual join must start the retry sequence over");
        assertEquals("", get("activeKey"));
        assertFalse((Boolean) get("userCancelled"), "manual retry clears the previous cancel");
    }

    @Test void ownRetryAttemptKeepsStageSoThreeAttemptsRemainTheCap() throws Exception {
        set("stage", 1);
        set("activeKey", "example.test:25565");
        set("autoAttempt", true);

        AutoReconnect.noteAttemptStarted();

        assertEquals(1, get("stage"), "auto retry must not reset its own remaining attempts");
        assertEquals("example.test:25565", get("activeKey"));
        assertFalse((Boolean) get("autoAttempt"), "one-shot flag is consumed by the hook");
    }

    @Test void enteringPlayEndsTheEpisode() throws Exception {
        set("stage", 2);
        set("activeKey", "example.test:25565");
        set("autoAttempt", true);
        set("userCancelled", true);

        AutoReconnect.markJoinSuccess();

        assertEquals(0, get("stage"));
        assertEquals("", get("activeKey"));
        assertFalse((Boolean) get("userCancelled"));
        assertFalse((Boolean) get("autoAttempt"));
    }

    @Test void userCancelIsRememberedUntilAnotherAttempt() throws Exception {
        set("userCancelled", false);
        AutoReconnect.markUserCancel();
        assertTrue((Boolean) get("userCancelled"));
        AutoReconnect.noteAttemptStarted();
        assertFalse((Boolean) get("userCancelled"));
    }

    private static Object get(String name) throws Exception {
        Field field = AutoReconnect.class.getDeclaredField(name);
        field.setAccessible(true);
        synchronized (AutoReconnect.class) { return field.get(null); }
    }

    private static void set(String name, Object value) throws Exception {
        Field field = AutoReconnect.class.getDeclaredField(name);
        field.setAccessible(true);
        synchronized (AutoReconnect.class) { field.set(null, value); }
    }
}
