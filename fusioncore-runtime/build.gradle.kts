plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

val upstreamMain = rootProject.file("third_party/FusionCore/fusionApp/src/main")
val generatedFusionCoreJava = layout.buildDirectory.dir("generated/sources/fusioncore/main/java")

val prepareFusionCoreJavaSources = tasks.register<Sync>("prepareFusionCoreJavaSources") {
    from(upstreamMain.resolve("java")) {
        exclude(
            "dev/allofus/fusioncore/SelectorActivity.java",
            "dev/allofus/fusioncore/GameSettingsActivity.java",
            "dev/allofus/fusioncore/tools/CrashDetector.java",
            "dev/allofus/fusioncore/tools/NativeLibraryManager.java",
            "dev/allofus/fusioncore/StubActivity.java",
            "dev/allofus/fusioncore/SecondaryStubActivity.java",
            "dev/allofus/fusioncore/hooks/GameRuntime.java",
            "dev/allofus/fusioncore/hooks/InstrumentationHooks.java"
        )
    }
    from(layout.projectDirectory.dir("src/overrides/java"))
    into(generatedFusionCoreJava)
}

android {
    namespace = "dev.allofus.fusioncore"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        ndk {
            abiFilters += "arm64-v8a"
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++20"
                arguments += listOf("-DUPSTREAM_JNI_DIR=${upstreamMain.resolve("jni").absolutePath}")
            }
        }
    }

    buildFeatures {
        prefab = true
        buildConfig = true
    }

    sourceSets {
        getByName("main") {
            java.setSrcDirs(listOf(generatedFusionCoreJava))
            res.srcDir(upstreamMain.resolve("res"))
            assets.srcDir(upstreamMain.resolve("assets"))
            jniLibs.srcDir(upstreamMain.resolve("jniLibs"))
            manifest.srcFile("src/main/AndroidManifest.xml")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += listOf("*/arm64-v8a/*.so")
        }
    }
}

tasks.named("preBuild").configure {
    dependsOn(prepareFusionCoreJavaSources)
}

dependencies {
    implementation("androidx.activity:activity:1.10.0")
    implementation("androidx.annotation:annotation:1.9.1")
    api("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.core:core:1.15.0")
    implementation("com.google.android.material:material:1.12.0")
}
