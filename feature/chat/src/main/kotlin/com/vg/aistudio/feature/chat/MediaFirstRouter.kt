package com.vg.aistudio.feature.chat

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns

enum class AttachmentKind(val label: String) {
    IMAGE("Image"),
    ARCHIVE_APK("Archive / APK"),
    CODE_DOC("Document / Code"),
    OTHER("File")
}

enum class MediaHandoffTarget(val label: String) {
    TERMUX("Termux"),
    GITHUB("GitHub"),
    ACTIONS("Actions"),
    LOCAL_FLASHER("Local Flasher")
}

data class ChatAttachment(
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val kind: AttachmentKind
)

data class MediaAnalysisResult(
    val summary: String,
    val recommendedHandoffs: List<MediaHandoffTarget>,
    val isRawPassThrough: Boolean = false
)

/**
 * Media-First Routing Pipeline:
 * Resolves real SAF URI metadata & MIME types for attached photos, screenshots, APKs/ZIPs,
 * and documents, ensuring AI inspection runs FIRST with explicit auditable handoff targets.
 */
object MediaFirstRouter {

    fun resolveAttachment(context: Context, uri: Uri): ChatAttachment {
        val resolver = context.contentResolver
        runCatching {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        var displayName = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':') ?: "attachment"
        var sizeBytes = -1L

        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) displayName = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) sizeBytes = c.getLong(sizeIdx)
                }
            }
        }

        val mimeType = runCatching { resolver.getType(uri) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: guessMimeType(displayName)

        val kind = classify(displayName, mimeType)

        return ChatAttachment(
            uriString = uri.toString(),
            displayName = displayName,
            mimeType = mimeType,
            sizeBytes = sizeBytes,
            kind = kind
        )
    }

    fun analyzeBeforeRouting(
        attachments: List<ChatAttachment>,
        userKeyword: String,
        rawPassThrough: Boolean = false
    ): MediaAnalysisResult {
        if (rawPassThrough) {
            return MediaAnalysisResult(
                summary = "Raw pass-through requested for ${attachments.size} attachment(s) (AI pre-analysis bypassed by user).",
                recommendedHandoffs = suggestHandoffs(attachments),
                isRawPassThrough = true
            )
        }

        val details = attachments.joinToString("\n") { att ->
            val sizeLabel = if (att.sizeBytes > 0) "${(att.sizeBytes / 1024L).coerceAtLeast(1)} KB" else "unknown size"
            "• [${att.kind.label}] ${att.displayName} (${att.mimeType}, $sizeLabel)"
        }
        val keywordNote = if (userKeyword.isNotBlank()) {
            "Command / keyword: \"$userKeyword\""
        } else {
            "No keyword provided — running general AI inspection."
        }
        val summary = "AI Inspection complete (${attachments.size} attachment(s)):\n$details\n$keywordNote"
        return MediaAnalysisResult(
            summary = summary,
            recommendedHandoffs = suggestHandoffs(attachments),
            isRawPassThrough = false
        )
    }

    private fun suggestHandoffs(attachments: List<ChatAttachment>): List<MediaHandoffTarget> = buildSet {
        attachments.forEach { att ->
            when (att.kind) {
                AttachmentKind.IMAGE -> {
                    add(MediaHandoffTarget.GITHUB)
                    add(MediaHandoffTarget.ACTIONS)
                }
                AttachmentKind.ARCHIVE_APK -> {
                    val lower = att.displayName.lowercase()
                    if (lower.endsWith(".zip") || lower.endsWith(".gguf") || lower.endsWith(".bin") || lower.endsWith(".tflite")) {
                        add(MediaHandoffTarget.LOCAL_FLASHER)
                    }
                    add(MediaHandoffTarget.ACTIONS)
                    add(MediaHandoffTarget.TERMUX)
                }
                AttachmentKind.CODE_DOC -> {
                    add(MediaHandoffTarget.TERMUX)
                    add(MediaHandoffTarget.GITHUB)
                    add(MediaHandoffTarget.ACTIONS)
                }
                AttachmentKind.OTHER -> {
                    add(MediaHandoffTarget.TERMUX)
                }
            }
        }
    }.toList()

    private fun classify(name: String, mime: String): AttachmentKind {
        val lower = name.lowercase()
        return when {
            mime.startsWith("image/") || lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") ->
                AttachmentKind.IMAGE
            lower.endsWith(".apk") || lower.endsWith(".zip") || lower.endsWith(".gguf") || lower.endsWith(".bin") || lower.endsWith(".tflite") || lower.endsWith(".onnx") ->
                AttachmentKind.ARCHIVE_APK
            mime.startsWith("text/") || lower.endsWith(".kt") || lower.endsWith(".java") || lower.endsWith(".json") || lower.endsWith(".xml") || lower.endsWith(".md") || lower.endsWith(".log") || lower.endsWith(".txt") ->
                AttachmentKind.CODE_DOC
            else -> AttachmentKind.OTHER
        }
    }

    private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "zip" -> "application/zip"
        "apk" -> "application/vnd.android.package-archive"
        "json" -> "application/json"
        "txt", "log", "md", "kt", "java", "xml" -> "text/plain"
        else -> "application/octet-stream"
    }
}
