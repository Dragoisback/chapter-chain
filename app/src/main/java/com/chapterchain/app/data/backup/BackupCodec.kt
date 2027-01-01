package com.chapterchain.app.data.backup

import com.chapterchain.app.domain.ChapterUrls
import com.chapterchain.app.domain.DelayRange
import com.chapterchain.app.domain.RunSettings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class BackupNovel(
    val title: String,
    val novelSlug: String,
    val lastVisitedChapterUrl: String,
    val lastVisitedChapterNumber: Int?,
    val lastVisitedChapterTitle: String?,
    val chaptersToUnlockPerRun: Int,
    val isEnabled: Boolean,
)

/** There are deliberately no email, password or cookie fields. */
data class BackupAccount(
    val displayName: String,
    val isEnabled: Boolean,
    val sortOrder: Int,
    val forceReloginIntervalDays: Int?,
    val novels: List<BackupNovel>,
)

data class BackupSettings(
    val run: RunSettings,
    val reminderEnabled: Boolean,
    val fullAutoRun: Boolean,
)

data class BackupData(
    val exportedAt: Long,
    val accounts: List<BackupAccount>,
    val settings: BackupSettings?,
)

class BackupFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

object BackupCodec {
    private const val FORMAT = "chapterchain-backup"
    private const val VERSION = 1
    const val MAX_CHAPTERS_PER_RUN = 50

    private val pretty = Json { prettyPrint = true }

    fun encode(data: BackupData): String {
        val root = buildJsonObject {
            put("format", FORMAT)
            put("version", VERSION)
            put("exportedAt", data.exportedAt)
            putJsonArray("accounts") {
                data.accounts.forEach { account ->
                    addJsonObject {
                        put("displayName", account.displayName)
                        put("isEnabled", account.isEnabled)
                        put("sortOrder", account.sortOrder)
                        account.forceReloginIntervalDays?.let { put("forceReloginIntervalDays", it) }
                        putJsonArray("novels") {
                            account.novels.forEach { novel ->
                                addJsonObject {
                                    put("title", novel.title)
                                    put("novelSlug", novel.novelSlug)
                                    put("lastVisitedChapterUrl", novel.lastVisitedChapterUrl)
                                    novel.lastVisitedChapterNumber?.let { put("lastVisitedChapterNumber", it) }
                                    novel.lastVisitedChapterTitle?.let { put("lastVisitedChapterTitle", it) }
                                    put("chaptersToUnlockPerRun", novel.chaptersToUnlockPerRun)
                                    put("isEnabled", novel.isEnabled)
                                }
                            }
                        }
                    }
                }
            }
            data.settings?.let { settings ->
                putJsonObject("settings") {
                    val run = settings.run
                    put("fullAutoRun", settings.fullAutoRun)
                    put("reminderEnabled", settings.reminderEnabled)
                    put("intraDelayMinSeconds", run.intraDelay.minSeconds)
                    put("intraDelayMaxSeconds", run.intraDelay.maxSeconds)
                    put("interDelayMinSeconds", run.interDelay.minSeconds)
                    put("interDelayMaxSeconds", run.interDelay.maxSeconds)
                    put("checkInPauseSeconds", run.checkInPauseSeconds)
                    put("hydrationTimeoutSeconds", run.hydrationTimeoutSeconds)
                    put("settleDelaySeconds", run.settleDelaySeconds)
                    put("minChapterWords", run.minChapterWords)
                    put("reloginIntervalDays", run.reloginIntervalDays)
                }
            }
        }
        return pretty.encodeToString(JsonElement.serializer(), root)
    }

    /** Reads the whole file or nothing: any bad entry throws, so an import is never half applied. */
    fun decode(text: String): BackupData {
        val root = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (e: Exception) {
            throw BackupFormatException("This file is not valid JSON.", e)
        } ?: throw BackupFormatException("This file is not a Chapter Chain backup.")
        if (root.string("format") != FORMAT) throw BackupFormatException("This file is not a Chapter Chain backup.")
        val version = root.int("version")
        if (version != VERSION) throw BackupFormatException("Backup version $version is not supported.")
        val accounts = (root["accounts"] as? JsonArray).orEmpty().map { decodeAccount(it) }
        val settings = (root["settings"] as? JsonObject)?.let { decodeSettings(it) }
        return BackupData(root.long("exportedAt") ?: 0L, accounts, settings)
    }

    private fun decodeAccount(element: JsonElement): BackupAccount {
        val json = element as? JsonObject ?: throw BackupFormatException("An account entry is malformed.")
        val name = json.string("displayName")?.trim()
        if (name.isNullOrEmpty()) throw BackupFormatException("An account has no name.")
        return BackupAccount(
            displayName = name,
            isEnabled = json.bool("isEnabled") ?: true,
            sortOrder = json.int("sortOrder") ?: 0,
            forceReloginIntervalDays = json.int("forceReloginIntervalDays")?.coerceIn(1, 90),
            novels = (json["novels"] as? JsonArray).orEmpty().map { decodeNovel(it, name) },
        )
    }

    private fun decodeNovel(element: JsonElement, accountName: String): BackupNovel {
        val json = element as? JsonObject
            ?: throw BackupFormatException("A novel entry under $accountName is malformed.")
        val ref = ChapterUrls.parse(json.string("lastVisitedChapterUrl"))
            ?: throw BackupFormatException("A novel under $accountName has no valid chapter link.")
        return BackupNovel(
            title = json.string("title")?.trim()?.takeIf { it.isNotEmpty() }
                ?: ChapterUrls.titleFromSlug(ref.novelSlug),
            novelSlug = ref.novelSlug,
            lastVisitedChapterUrl = ref.url,
            lastVisitedChapterNumber = json.int("lastVisitedChapterNumber")
                ?: ChapterUrls.chapterNumber(ref.chapterSlug),
            lastVisitedChapterTitle = json.string("lastVisitedChapterTitle"),
            chaptersToUnlockPerRun = (json.int("chaptersToUnlockPerRun") ?: 1).coerceIn(1, MAX_CHAPTERS_PER_RUN),
            isEnabled = json.bool("isEnabled") ?: true,
        )
    }

    private fun decodeSettings(json: JsonObject): BackupSettings {
        val d = RunSettings()
        val run = RunSettings(
            intraDelay = DelayRange(
                json.int("intraDelayMinSeconds") ?: d.intraDelay.minSeconds,
                json.int("intraDelayMaxSeconds") ?: d.intraDelay.maxSeconds,
            ),
            interDelay = DelayRange(
                json.int("interDelayMinSeconds") ?: d.interDelay.minSeconds,
                json.int("interDelayMaxSeconds") ?: d.interDelay.maxSeconds,
            ),
            checkInPauseSeconds = json.int("checkInPauseSeconds") ?: d.checkInPauseSeconds,
            hydrationTimeoutSeconds = json.int("hydrationTimeoutSeconds") ?: d.hydrationTimeoutSeconds,
            settleDelaySeconds = json.int("settleDelaySeconds") ?: d.settleDelaySeconds,
            minChapterWords = json.int("minChapterWords") ?: d.minChapterWords,
            reloginIntervalDays = json.int("reloginIntervalDays") ?: d.reloginIntervalDays,
        ).sanitized()
        return BackupSettings(
            run = run,
            reminderEnabled = json.bool("reminderEnabled") ?: true,
            fullAutoRun = json.bool("fullAutoRun") ?: false,
        )
    }

    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

    private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.content

    private fun JsonObject.int(key: String): Int? = primitive(key)?.takeIf { !it.isString }?.intOrNull

    private fun JsonObject.long(key: String): Long? = primitive(key)?.takeIf { !it.isString }?.longOrNull

    private fun JsonObject.bool(key: String): Boolean? = primitive(key)?.takeIf { !it.isString }?.booleanOrNull
}
