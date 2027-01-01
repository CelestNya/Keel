package keel

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.awt.image.BufferedImage
import java.io.File
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import javax.imageio.ImageIO

class VerifyModJarTest {
    @Test
    fun forgeChecksTheMinecraftDependencyRegardlessOfTomlFormatting(@TempDir dir: File) {
        val game = gameFor("1.16.5-forge")
        verifyModJar(forgeJar(dir, "[1.16.5]"), game, "forge")
        assertThrows(IllegalStateException::class.java) {
            verifyModJar(forgeJar(dir, "[1.16.4]"), game, "forge")
        }
    }

    private fun forgeJar(dir: File, range: String): File {
        val file = dir.resolve("forge.jar")
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes.putValue("MixinConfigs", "keel.legacy.mixins.json")
        }
        JarOutputStream(file.outputStream(), manifest).use { jar ->
            jar.putNextEntry(JarEntry("META-INF/mods.toml"))
            jar.write("""
                [[mods]]
                modId = 'keel'
                logoFile = 'keel-logo.png'

                [[dependencies.keel]]
                modId = 'forge'
                versionRange = '[36,)'

                [[dependencies.keel]]
                modId = "minecraft" # the second entry
                versionRange = "$range"

                [modproperties.keel]
                catalogueImageIcon = 'keel-icon.png'
                catalogueBackground = 'keel-banner.png'
            """.trimIndent().toByteArray())
            jar.putNextEntry(JarEntry("dev/keel/legacy/LegacyConfigScreen.class"))
            jar.putNextEntry(JarEntry("dev/keel/core/config/ConfigEditor.class"))
            jar.putNextEntry(JarEntry("dev/keel/netty/ConfigCodec.class"))
            jar.putNextEntry(JarEntry("keel.legacy.mixins.json"))
            jar.write("{}".toByteArray())
            jar.putNextEntry(JarEntry("keel-logo.png"))
            jar.putNextEntry(JarEntry("keel-icon.png"))
            jar.putNextEntry(JarEntry("keel-banner.png"))
            ImageIO.write(BufferedImage(512, 256, BufferedImage.TYPE_INT_ARGB), "png", jar)
        }
        return file
    }
}
