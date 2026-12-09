plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.chud.android"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.chud.android"
        minSdk = 34
        targetSdk = 36
        versionCode = 76
        versionName = "0.1.75"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        compose = true
    }
}

// Build the pinned source codec outside the checkout and verify its cached artifact
// before Gradle consumes it. The first build needs the native toolchain in the runbook.
val imageCodecStage = providers.environmentVariable("CHUD_BUILD_ROOT")
    .orElse(providers.environmentVariable("XDG_CACHE_HOME").map { "$it/chud/build" })
    .orElse(providers.systemProperty("user.home").map { "$it/.cache/chud/build" })
val imageCodecArtifact = imageCodecStage.map { file("$it/native-image/avif.aar") }
val prepareImageCodec = tasks.register<Exec>("prepareImageCodec") {
    inputs.file(rootProject.file("scripts/build-image-codec.py"))
    inputs.dir(rootProject.file("native/image"))
    outputs.file(imageCodecArtifact)
    outputs.upToDateWhen { false } // The builder verifies its recipe/artifact before its fast cache return.
    environment("JAVA_HOME", System.getProperty("java.home"))
    commandLine("python3", rootProject.file("scripts/build-image-codec.py"), "--stage", imageCodecStage.get())
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.webkit:webkit:1.14.0")
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-session:1.8.0")
    implementation("androidx.compose.material3:material3")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation(files(imageCodecArtifact).builtBy(prepareImageCodec))
    implementation("io.github.erweixin:ratex-android:0.1.16")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("org.commonmark:commonmark:0.24.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.24.0")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
