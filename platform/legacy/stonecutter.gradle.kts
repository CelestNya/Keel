import keel.gameFor

plugins {
    id("dev.kikugie.stonecutter")
    id("keel.minecraft") apply false
}

stonecutter active "1.16.5-forge"
stonecutter parameters {
    val loader = current.project.substringAfterLast('-')
    constants.putAll(gameFor(current.project).constants(loader))
    constants.match(loader, "fabric", "forge")
}
