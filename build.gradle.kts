
plugins {
    id("java")
    id("net.fabricmc.fabric-loom") version("1.15.4") apply(false)
}

val MINECRAFT_VERSION by extra { "26.1.2" }
val NEOFORGE_VERSION by extra { "26.1.2.10-beta" }
val FABRIC_LOADER_VERSION by extra { "0.19.3" }
val FABRIC_API_VERSION by extra { "0.154.2+26.1.2" }

val SODIUM_DEPENDENCY_FABRIC by extra { "net.caffeinemc:sodium-fabric:0.9.2+mc26.1.2" }
val SODIUM_DEPENDENCY_NEO by extra { "net.caffeinemc:sodium-neoforge-mod:0.9.2+mc26.1.2" }

// This value can be set to null to disable Parchment.
// TODO: Re-add Parchment
val PARCHMENT_VERSION by extra { null }

// WynnIris versioning: IRIS_BASE_VERSION is the upstream Iris version this branch is
// merged up to. It's used as the mod version so Fabric/Sodium compatibility checks pass
// (it must satisfy the Iris range Sodium declares in its own fabric.mod.json).
// WYNNIRIS_VERSION is our own release counter, used in the jar filename only.
val WYNNIRIS_VERSION by extra { "1.2.1" }
val IRIS_BASE_VERSION by extra { "1.11.4" }
val MOD_VERSION by extra { IRIS_BASE_VERSION }

allprojects {
    apply(plugin = "java")
    apply(plugin = "maven-publish")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.jar {
    enabled = false
}

subprojects {
    apply(plugin = "maven-publish")

    java.toolchain.languageVersion = JavaLanguageVersion.of(25)


    // Mod metadata version — must look like a real Iris version for Sodium compatibility
    fun modVersionString(): String = "${MOD_VERSION}+mc${MINECRAFT_VERSION}"

    // User-facing jar filename version
    fun archiveVersionString(): String {
        val isReleaseBuild = project.hasProperty("build.release")
        val suffix = if (isReleaseBuild) "" else "-dev"
        return "${WYNNIRIS_VERSION}${suffix}+mc${MINECRAFT_VERSION}"
    }

    tasks.processResources {
        filesMatching("META-INF/neoforge.mods.toml") {
            expand(mapOf("version" to modVersionString()))
        }
    }

    version = modVersionString()
    group = "net.irisshaders"

    tasks.withType<JavaCompile> {
        options.encoding = "UTF-8"
        options.release.set(25)
    }

    // Disables Gradle's custom module metadata from being published to maven. The
    // metadata includes mapped dependencies which are not reasonably consumable by
    // other mod developers.
    tasks.withType<GenerateModuleMetadata>().configureEach {
        enabled = false
    }
}
