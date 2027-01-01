package com.chapterchain.app.domain

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class DeviceDetails(
    val appVersion: String,
    val device: String,
    val androidVersion: String,
    val webViewVersion: String,
)

/** Turns an [ErrorReport] into the plain-text log that "Copy Log" puts on the clipboard. */
object DiagnosticFormatter {
    private val prettyJson = Json { prettyPrint = true }

    fun timestamp(millis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
            Instant.ofEpochMilli(millis).atZone(zone).truncatedTo(ChronoUnit.SECONDS),
        )

    fun format(report: ErrorReport, device: DeviceDetails, zone: ZoneId = ZoneId.systemDefault()): String {
        val d = report.diagnostics
        val text = buildString {
            appendLine("=== Chapter Chain diagnostic log ===")
            field("Time", timestamp(report.timestamp, zone))
            field("App version", device.appVersion)
            field("Device", "${device.device}, Android ${device.androidVersion}")
            field("WebView", device.webViewVersion)
            appendLine()
            field("Error", "${report.category.title} [${report.category.name}]")
            field("Reason", report.message)
            field("Account", report.accountName)
            field("Novel", report.novelTitle)
            field("Batch", report.batchId?.let { "#$it" })
            field(
                "Progress",
                report.targetChapters?.let { "${report.completedChapters ?: 0}/$it chapters" },
            )
            field("Current URL", d.currentUrl)
            field("Target URL", d.targetUrl)
            field("Page title", d.pageTitle)
            section("HTTP / WebView", d.webViewDetails)
            section("Hydration diagnostic", d.hydrationJson?.let(::pretty))
            section("JavaScript console", d.consoleMessages.joinToString("\n"))
            section("Stack trace", report.stackTrace)
        }
        return Redaction.scrub(text.trimEnd())
    }

    private fun StringBuilder.field(name: String, value: String?) {
        appendLine("$name: ${value?.takeIf { it.isNotBlank() } ?: "-"}")
    }

    private fun StringBuilder.section(title: String, body: String?) {
        if (body.isNullOrBlank()) return
        appendLine()
        appendLine("--- $title ---")
        appendLine(body.trimEnd())
    }

    private fun pretty(json: String): String = try {
        prettyJson.encodeToString(JsonElement.serializer(), Json.parseToJsonElement(json))
    } catch (e: Exception) {
        json
    }
}
