package keel

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MinecraftApiTest {
    @Test
    fun earlyLoginIncludesReforgedAndForgifiedNetworkingAddons() {
        assertTrue(gameFor("1.19.2-forge").fabricLogin("forge"))
        assertFalse(gameFor("1.19.3-forge").fabricLogin("forge"))
        assertTrue(gameFor("1.19.2-fabric").fabricLogin("fabric"))
        assertTrue(gameFor("1.21.1-neoforge").fabricLogin("neoforge"))
        assertFalse(gameFor("1.21.1-forge").fabricLogin("forge"))
        assertTrue(gameFor("26.3-fabric").fabricLogin("fabric"))
        assertFalse(gameFor("26.4-fabric").fabricLogin("fabric"))
    }

    @Test
    fun cipherExtensionIncludesKryptonAndPluto() {
        assertTrue(gameFor("1.21.11-fabric").constants("fabric").getValue("cipher_extension"))
        assertTrue(gameFor("1.19.2-forge").constants("forge").getValue("cipher_extension"))
        assertFalse(gameFor("1.21.1-neoforge").constants("neoforge").getValue("cipher_extension"))
        assertFalse(gameFor("26.4-fabric").constants("fabric").getValue("cipher_extension"))
    }

    @Test
    fun configurationAndBatchesPrecedePacketTypes() {
        val before = MinecraftApi("1.20.1")
        assertFalse(before.configuration || before.chunkBatches || before.debugOverlay)
        val first = MinecraftApi("1.20.2")
        assertTrue(first.configuration && first.chunkBatches && first.debugOverlay)
        assertFalse(first.tickNanos)
        assertTrue(MinecraftApi("1.20.3").tickNanos)
        assertFalse(MinecraftApi("1.20.4").packetTypes)
        assertTrue(MinecraftApi("1.20.5").packetTypes)
    }

    @Test
    fun hudDeltaArgumentChangesIndependentlyOfPacketTypes() {
        assertFalse(MinecraftApi("1.20.6").deltaTracker)
        assertTrue(MinecraftApi("1.21").deltaTracker)
        assertTrue(MinecraftApi("26.3").deltaTracker)
        assertFalse(MinecraftApi("26.4").deltaTracker)
    }

    @Test
    fun keyEventsPrecedeTheDebugCategoryAndIdentifierRename() {
        assertFalse(MinecraftApi("1.21.8").keyEvent)
        val first = MinecraftApi("1.21.9")
        assertTrue(first.keyEvent && first.keyCategories)
        val patch = MinecraftApi("1.21.10")
        assertTrue(patch.keyEvent)
        assertFalse(patch.debugCategory || patch.utilPackage || patch.identifier)
        val last = MinecraftApi("1.21.11")
        assertTrue(last.debugCategory && last.utilPackage && last.identifier)
    }

    @Test
    fun loaderMetadataAndClientApisChangeAtSeparateBoundaries() {
        assertFalse(MinecraftApi("1.20.4").neoForgeToml)
        assertTrue(MinecraftApi("1.20.5").neoForgeToml)
        assertFalse(MinecraftApi("1.21.5").matrixStack2d)
        assertTrue(MinecraftApi("1.21.6").matrixStack2d)
        assertFalse(MinecraftApi("1.21.8").playerNameAndId)
        assertTrue(MinecraftApi("1.21.9").playerNameAndId)
        assertFalse(MinecraftApi("26.1.2").separateHud)
        assertTrue(MinecraftApi("26.2").separateHud)
    }

    @Test
    fun stonecutterSelectsMixedApiGenerations() {
        val early = Game("1.20.4", listOf("fabric"), 17, Terrain.NBT).constants("fabric")
        assertTrue(early.getValue("configuration") && early.getValue("ticknanos"))
        assertFalse(early.getValue("packettypes") || early.getValue("deltatracker"))
        val later = gameFor("1.21.10-fabric").constants("fabric")
        assertTrue(later.getValue("keyevent") && later.getValue("deltatracker"))
        assertFalse(later.getValue("extracthud") || later.getValue("debugcategory"))
    }
}
