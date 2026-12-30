package dev.keel.mc.neoforge;

//? if neofml && =1.21.1 {
/*import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SableCompatTest {
    @Test
    void onlyAnActivePipelineOnTheGamePortPreventsQuic() {
        assertTrue(SableCompat.reservesPort(0, 25565, () -> false));
        assertTrue(SableCompat.reservesPort(25565, 25565, () -> false));
        assertFalse(SableCompat.reservesPort(25566, 25565, () -> false));
        assertFalse(SableCompat.reservesPort(0, 25565, () -> true));
        assertFalse(SableCompat.reservesPort(0, 25565, null));
        assertFalse(SableCompat.reservesPort(0, 25565, () -> { throw new IllegalStateException(); }));
    }
}
*///?}
