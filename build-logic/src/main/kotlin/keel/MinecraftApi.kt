package keel

/** API boundaries for numbered releases. Only entries in games create build targets. */
class MinecraftApi(minecraft: String) {
    private val version = Runtime.Version.parse(minecraft)
    private fun since(first: String) = version >= Runtime.Version.parse(first)

    val configuration = since("1.20.2")
    val chunkBatches = since("1.20.2")
    val tickNanos = since("1.20.3")
    val packetTypes = since("1.20.5")
    val identifier = since("1.21.11")
    val neoForgeToml = since("1.20.5")

    val debugOverlay = since("1.20.2")
    val matrixStack2d = since("1.21.6")
    val playerNameAndId = since("1.21.9")
    val separateHud = since("26.2")
    val deltaTracker = since("1.21") && !since("26.4")
    val keyEvent = since("1.21.9")
    val keyCategories = since("1.21.9")
    val debugCategory = since("1.21.11")
    val utilPackage = since("1.21.11")
}
