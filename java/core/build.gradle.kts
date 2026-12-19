plugins {
    id("nettest.java-library")
}

description = "Loader-independent runtime: configuration, logging and the native bridge."

val natives = configurations.dependencyScope("natives")
val nativesPath = configurations.resolvable("nativesPath") { extendsFrom(natives.get()) }

dependencies {
    natives(project(path = ":native", configuration = "nativeResources"))
}

sourceSets.main {
    resources.srcDir(nativesPath)
}
