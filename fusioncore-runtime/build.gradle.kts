import java.util.zip.ZipFile
import java.security.MessageDigest

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.parcelize")
}

val upstreamMain = rootProject.file("third_party/FusionCore/fusionApp/src/main")
val generatedFusionCoreJava = layout.buildDirectory.dir("generated/sources/fusioncore/main/java")
val generatedRuntimeMetadataAssets = layout.buildDirectory.dir("generated/fusioncore-runtime-metadata/assets")
val runtimeArchiveFiles = listOf(
    upstreamMain.resolve("assets/BepInEx-arm64.zip"),
    upstreamMain.resolve("assets/dotnet-arm64.zip")
)
val runtimeArchiveMetadata = generatedRuntimeMetadataAssets.map {
    it.file("fusioncore-runtime-storage.properties")
}

val generateRuntimeArchiveMetadata = tasks.register("generateRuntimeArchiveMetadata") {
    inputs.files(runtimeArchiveFiles)
    outputs.file(runtimeArchiveMetadata)

    doLast {
        fun uncompressedSize(archive: File): Long {
            if (!archive.isFile) error("Required FusionCore runtime archive is missing: " + archive)
            ZipFile(archive).use { zip ->
                val entries = zip.entries()
                var total = 0L
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory) {
                        if (entry.size < 0L) error("Runtime archive has an unknown entry size: " + archive)
                        total = Math.addExact(total, entry.size)
                    }
                }
                return total
            }
        }

        fun sha256(archive: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            archive.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { value ->
                "%02x".format(value.toInt() and 0xff)
            }
        }

        val sizes = runtimeArchiveFiles.map(::uncompressedSize)
        val hashes = runtimeArchiveFiles.map(::sha256)
        val output = runtimeArchiveMetadata.get().asFile
        output.parentFile.mkdirs()
        output.writeText(
            listOf(
                "format_version=1",
                "bepinex_uncompressed_bytes=" + sizes[0],
                "dotnet_uncompressed_bytes=" + sizes[1],
                "bepinex_sha256=" + hashes[0],
                "dotnet_sha256=" + hashes[1]
            ).joinToString(separator = "\n", postfix = "\n")
        )
    }
}

val prepareFusionCoreJavaSources = tasks.register<Sync>("prepareFusionCoreJavaSources") {
    from(upstreamMain.resolve("java")) {
        exclude(
            "dev/allofus/fusioncore/SelectorActivity.java",
            "dev/allofus/fusioncore/GameSettingsActivity.java",
            "dev/allofus/fusioncore/tools/CrashDetector.java",
            "dev/allofus/fusioncore/tools/NativeLibraryManager.java",
            "dev/allofus/fusioncore/tools/Utilities.java",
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
                arguments += listOf("-DUPSTREAM_JNI_DIR=" + upstreamMain.resolve("jni").absolutePath)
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
            assets.srcDir(generatedRuntimeMetadataAssets)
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
    dependsOn(prepareFusionCoreJavaSources, generateRuntimeArchiveMetadata)
}

dependencies {
    implementation("androidx.activity:activity:1.10.0")
    implementation("androidx.annotation:annotation:1.9.1")
    api("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.coordinatorlayout:coordinatorlayout:1.2.0")
    implementation("androidx.core:core:1.15.0")
    implementation("com.google.android.material:material:1.12.0")
    testImplementation("junit:junit:4.13.2")
}
