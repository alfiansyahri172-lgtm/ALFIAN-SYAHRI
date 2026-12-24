import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

val rustAbis = (findProperty("ulr.rustAbis") as String? ?: "arm64-v8a,armeabi-v7a,x86_64")
    .split(",")
    .map { it.trim() }
    .filter { it.isNotEmpty() }

val rustApiLevel = (findProperty("ulr.androidApiLevel") as String? ?: "26")
val skipRustBuild = (findProperty("ulr.skipRustBuild") as String? ?: "false").toBoolean()
val generatedJniLibsDir = layout.buildDirectory.dir("generated/jniLibs/main")

android {
    namespace = "com.example.ultralightrecorder"
    compileSdk = 35
    ndkVersion = (findProperty("ulr.ndkVersion") as String?) ?: "27.1.12297006"

    defaultConfig {
        applicationId = "com.example.ultralightrecorder"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        ndk {
            abiFilters += rustAbis
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(generatedJniLibsDir)
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

val buildRustLibs by tasks.registering(Exec::class) {
    group = "build"
    description = "Kompilasi crate Rust ultralight_core menggunakan cargo-ndk ke build/generated/jniLibs/main."

    onlyIf { !skipRustBuild }

    val rustDir = rootProject.file("rust")
    val outDir = generatedJniLibsDir.get().asFile
    workingDir = rustDir

    inputs.dir(rustDir.resolve("src"))
    inputs.file(rustDir.resolve("Cargo.toml"))
    outputs.dir(outDir)

    val argsList = mutableListOf("cargo", "ndk")
    rustAbis.forEach { abi ->
        argsList += listOf("-t", abi)
    }
    argsList += listOf(
        "--platform", rustApiLevel,
        "-o", outDir.absolutePath,
        "build", "--release"
    )
    commandLine(argsList)

    val configuredNdkDir = localProps.getProperty("ndk.dir")
        ?: System.getenv("ANDROID_NDK_HOME")
        ?: System.getenv("ANDROID_NDK_ROOT")
        ?: run {
            val sdkDir = localProps.getProperty("sdk.dir") ?: System.getenv("ANDROID_HOME")
            if (sdkDir != null) {
                val candidate = file("$sdkDir/ndk/${android.ndkVersion}")
                if (candidate.exists()) candidate.absolutePath else null
            } else null
        }

    if (configuredNdkDir != null) {
        environment("ANDROID_NDK_HOME", configuredNdkDir)
    }

    doFirst {
        outDir.mkdirs()
    }
}

tasks.named("preBuild") {
    dependsOn(buildRustLibs)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
}
