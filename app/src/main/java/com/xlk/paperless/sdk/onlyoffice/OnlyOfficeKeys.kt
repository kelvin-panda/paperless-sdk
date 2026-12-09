package com.xlk.paperless.sdk.onlyoffice

import android.net.Uri
import com.paperless.sdk.SdkVars

/**
 * ONLYOFFICE `document.key` 的生成与校验。
 *
 * 默认格式：`会议ID-参会人ID-目录ID-文件ID-时间戳`。
 * - 会议ID / 参会人ID 取当前会议上下文（[SdkVars]）
 * - 目录ID / 文件ID 优先从文档 URL 的 `dirid` / `fileid`（也兼容 `mediaid`）参数读取
 * - 缺失的 ID 用 0 占位，时间戳为毫秒
 * - 目录/文件 ID 使用 Long，兼容超过 Int 范围的文件 ID
 *
 * 注意：同一文档多人协作时，所有参会人必须使用相同的 key；
 * 文档内容保存后再次打开时需要生成新的 key。
 */
object OnlyOfficeKeys {

    private val VALID_KEY = Regex("^[0-9A-Za-z._=-]{1,128}$")

    fun isValid(key: String): Boolean = VALID_KEY.matches(key)

    fun defaultFor(
        fileUrl: String,
        meetingId: Int = SdkVars.localMeetingId,
        memberId: Int = SdkVars.localMemberId,
        timestamp: Long = System.currentTimeMillis()
    ): String {
        val (dirId, fileId) = idsFromUrl(fileUrl)
        return build(
            meetingId = meetingId.toLong(),
            memberId = memberId.toLong(),
            dirId = dirId,
            fileId = fileId,
            timestamp = timestamp
        )
    }

    fun build(
        meetingId: Long,
        memberId: Long,
        dirId: Long,
        fileId: Long,
        timestamp: Long = System.currentTimeMillis()
    ): String = "$meetingId-$memberId-$dirId-$fileId-$timestamp"

    fun idsFromUrl(rawUrl: String): Pair<Long, Long> {
        val uri = runCatching { Uri.parse(rawUrl.trim()) }.getOrNull() ?: return 0L to 0L
        val dirId = firstLongParameter(
            uri,
            "dirid", "dirId", "directoryid", "directoryId"
        )
        val fileId = firstLongParameter(
            uri,
            "fileid", "fileId", "mediaid", "mediaId"
        )
        return dirId to fileId
    }

    private fun firstLongParameter(uri: Uri, vararg names: String): Long {
        names.forEach { name ->
            val raw = uri.getQueryParameter(name) ?: return@forEach
            val value = parseLong(raw)
            if (value != 0L) return value
        }
        return 0L
    }

    private fun parseLong(raw: String): Long {
        val value = raw.trim()
        if (value.isEmpty()) return 0L
        return value.toLongOrNull()
            ?: value.removePrefix("0x").removePrefix("0X").toLongOrNull(16)
            ?: 0L
    }
}
