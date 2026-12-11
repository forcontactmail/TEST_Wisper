import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val whisperBaseModelFile = layout.buildDirectory.file(
    "generated/whisperAssets/whisper/ggml-base.bin",
)
val prepareBundledWhisperModel by tasks.registering {
    outputs.file(whisperBaseModelFile)
    doLast {
        val target = whisperBaseModelFile.get().asFile
        val expectedSha1 = "465707469ff3a37a2b9b8d8f89f2f99de7299dac"

        fun sha1(file: File): String {
            val digest = MessageDigest.getInstance("SHA-1")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") {
                "%02x".format(Locale.ROOT, it.toInt() and 0xff)
            }
        }

        if (target.isFile && sha1(target) == expectedSha1) return@doLast
        target.parentFile.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.part")
        val connection = URL(
            "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin?download=true",
        ).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = true
            check(connection.responseCode == HttpURLConnection.HTTP_OK) {
                "Could not download the bundled Whisper Base model (HTTP ${connection.responseCode})."
            }
            connection.inputStream.use { input ->
                temporary.outputStream().buffered().use { output -> input.copyTo(output) }
            }
            check(sha1(temporary) == expectedSha1) {
                "The downloaded Whisper Base model failed its integrity check."
            }
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } finally {
            connection.disconnect()
            temporary.delete()
        }
    }
}

android {
    namespace = "com.forcontactmail.testwhisper"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.forcontactmail.testwhisper"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    ndkVersion = "26.1.10909125"

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    sourceSets.getByName("main").assets.srcDir(
        layout.buildDirectory.dir("generated/whisperAssets"),
    )
}

tasks.named("preBuild").configure {
    dependsOn(prepareBundledWhisperModel)
}
