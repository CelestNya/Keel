package keel

enum class Terrain { ANVIL, PALETTED, HEIGHTMAPS, NAMED_NBT, NBT, COMPACT, BLOCK_BIOMES }

/** Shared inputs for settings, Stonecutter preprocessing and mod packaging. */
data class Game(
    val minecraft: String,
    val loaders: List<String>,
    val java: Int,
    val terrain: Terrain,
    val netty: String? = null,
    val launchWrapper: Boolean = false,
    val cpwFml: Boolean = false,
    val fml: Int? = null,
    val packFormat: Int? = null,
    val mcp: String? = null,
    val unobfuscated: Boolean = false,
    val extractHud: Boolean = false,
    val recordPos: Boolean = false,
    val recordLight: Boolean = false,
    val loginOptions: Boolean = false,
    val binaryPatches: Boolean = false,
) {
    val api = MinecraftApi(minecraft)
    val controller get() = if (java == 8) "legacy" else "modern"
    val netty40 get() = netty?.startsWith("4.0.") == true

    // NeoForge 47 still uses Forge entrypoints, metadata and SRG mappings.
    fun platform(loader: String) = if (loader == "neoforge" && fml == 47) "forge" else loader

    fun constants(loader: String) = Terrain.entries.associate { "terrain_" + it.name.lowercase() to (it == terrain) } + mapOf(
        "launchwrapper" to launchWrapper,
        "cpwfml" to cpwFml,
        "netty40" to netty40,
        "configuration" to api.configuration,
        "packettypes" to api.packetTypes,
        "ticknanos" to api.tickNanos,
        "debugoverlay" to api.debugOverlay,
        "deltatracker" to api.deltaTracker,
        "keyevent" to api.keyEvent,
        "keycategories" to api.keyCategories,
        "debugcategory" to api.debugCategory,
        "utilpackage" to api.utilPackage,
        "identifier" to api.identifier,
        "srg" to (platform(loader) == "forge" && mcp != null),
        "moddev" to (platform(loader) == "neoforge"),
        "extracthud" to extractHud,
        "recordpos" to recordPos,
        "recordlight" to recordLight,
        "loginoptions" to loginOptions,
    )
}

private val forge = listOf("forge")
private val fabric = listOf("fabric")
private val allLoaders = listOf("fabric", "forge", "neoforge")

val games = listOf(
    Game("1.7.10", forge, 8, Terrain.ANVIL, netty = "4.0.10", launchWrapper = true, cpwFml = true),
    Game("1.12.2", forge, 8, Terrain.PALETTED, netty = "4.1.9", launchWrapper = true),
    Game("1.16.5", listOf("forge", "fabric"), 8, Terrain.HEIGHTMAPS, netty = "4.1.25"),
    Game("1.20.1", allLoaders, 17, Terrain.NAMED_NBT, fml = 47, packFormat = 15, mcp = "1.20.1-20230612.114412"),
    Game("1.21.1", allLoaders, 21, Terrain.NBT, fml = 52, packFormat = 34),
    Game("26.2", fabric, 25, Terrain.COMPACT, unobfuscated = true,
        extractHud = true, recordPos = true),
    Game("26.3", fabric, 25, Terrain.COMPACT, unobfuscated = true,
        extractHud = true, recordPos = true, recordLight = true),
    Game("26.4", listOf("fabric", "neoforge"), 25, Terrain.BLOCK_BIOMES, unobfuscated = true,
        extractHud = true, recordPos = true,
        recordLight = true, loginOptions = true, binaryPatches = true),
)

fun gameFor(target: String) = games.single { it.minecraft == target.substringBeforeLast('-') }
