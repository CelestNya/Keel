package dev.ascherslink.legacy.config;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StartupDefaultsTest {
    @Test void fillsReadTimeoutOnlyWhenAbsent() {
        String previous = System.getProperty(StartupDefaults.READ_TIMEOUT_PROPERTY);
        try {
            System.clearProperty(StartupDefaults.READ_TIMEOUT_PROPERTY);
            StartupDefaults.applyReadTimeoutFallback();
            assertEquals("120", System.getProperty(StartupDefaults.READ_TIMEOUT_PROPERTY));

            System.setProperty(StartupDefaults.READ_TIMEOUT_PROPERTY, "45");
            StartupDefaults.applyReadTimeoutFallback();
            assertEquals("45", System.getProperty(StartupDefaults.READ_TIMEOUT_PROPERTY),
                    "an explicit user value must never be overwritten");
        } finally {
            if (previous == null) System.clearProperty(StartupDefaults.READ_TIMEOUT_PROPERTY);
            else System.setProperty(StartupDefaults.READ_TIMEOUT_PROPERTY, previous);
        }
    }
}
