plugins { id("dev.kikugie.stonecutter") }

stonecutter active "1.16.5-forge"
stonecutter parameters {
    constants.match(current.project.substringAfterLast('-'), "fabric", "forge")
}
