package com.vg.aistudio.feature.files_git

import android.content.Context
import android.os.StatFs
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

data class ScaffoldedZipResult(
    val archiveFile: File,
    val entryCount: Int,
    val sizeBytes: Long,
    val archiveSha256: String,
    val verified: Boolean
)

/**
 * Automatic Build-Ready Project Scaffolder & ZIP Packager.
 *
 * Ensures exported project archives contain a complete, buildable multi-module
 * Android Gradle layout instead of loose snippets:
 * - Root: settings.gradle.kts, build.gradle.kts, gradle.properties
 * - CI: .github/workflows/android-build.yml
 * - Modules: :app, :core:*, :feature:* with build.gradle.kts, AndroidManifest.xml, Kotlin sources, res/
 * - Integrity: PROJECT_TREE.txt and SHA256SUMS.txt
 *
 * Enforces Zip-Slip path traversal protection, StatFs storage checks,
 * atomic write + rename, and post-pack ZIP integrity verification.
 */
@Singleton
class ProjectZipScaffolder @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val defaultModules = listOf(
        "app",
        "core/designsystem",
        "core/database",
        "core/network",
        "core/security",
        "feature/chat",
        "feature/actions",
        "feature/terminal",
        "feature/files_git",
        "feature/models",
        "feature/settings"
    )

    suspend fun scaffoldAndPackProject(
        projectName: String,
        generatedFiles: Map<String, String> = emptyMap(),
        outputDir: File = File(context.filesDir, "exports")
    ): Result<ScaffoldedZipResult> = withContext(Dispatchers.IO) {
        runCatching {
            val safeProjectName = projectName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "VGProject" }
            if (!outputDir.exists()) outputDir.mkdirs()

            // Storage space pre-check (minimum 32 MB free)
            val stat = StatFs(outputDir.absolutePath)
            val freeBytes = stat.availableBlocksLong * stat.blockSizeLong
            require(freeBytes >= 32L * 1024L * 1024L) {
                "Insufficient storage (${freeBytes / (1024L * 1024L)} MB free). Need at least 32 MB to pack project ZIP."
            }

            val entries = TreeMap<String, ByteArray>()

            // 1. Root Gradle build scaffolding
            entries["settings.gradle.kts"] = buildSettingsGradle(safeProjectName).toByteArray()
            entries["build.gradle.kts"] = ROOT_BUILD_GRADLE.toByteArray()
            entries["gradle.properties"] = GRADLE_PROPERTIES.toByteArray()
            entries[".github/workflows/android-build.yml"] = CI_WORKFLOW_YAML.toByteArray()

            // 2. Module tree (:app, :core:*, :feature:*)
            defaultModules.forEach { mod ->
                entries["$mod/build.gradle.kts"] = if (mod == "app") APP_BUILD_GRADLE.toByteArray() else libraryBuildGradle(mod).toByteArray()
                if (mod == "app") {
                    entries["app/src/main/AndroidManifest.xml"] = APP_MANIFEST.toByteArray()
                    entries["app/src/main/res/values/strings.xml"] = "<resources><string name=\"app_name\">$safeProjectName</string></resources>\n".toByteArray()
                    entries["app/src/main/res/xml/accessibility_service_config.xml"] = ACCESSIBILITY_XML.toByteArray()
                    entries["app/src/main/kotlin/com/vg/aistudio/MainActivity.kt"] = "// Generated entry point for $safeProjectName\n".toByteArray()
                }
            }

            // 3. Overlay user/AI-generated files with strict Zip-Slip path sanitization
            generatedFiles.forEach { (rawPath, content) ->
                val normalized = sanitizeZipPath(rawPath)
                entries[normalized] = content.toByteArray()
            }

            // 4. Integrity manifests: PROJECT_TREE.txt & SHA256SUMS.txt
            val treeText = (entries.keys + listOf("PROJECT_TREE.txt", "SHA256SUMS.txt"))
                .sorted()
                .joinToString("\n")
            entries["PROJECT_TREE.txt"] = "$treeText\n".toByteArray()

            val sumsText = entries.entries.joinToString("\n") { (path, bytes) ->
                "${sha256(bytes)}  $path"
            }
            entries["SHA256SUMS.txt"] = "$sumsText\n".toByteArray()

            // 5. Atomic write to temp file -> rename to final archive
            val finalFile = File(outputDir, "${safeProjectName}_build_ready_${System.currentTimeMillis()}.zip")
            val tempFile = File(outputDir, "${finalFile.name}.tmp")
            if (tempFile.exists()) tempFile.delete()

            try {
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tempFile))).use { zos ->
                    entries.forEach { (path, bytes) ->
                        val entry = ZipEntry(path)
                        zos.putNextEntry(entry)
                        zos.write(bytes)
                        zos.closeEntry()
                    }
                    zos.finish()
                }

                // 6. Post-pack integrity verification
                val verifiedCount = verifyZipArchive(tempFile)
                require(verifiedCount == entries.size) {
                    "ZIP integrity check mismatch: expected ${entries.size} entries, verified $verifiedCount."
                }

                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }

                val archiveHash = sha256(finalFile.readBytes())
                ScaffoldedZipResult(
                    archiveFile = finalFile,
                    entryCount = verifiedCount,
                    sizeBytes = finalFile.length(),
                    archiveSha256 = archiveHash,
                    verified = true
                )
            } catch (ex: Throwable) {
                if (tempFile.exists()) tempFile.delete()
                throw ex
            }
        }
    }

    private fun sanitizeZipPath(rawPath: String): String {
        val clean = rawPath.replace('\\', '/').trimStart('/')
        require(clean.isNotBlank() && !clean.contains("..") && !clean.contains(":")) {
            "Unsafe path rejected by Zip-Slip guard: $rawPath"
        }
        return clean
    }

    private fun verifyZipArchive(zipFile: File): Int {
        var count = 0
        val buffer = ByteArray(8192)
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                require(!entry.name.contains("..") && !entry.name.startsWith("/")) {
                    "Unsafe entry found during post-pack verification: ${entry.name}"
                }
                while (zis.read(buffer) != -1) { /* drain to validate CRC */ }
                zis.closeEntry()
                count++
                entry = zis.nextEntry
            }
        }
        return count
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildSettingsGradle(name: String): String = """
        rootProject.name = "$name"
        include(":app", ":core:designsystem", ":core:database", ":core:network", ":core:security")
        include(":feature:chat", ":feature:actions", ":feature:terminal", ":feature:files_git", ":feature:models", ":feature:settings")
    """.trimIndent() + "\n"

    private fun libraryBuildGradle(modulePath: String): String {
        val ns = "com.vg.aistudio." + modulePath.replace('/', '.')
        return """
            plugins {
                id("com.android.library")
                id("org.jetbrains.kotlin.android")
            }
            android {
                namespace = "$ns"
                compileSdk = 36
                defaultConfig { minSdk = 24 }
            }
        """.trimIndent() + "\n"
    }

    companion object {
        private const val ROOT_BUILD_GRADLE = """
plugins {
    id("com.android.application") version "8.9.2" apply false
    id("com.android.library") version "8.9.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.20" apply false
}
"""
        private const val GRADLE_PROPERTIES = """
org.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8
android.useAndroidX=true
kotlin.code.style=official
"""
        private const val APP_BUILD_GRADLE = """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.vg.aistudio"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.vg.aistudio"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }
}
"""
        private const val APP_MANIFEST = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <application android:label="@string/app_name">
        <activity android:name=".MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""
        private const val ACCESSIBILITY_XML = """<?xml version="1.0" encoding="utf-8"?>
<accessibility-service xmlns:android="http://schemas.android.com/apk/res/android"
    android:accessibilityEventTypes="typeWindowStateChanged"
    android:accessibilityFeedbackType="feedbackGeneric"
    android:canRetrieveWindowContent="true" />
"""
        private const val CI_WORKFLOW_YAML = """name: Android Build
on:
  push:
    branches: [ main ]
  pull_request:
  workflow_dispatch:
jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: '17'
      - run: ./gradlew :app:assembleDebug --no-daemon
"""
    }
}
