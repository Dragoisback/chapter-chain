package com.chapterchain.app.domain

import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

data class DelayRange(val minSeconds: Int, val maxSeconds: Int) {
    /** A uniformly random delay inside the range, in milliseconds. */
    fun pickMillis(random: Random): Long {
        val low = max(0, min(minSeconds, maxSeconds)) * 1000L
        val high = max(0, max(minSeconds, maxSeconds)) * 1000L
        return if (high <= low) low else random.nextLong(low, high + 1)
    }
}

data class RunSettings(
    val intraDelay: DelayRange = DelayRange(5, 15),
    val interDelay: DelayRange = DelayRange(20, 120),
    val checkInPauseSeconds: Int = 15,
    val hydrationTimeoutSeconds: Int = 60,
    val settleDelaySeconds: Int = 2,
    /** Paid-chapter teasers run to about 200 words, so anything shorter than this is not accepted. */
    val minChapterWords: Int = 250,
    val reloginIntervalDays: Int = 10,
) {
    /** Forces every value into its safe range. The 120 second inter-novel cap is enforced here. */
    fun sanitized(): RunSettings {
        val intraMin = intraDelay.minSeconds.coerceIn(0, MAX_INTRA_SECONDS)
        val intraMax = intraDelay.maxSeconds.coerceIn(intraMin, MAX_INTRA_SECONDS)
        val interMax = interDelay.maxSeconds.coerceIn(0, MAX_INTER_NOVEL_SECONDS)
        val interMin = interDelay.minSeconds.coerceIn(0, interMax)
        return RunSettings(
            intraDelay = DelayRange(intraMin, intraMax),
            interDelay = DelayRange(interMin, interMax),
            checkInPauseSeconds = checkInPauseSeconds.coerceIn(0, 120),
            hydrationTimeoutSeconds = hydrationTimeoutSeconds.coerceIn(15, 300),
            settleDelaySeconds = settleDelaySeconds.coerceIn(0, 30),
            minChapterWords = minChapterWords.coerceIn(20, 2000),
            reloginIntervalDays = reloginIntervalDays.coerceIn(1, 90),
        )
    }

    /** Messages for values a form should refuse rather than silently adjust. */
    fun validationErrors(): List<String> = buildList {
        if (intraDelay.minSeconds < 0 || intraDelay.maxSeconds > MAX_INTRA_SECONDS) {
            add("Chapter delay must be between 0 and $MAX_INTRA_SECONDS seconds.")
        }
        if (intraDelay.minSeconds > intraDelay.maxSeconds) add("Chapter delay: minimum is above maximum.")
        if (interDelay.maxSeconds > MAX_INTER_NOVEL_SECONDS) {
            add("Novel delay cannot exceed $MAX_INTER_NOVEL_SECONDS seconds.")
        }
        if (interDelay.minSeconds < 0) add("Novel delay cannot be negative.")
        if (interDelay.minSeconds > interDelay.maxSeconds) add("Novel delay: minimum is above maximum.")
        if (checkInPauseSeconds !in 0..120) add("Check-in pause must be 0 to 120 seconds.")
        if (hydrationTimeoutSeconds !in 15..300) add("Chapter timeout must be 15 to 300 seconds.")
        if (settleDelaySeconds !in 0..30) add("Settle delay must be 0 to 30 seconds.")
        if (minChapterWords !in 20..2000) add("Minimum chapter words must be 20 to 2000.")
        if (reloginIntervalDays !in 1..90) add("Re-login interval must be 1 to 90 days.")
    }

    companion object {
        const val MAX_INTER_NOVEL_SECONDS = 120
        const val MAX_INTRA_SECONDS = 600
    }
}
