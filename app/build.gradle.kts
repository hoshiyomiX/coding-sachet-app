plugins {
    id("com.android.application") version "8.13.2"
    kotlin("android") version "2.2.10"
    kotlin("plugin.compose") version "2.2.10"
    kotlin("plugin.serialization") version "2.2.10"
}
val runtimeAbi = providers.gradleProperty("runtimeAbi").getOrElse("arm64-v8a")
require(runtimeAbi in setOf("arm64-v8a", "x86_64")) { "Unsupported runtime ABI: $runtimeAbi" }
val buildNumber = providers.gradleProperty("buildNumber").getOrElse("1").toInt()
val buildRevision = providers.environmentVariable("GITHUB_SHA").orElse(providers.exec {
    commandLine("git", "rev-parse", "--short=12", "HEAD")
}.standardOutput.asText.map { it.trim() }).get()
require(buildNumber in 1..2_000_000_000)
val releaseSigning = listOf("ANDROID_KEYSTORE_PATH", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD")
    .associateWith { providers.environmentVariable(it).orNull }
require(releaseSigning.values.all { it.isNullOrEmpty() } || releaseSigning.values.all { !it.isNullOrEmpty() }) {
    "Release signing requires ANDROID_KEYSTORE_PATH, ANDROID_KEYSTORE_PASSWORD, ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD"
}
android {
    namespace = "app.codingsachet"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.codingsachet"
        minSdk = 29
        // Sideload-only compatibility target. PRoot executes guest binaries from
        // private storage. Raising this needs a new runtime execution strategy.
        targetSdk = 28
        versionCode = buildNumber
        versionName = "0.1.0-dev.$buildNumber"
        buildConfigField("String", "RUNTIME_ABI", "\"$runtimeAbi\"")
        buildConfigField("String", "BUILD_REVISION", "\"${buildRevision.take(40).filter { it.isLetterOrDigit() }}\"")
    }
    splits { abi { isEnable = true; reset(); include(runtimeAbi); isUniversalApk = false } }
    buildTypes.getByName("release") {
        isMinifyEnabled = true
        isShrinkResources = true
        isDebuggable = false
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
    if (releaseSigning.values.all { !it.isNullOrEmpty() }) {
        signingConfigs {
            create("release") {
                storeFile = file(releaseSigning.getValue("ANDROID_KEYSTORE_PATH")!!)
                storePassword = releaseSigning.getValue("ANDROID_KEYSTORE_PASSWORD")
                keyAlias = releaseSigning.getValue("ANDROID_KEY_ALIAS")
                keyPassword = releaseSigning.getValue("ANDROID_KEY_PASSWORD")
            }
        }
        buildTypes.getByName("release") {
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { jniLibs.useLegacyPackaging = true; resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    lint { disable += "ExpiredTargetSdkVersion" }
}
kotlin { jvmToolchain(21); compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
// Validate only packaging inputs: compilation and JVM tests can run without the large runtime assets.
val validateRuntimeAssets by tasks.registering(Exec::class) {
    group = "verification"
    description = "Validate the prepared runtime manifest, pinned archives and native ABI before APK packaging"
    workingDir(rootProject.projectDir)
    commandLine("python3", "tools/validate_runtime.py", "--abi", runtimeAbi)
}
tasks.configureEach {
    if ((name.startsWith("merge") && name.endsWith("Assets")) ||
        (name.startsWith("package") && name.endsWith("Apk"))) {
        dependsOn(validateRuntimeAssets)
    }
}
dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test"))
}
