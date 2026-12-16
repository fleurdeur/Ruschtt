import java.io.DataOutputStream
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val appVersion = Properties().apply { rootProject.file("version.properties").inputStream().use { load(it) } }
// Ruschtt's own Discord application (public client ID, no secret): OAuth
// sign-in redirects to discord-<id>:/oauth/callback, the only custom
// scheme Discord supports for native apps. Configure via gradle property
// -PdiscordApplicationId, DISCORD_APPLICATION_ID env, or discord.properties
// (applicationId=...) in the root project.
val discordProps = Properties().apply {
    val f = rootProject.file("discord.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}
val discordAppId = (
    providers.gradleProperty("discordApplicationId").orNull
        ?: providers.environmentVariable("DISCORD_APPLICATION_ID").orNull
        ?: discordProps.getProperty("applicationId").orEmpty()
    ).trim()
val appAbi = providers.gradleProperty("amAbi").getOrElse("universal")
require(appAbi in setOf("arm64-v8a", "x86_64", "armeabi-v7a", "universal")) { "amAbi must be arm64-v8a, x86_64, armeabi-v7a or universal, not $appAbi" }
val appAbis = if (appAbi == "universal") listOf("arm64-v8a", "armeabi-v7a") else listOf(appAbi)
val toolVerificationOff = providers.gradleProperty("toolVerificationOff").orNull == "true"
if (toolVerificationOff && gradle.startParameter.taskNames.any { it.contains("Release", ignoreCase = true) || it.contains("bundle", ignoreCase = true) || it == "build" || it == "assemble" }) {
    throw GradleException("toolVerificationOff is for debug builds only: release builds always check tool signatures")
}

android {
    namespace = "app.absentmotion"

    packaging {
        // Legacy packaging kept deliberately: this sideloaded universal APK
        // ships ~500MB of native libs across two ABIs; storing them
        // uncompressed/in-place grows the download 285MB vs 180MB compressed
        // for a one-time install-extraction saving. Launch/screen speed is
        // unaffected (libs are page-mapped either way once installed).
        jniLibs { useLegacyPackaging = true }
        dex { useLegacyPackaging = true }
    }

    androidResources {
        ignoreAssetsPatterns += listOf("!.svn", "!.git", "!.ds_store", "!*.scc", ".*", "<dir>_*", "!CVS", "!thumbs.db", "!picasa.ini", "!*~", "!absent_bg.abg")
    }
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        applicationId = "com.fleurdeur.ruschtt"
        minSdk = 33
        targetSdk = 37
        versionCode = appVersion.getProperty("versionCode").toInt()
        versionName = appVersion.getProperty("versionName")
        buildConfigField("boolean", "COMPATIBLE", "false")
        buildConfigField("boolean", "TOOL_VERIFY_OFF", "false")
        buildConfigField("String", "DISCORD_APPLICATION_ID", "\"$discordAppId\"")
        manifestPlaceholders["discordRedirectScheme"] = if (discordAppId.isNotBlank()) "discord-$discordAppId" else "discord-ruschtt"
        externalNativeBuild {
            cmake { arguments += listOf("-DANDROID_STL=c++_static") }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../shared/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    val signingFile = rootProject.file("signing.properties")
    if (signingFile.isFile) {
        val keys = Properties().apply { signingFile.inputStream().use { load(it) } }
        signingConfigs.create("release") {
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
            storeFile = rootProject.file(keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "TOOL_VERIFY_OFF", toolVerificationOff.toString())
        }
        release {
            buildConfigField("boolean", "TOOL_VERIFY_OFF", "false")
            signingConfig = signingConfigs.findByName("release")
            vcsInfo.include = false
            // Keep the proven packaging path: no shrinking of native-reached
            // classes or resources.
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), file("proguard-rules.pro"))
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    lint {
        baseline = file("lint-baseline.xml")
        checkReleaseBuilds = false
        warning += "MissingTranslation"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    flavorDimensions += "distribution"
    productFlavors {
        create("foss") {
            dimension = "distribution"
            manifestPlaceholders["variant"] = "foss"
            ndk { abiFilters += appAbis }
        }
        create("compat") {
            dimension = "distribution"
            manifestPlaceholders["variant"] = "compat"
            // The native media path (AImageReader hardware buffers) needs Android 8.0.
            minSdk = 26
            ndk { abiFilters += appAbis }
            buildConfigField("boolean", "COMPATIBLE", "true")
            externalNativeBuild { cmake { arguments += "-DAM_COMPAT=ON" } }
        }
        create("compat32") {
            dimension = "distribution"
            manifestPlaceholders["variant"] = "compat32"
            minSdk = 26
            ndk { abiFilters += "armeabi-v7a" }
            buildConfigField("boolean", "COMPATIBLE", "true")
            externalNativeBuild { cmake { arguments += "-DAM_COMPAT=ON" } }
        }
    }

    sourceSets {
        named("main") {
            kotlin.directories += "../shared/kotlin"
            res.directories += "../shared/res"
        }
        named("compat") {
            kotlin.directories += "src/foss/kotlin"
            assets.directories += "src/foss/assets"
        }
        named("testCompat") { kotlin.directories += "src/testFoss/kotlin" }
        named("compat32") {
            kotlin.directories += "src/foss/kotlin"
            assets.directories += "src/foss/assets"
            res.directories += "src/compat/res"
            manifest.srcFile("src/compat/AndroidManifest.xml")
        }
        named("testCompat32") { kotlin.directories += "src/testFoss/kotlin" }
    }
}

abstract class PackLanguages : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty

    @get:Optional
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val slow: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun pack() {
        val from = source.get().asFile
        val to = output.get().asFile
        to.deleteRecursively()
        val lighter = slow.orNull?.asFile
        val languages = from.resolve("help").listFiles().orEmpty().filter { it.isDirectory && it.name !in setOf("assets", "effects") }.map { it.name }.sorted()
        val packed = languages.map { "help/$it/" } + "effects/i18n/"
        from.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.forEach { file ->
            val path = file.relativeTo(from).invariantSeparatorsPath
            if (packed.none(path::startsWith)) file.copyTo(to.resolve(path))
        }
        lighter?.walkTopDown()?.filter { it.isFile && !it.name.startsWith(".") }?.forEach { it.copyTo(to.resolve(it.relativeTo(lighter).invariantSeparatorsPath), overwrite = true) }
        for (language in languages) {
            val files = (from.resolve("help/$language").walkTopDown() + from.resolve("effects/i18n/$language.json"))
                .filter { it.isFile && !it.name.startsWith(".") }.map { it.relativeTo(from).invariantSeparatorsPath to it.readBytes() }.sortedBy { it.first }.toList()
            val digest = MessageDigest.getInstance("SHA-256")
            files.forEach { (path, bytes) -> digest.update(path.toByteArray()); digest.update(bytes) }
            val target = to.resolve("langpacks/$language.pack").apply { parentFile.mkdirs() }
            val zipped = object : GZIPOutputStream(target.outputStream().buffered()) { init { def.setLevel(Deflater.BEST_COMPRESSION) } }
            DataOutputStream(zipped).use { out ->
                out.writeUTF(digest.digest().joinToString("") { "%02x".format(it) }.take(16))
                for ((path, bytes) in files) { out.writeUTF(path); out.writeInt(bytes.size); out.write(bytes) }
                out.writeUTF("")
            }
        }
    }
}

val packLanguages = tasks.register<PackLanguages>("packLanguages") {
    source.set(rootProject.layout.projectDirectory.dir("shared/assets"))
    output.set(layout.buildDirectory.dir("generated/amAssets"))
}

val packLanguagesCompat = tasks.register<PackLanguages>("packLanguagesCompat") {
    source.set(rootProject.layout.projectDirectory.dir("shared/assets"))
    slow.set(layout.projectDirectory.dir("src/compat/slow-assets"))
    output.set(layout.buildDirectory.dir("generated/amAssetsCompat"))
}

// Ruschtt Rust core (rust/ruschtt-core): built with cargo-ndk into a
// generated jniLibs dir. Requires a Rust toolchain with the Android targets
// plus cargo-ndk on PATH. Skip with -PruschttCoreOff=true (Kotlin then
// falls back to the C++ amengine implementations; see engine/RuschttRust.kt).
val ruschttCoreOff = providers.gradleProperty("ruschttCoreOff").orNull == "true"
val ruschttCoreJniLibs = layout.buildDirectory.dir("ruschttCore/jniLibs")
val buildRuschttCore = if (ruschttCoreOff) {
    tasks.register("buildRuschttCore") { onlyIf { false } }
} else {
    val cargoTargets = appAbis.map { abi ->
        when (abi) {
            "arm64-v8a" -> "aarch64-linux-android"
            "armeabi-v7a" -> "armv7-linux-androideabi"
            else -> "x86_64-linux-android"
        }
    }
    tasks.register<Exec>("buildRuschttCore") {
        val crate = rootProject.file("rust/ruschtt-core/Cargo.toml")
        inputs.file(crate)
        inputs.dir(rootProject.file("rust/ruschtt-core/src"))
        outputs.dir(ruschttCoreJniLibs)
        workingDir(rootProject.file("rust/ruschtt-core"))
        // Linker optimizations: packed Android relocations (smaller .so,
        // faster load) + identical-code folding. PGO: rust/pgo.profdata is
        // collected from the parity harnesses by tools/collect_pgo.py (host
        // run; profiles are portable across architectures). Absent file =
        // plain release build.
        val rustflags = mutableListOf(
            "-C", "link-arg=-Wl,--pack-dyn-relocs=android",
            "-C", "link-arg=-Wl,--icf=all",
        )
        val pgoData = rootProject.file("rust/pgo.profdata")
        if (pgoData.isFile) {
            inputs.file(pgoData)
            rustflags += listOf("-C", "profile-use=${pgoData.absolutePath.replace('\\', '/')}")
        }
        environment("RUSTFLAGS", rustflags.joinToString(" "))
        val out = ruschttCoreJniLibs.get().asFile.absolutePath
        commandLine(
            listOf("cargo", "ndk") +
                cargoTargets.flatMap { listOf("-t", it) } +
                listOf("-o", out, "build", "--release", "--manifest-path", crate.absolutePath)
        )
    }
}
android.sourceSets.named("main") { jniLibs.srcDir(ruschttCoreJniLibs.get().asFile) }
tasks.matching {
    it.name.startsWith("merge") && (it.name.contains("NativeLibs") || it.name.contains("JniLibFolders"))
}
    .configureEach { dependsOn(buildRuschttCore) }

androidComponents {
    onVariants { variant ->
        val pack = if (variant.flavorName?.startsWith("compat") == true) packLanguagesCompat else packLanguages
        variant.sources.assets?.addGeneratedSourceDirectory(pack, PackLanguages::output)
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (!name.contains("Test")) compilerOptions.allWarningsAsErrors.set(true)
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
    testLogging.quiet.events(org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED)
    inputs.dir("../shared/assets").withPropertyName("mainAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("../shared/res").withPropertyName("mainRes").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("../testdata").withPropertyName("testData").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir("src/compat/slow-assets").withPropertyName("slowAssets").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files("build.gradle.kts", "../version.properties", "src/main/res/xml/locales_config.xml", "src/foss/assets").withPropertyName("filesTheTestsRead").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(fileTree("build/hostfx") { include("libamfx.*") }, fileTree("build/hostjs") { include("libamtool.*") }, fileTree("build/hostpivot") { include("libampivot.*") }, fileTree("../build/tracker-host") { include("libtracker_host.so") })
        .withPropertyName("hostLibraries").withPathSensitivity(PathSensitivity.RELATIVE)
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-transformer:1.6.1")
    implementation("androidx.media3:media3-effect:1.6.1")
    implementation("androidx.media3:media3-common:1.6.1")
    implementation("androidx.media3:media3-datasource-okhttp:1.6.1")
    implementation("androidx.media3:media3-ui:1.6.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.22.0")
    implementation("com.google.ai.edge.litert:litert:1.4.2")
    // Filament: real-time PBR used by the optional 3D model preview.
    implementation("com.google.android.filament:filament-android:1.81.2")
    implementation("com.google.android.filament:gltfio-android:1.81.2")
    implementation("com.google.android.filament:filament-utils-android:1.81.2")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")
    implementation("org.mozilla:rhino:1.7.15")
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("org.tukaani:xz:1.10")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("androidx.exifinterface:exifinterface:1.4.2")
    implementation("com.google.zxing:core:3.5.4")
    implementation("org.brotli:dec:0.1.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
    implementation("androidx.compose.material:material-icons-core")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    testImplementation("junit:junit:4.13.2")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    testImplementation("org.json:json:20260814")
    // Off-device screen rendering for docs/screenshots (ScreenshotRenderTest).
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("androidx.test:core:1.6.1")
    debugImplementation(platform("androidx.compose:compose-bom:2026.09.00"))
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
