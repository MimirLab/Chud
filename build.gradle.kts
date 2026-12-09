plugins {
    id("com.android.application") version "9.1.1" apply false
    kotlin("jvm") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
}

val stagedOutputs = providers.gradleProperty("chudOutputs").orNull
if (stagedOutputs != null) {
    allprojects {
        layout.buildDirectory.set(rootProject.file(stagedOutputs).resolve(name))
    }
}
