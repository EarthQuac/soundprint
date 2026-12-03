import java.io.File
import java.security.MessageDigest
import org.gradle.api.tasks.testing.Test

// Robolectric fetches its Android framework runtime independently of Gradle dependencies.
// Use Maven Central's canonical endpoint to avoid repo1.maven.org runner-side fetch failures.
tasks.withType<Test>().configureEach {
    systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
}

plugins {
    id("com.android.application") version "8.13.2" apply false
    id("com.android.asset-pack") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.2.21" apply false
}

val prepareClapModelAssets by tasks.registering {
    val assetsDirectory = layout.projectDirectory.dir("clapmodels/src/main/assets")
    val modelFile = layout.projectDirectory.file("clapmodels/clap2_audio_int8.onnx")
    val checksumFile = layout.projectDirectory.file("clapmodels/model.sha256")
    outputs.dir(assetsDirectory)
    inputs.file(modelFile)
    inputs.file(checksumFile)

    doLast {
        val root = assetsDirectory.asFile
        val source = modelFile.asFile
        check(source.isFile) {
            "Missing CLAP2 model. Run python scripts/export_clap2.py before building."
        }
        fun digest(file: File): String {
            val sha = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1024 * 1024).use { input ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    sha.update(buffer, 0, count)
                }
            }
            return sha.digest().joinToString("") { byte ->
                (byte.toInt() and 0xff).toString(16).padStart(2, '0')
            }
        }

        val actualSha = digest(source)
        val expectedSha = checksumFile.asFile.readText().trim()
        check(actualSha == expectedSha) {
            "CLAP2 model SHA-256 mismatch: expected $expectedSha, got $actualSha. Update the pinned checksum after export."
        }
        root.mkdirs()
        source.copyTo(File(root, "clap2_audio_int8.onnx"), overwrite = true)
        File(root, "clap").deleteRecursively()
    }
}

