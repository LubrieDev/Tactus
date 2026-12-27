import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val minSdkVersion = 28
val rustDir = rootProject.layout.projectDirectory.dir("rust")
val rustJniLibsDir = layout.buildDirectory.dir("rustJniLibs")
val uniffiOutDir = layout.buildDirectory.dir("generated/uniffi/kotlin")

val rustAbis = providers.gradleProperty("tactus.abis").getOrElse("arm64-v8a,x86_64")
    .split(",").map { it.trim() }.filter { it.isNotEmpty() }

val abiToTriple = mapOf(
    "arm64-v8a" to "aarch64-linux-android",
    "armeabi-v7a" to "armv7-linux-androideabi",
    "x86_64" to "x86_64-linux-android",
    "x86" to "i686-linux-android",
)

// Release signing: Gradle properties (in ~/.gradle/gradle.properties, never in the
// repository) or environment variables (in CI). Without them, the release APK is unsigned.
fun signingValue(property: String, env: String): String? =
    providers.gradleProperty(property).orElse(providers.environmentVariable(env)).orNull
val releaseKeystore = signingValue("tactus.signing.storeFile", "TACTUS_KEYSTORE")?.let(::File)

// Android Studio does not always inherit the shell's PATH: cargo is looked up in ~/.cargo/bin.
val cargo = File(System.getProperty("user.home"), ".cargo/bin/cargo")
    .takeIf { it.exists() }?.absolutePath ?: "cargo"

android {
    namespace = "dev.tactus.keyboard"
    compileSdk = 36
    ndkVersion = "28.2.13676358"

    defaultConfig {
        applicationId = "dev.tactus.keyboard"
        minSdk = minSdkVersion
        targetSdk = 36
        versionCode = 10
        versionName = "0.4.5"

        ndk { abiFilters += rustAbis }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = signingValue("tactus.signing.storePassword", "TACTUS_KEYSTORE_PASSWORD")
                keyAlias = signingValue("tactus.signing.keyAlias", "TACTUS_KEY_ALIAS")
                keyPassword = signingValue("tactus.signing.keyPassword", "TACTUS_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // The tokenizer's vocabulary is mapped straight from the APK: it must not be compressed.
    androidResources { noCompress += "bin" }

    // The language is chosen in the app, so a bundle must carry every language.
    bundle { language { enableSplit = false } }

    sourceSets.getByName("main") {
        java.srcDir(uniffiOutDir)
        jniLibs.srcDir(rustJniLibsDir)
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    // The UniFFI bindings use JNA to call the native library.
    implementation(libs.jna) { artifact { type = "aar" } }
}

val cargoBuild by tasks.registering(Exec::class) {
    group = "rust"
    description = "Builds rust/tactus-core for Android with cargo-ndk."

    val outDir = rustJniLibsDir.get().asFile
    val ndkDir = androidComponents.sdkComponents.ndkDirectory

    inputs.files(fileTree(rustDir) { exclude("target/**") })
    inputs.property("abis", rustAbis)
    outputs.dir(outDir)

    workingDir = rustDir.asFile
    commandLine(
        listOf(cargo, "ndk", "--platform", "$minSdkVersion", "-o", outDir.absolutePath) +
            rustAbis.flatMap { listOf("-t", it) } +
            listOf("build", "--release", "-p", "tactus-core"),
    )
    doFirst {
        outDir.deleteRecursively() // avoids stale .so files from removed ABIs
        environment("ANDROID_NDK_HOME", ndkDir.get().asFile.absolutePath)
    }
}

val uniffiBindgen by tasks.registering(Exec::class) {
    group = "rust"
    description = "Generates the Kotlin bindings of tactus-core with UniFFI."
    dependsOn(cargoBuild)

    // The metadata is the same for every ABI: reading one library is enough.
    val triple = abiToTriple[rustAbis.first()] ?: error("ABI desconocida: ${rustAbis.first()}")
    val library = rustDir.file("target/$triple/release/libtactus_core.so").asFile
    val outDir = uniffiOutDir.get().asFile

    inputs.file(library)
    outputs.dir(outDir)

    workingDir = rustDir.asFile
    commandLine(
        cargo, "run", "--quiet", "-p", "uniffi-bindgen", "--",
        "generate", library.absolutePath,
        "--language", "kotlin",
        "--out-dir", outDir.absolutePath,
        "--no-format",
    )
    doFirst { outDir.deleteRecursively() }
}

tasks.named("preBuild") { dependsOn(uniffiBindgen) }
