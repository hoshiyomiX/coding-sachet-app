import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.provider.Property
import org.gradle.api.tasks.*
import org.gradle.process.ExecOperations
import javax.inject.Inject

plugins {
    id("com.android.application") version "8.13.2"
    kotlin("android") version "2.2.10"
    kotlin("plugin.compose") version "2.2.10"
    kotlin("plugin.serialization") version "2.2.10"
}

abstract class StageRuntimeInputs @Inject constructor(
    private val execOperations: ExecOperations,
    private val fileOperations: FileSystemOperations,
) : DefaultTask() {
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sharedDirectory: DirectoryProperty
    @get:Optional @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val standaloneDirectory: DirectoryProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE)
    abstract val verifiedBundle: RegularFileProperty
    @get:InputDirectory @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val licensesDirectory: DirectoryProperty
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val validatorScripts: ConfigurableFileCollection
    @get:Input abstract val abi: Property<String>
    @get:Input abstract val distribution: Property<String>
    @get:Internal abstract val repositoryDirectory: DirectoryProperty
    @get:OutputDirectory abstract val assetsDirectory: DirectoryProperty
    @get:OutputDirectory abstract val nativeDirectory: DirectoryProperty

    @TaskAction fun stage() {
        execOperations.exec {
            workingDir(repositoryDirectory.get().asFile)
            commandLine("python3", "tools/validate_runtime.py", "--abi", abi.get(), "--distribution", distribution.get())
        }
        fileOperations.sync {
            into(assetsDirectory)
            from(sharedDirectory.dir("assets"))
            if (distribution.get() == "standalone") from(standaloneDirectory)
            from(licensesDirectory) { into("licenses") }
        }
        fileOperations.sync {
            into(nativeDirectory)
            from(sharedDirectory.dir("jniLibs"))
        }
    }
}

abstract class BuildOwnershipHelper @Inject constructor(private val execOperations: ExecOperations) : DefaultTask() {
    @get:Input val compilerConfiguration: Map<String, String> get() = listOf("OWNERSHIP_CC", "OWNERSHIP_CFLAGS", "ANDROID_NDK_HOME", "ANDROID_NDK_ROOT")
        .associateWith { System.getenv(it).orEmpty() }
    @get:Input abstract val abi: Property<String>
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val source: RegularFileProperty
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val builder: RegularFileProperty
    @get:OutputDirectory abstract val nativeDirectory: DirectoryProperty
    @TaskAction fun build() {
        execOperations.exec {
            commandLine("python3", builder.get().asFile.absolutePath, "--abi", abi.get(), "--output", nativeDirectory.get().asFile.absolutePath)
        }
    }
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
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    flavorDimensions += "distribution"
    productFlavors {
        listOf("standalone", "minimal").forEach { distribution ->
            create(distribution) {
                dimension = "distribution"
                buildConfigField("String", "RUNTIME_DISTRIBUTION", "\"$distribution\"")
                manifestPlaceholders["runtimeDistribution"] = distribution
            }
        }
    }
    // Runtime inputs are registered per variant below; legacy source trees must
    // never leak a payload or a second ABI into the minimal APK.
    sourceSets.getByName("main") {
        assets.setSrcDirs(emptyList<String>())
        jniLibs.setSrcDirs(emptyList<String>())
    }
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
androidComponents.onVariants { variant ->
    val ownership = tasks.register<BuildOwnershipHelper>("build${variant.name.replaceFirstChar { it.uppercase() }}OwnershipHelper") {
        abi.set(runtimeAbi)
        source.set(layout.projectDirectory.file("src/main/cpp/runtime_ownership.c"))
        builder.set(rootProject.layout.projectDirectory.file("tools/build_ownership_helper.py"))
        nativeDirectory.set(layout.buildDirectory.dir("generated/ownership/$runtimeAbi/${variant.name}/jniLibs"))
    }
    variant.sources.jniLibs?.addGeneratedSourceDirectory(ownership, BuildOwnershipHelper::nativeDirectory)
    val distribution = variant.productFlavors.single { it.first == "distribution" }.second
    val prepared = layout.buildDirectory.dir("generated/runtime/$runtimeAbi")
    val stage = tasks.register<StageRuntimeInputs>("stage${variant.name.replaceFirstChar { it.uppercase() }}Runtime") {
        sharedDirectory.set(prepared.map { it.dir("shared") })
        if (distribution == "standalone") standaloneDirectory.set(prepared.map { it.dir("standalone/assets") })
        verifiedBundle.set(prepared.map { it.file("verified-bundle.json") })
        licensesDirectory.set(layout.projectDirectory.dir("src/main/assets/licenses"))
        validatorScripts.from(rootProject.fileTree("tools") { include("*.py"); exclude("test_*.py") })
        abi.set(runtimeAbi)
        this.distribution.set(distribution)
        repositoryDirectory.set(rootProject.layout.projectDirectory)
        assetsDirectory.set(layout.buildDirectory.dir("generated/runtimeVariants/$runtimeAbi/${variant.name}/assets"))
        nativeDirectory.set(layout.buildDirectory.dir("generated/runtimeVariants/$runtimeAbi/${variant.name}/jniLibs"))
    }
    variant.sources.assets?.addGeneratedSourceDirectory(stage, StageRuntimeInputs::assetsDirectory)
    variant.sources.jniLibs?.addGeneratedSourceDirectory(stage, StageRuntimeInputs::nativeDirectory)
}
dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.08.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.animation:animation")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.2")
    implementation("androidx.datastore:datastore-preferences:1.1.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation(kotlin("test"))
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("com.squareup.okhttp3:okhttp-tls:4.12.0")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    androidTestImplementation(platform("androidx.compose:compose-bom:2025.08.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

val archiveTestDirectory = providers.gradleProperty("runtimeArchiveTestDirectory").orElse("")
val archiveTestAbis = providers.gradleProperty("runtimeArchiveTestAbis").orElse("")
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    systemProperty("runtimeArchiveTestDirectory", archiveTestDirectory.get())
    systemProperty("runtimeArchiveTestAbis", archiveTestAbis.get())
}
