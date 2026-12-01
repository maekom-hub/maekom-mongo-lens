package com.maekom.mongolens.config

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.util.Disposer
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Application-level persistent settings for Maekom Mongo Lens.
 * Persists `queryTimeoutSeconds` (default 40s, clamped to 5..600s) and
 * `macroTimezoneMode` (`"KST"` = Asia/Seoul, `"UTC"` = ZoneOffset.UTC) to `maekom-mongo-lens.xml`.
 */
@Service(Service.Level.APP)
@State(
    name = "MaekomMongoLensSettings",
    storages = [Storage("maekom-mongo-lens.xml")]
)
class MongoLensSettings : PersistentStateComponent<MongoLensSettings.State> {

    data class State(
        var queryTimeoutSeconds: Int = DEFAULT_QUERY_TIMEOUT_SECONDS,
        var macroTimezoneMode: String = DEFAULT_MACRO_TIMEZONE_MODE
    )

    private var myState = State()
    private val timezoneListeners = CopyOnWriteArrayList<(String) -> Unit>()

    var queryTimeoutSeconds: Int
        get() = clampTimeoutSeconds(myState.queryTimeoutSeconds)
        set(value) {
            myState.queryTimeoutSeconds = clampTimeoutSeconds(value)
        }

    var macroTimezoneMode: String
        get() = normalizeTimezoneMode(myState.macroTimezoneMode)
        set(value) {
            val normalized = normalizeTimezoneMode(value)
            if (myState.macroTimezoneMode != normalized) {
                myState.macroTimezoneMode = normalized
                notifyTimezoneListeners(normalized)
            }
        }

    fun macroZoneId(): ZoneId = zoneIdForMode(macroTimezoneMode)

    fun toggleMacroTimezoneMode(): String {
        val next = if (macroTimezoneMode == TIMEZONE_UTC) TIMEZONE_KST else TIMEZONE_UTC
        macroTimezoneMode = next
        return next
    }

    fun addTimezoneListener(parentDisposable: Disposable, listener: (String) -> Unit) {
        timezoneListeners.add(listener)
        Disposer.register(parentDisposable) {
            timezoneListeners.remove(listener)
        }
    }

    private fun notifyTimezoneListeners(mode: String) {
        for (listener in timezoneListeners) {
            runCatching { listener(mode) }
        }
    }

    fun queryTimeoutMillis(): Long = queryTimeoutSeconds * 1000L

    override fun getState(): State = State(
        queryTimeoutSeconds = clampTimeoutSeconds(myState.queryTimeoutSeconds),
        macroTimezoneMode = normalizeTimezoneMode(myState.macroTimezoneMode)
    )

    override fun loadState(state: State) {
        val prevTz = normalizeTimezoneMode(myState.macroTimezoneMode)
        val nextTz = normalizeTimezoneMode(state.macroTimezoneMode)
        myState = State(
            queryTimeoutSeconds = clampTimeoutSeconds(state.queryTimeoutSeconds),
            macroTimezoneMode = nextTz
        )
        if (prevTz != nextTz) {
            notifyTimezoneListeners(nextTz)
        }
    }

    companion object {
        const val DEFAULT_QUERY_TIMEOUT_SECONDS: Int = 40
        const val MIN_QUERY_TIMEOUT_SECONDS: Int = 5
        const val MAX_QUERY_TIMEOUT_SECONDS: Int = 600

        const val TIMEZONE_KST: String = "KST"
        const val TIMEZONE_UTC: String = "UTC"
        const val DEFAULT_MACRO_TIMEZONE_MODE: String = TIMEZONE_KST

        val KST_ZONE_ID: ZoneId = ZoneId.of("Asia/Seoul")
        val UTC_ZONE_ID: ZoneId = ZoneOffset.UTC

        private val headlessFallback = MongoLensSettings()

        fun clampTimeoutSeconds(raw: Int): Int =
            raw.coerceIn(MIN_QUERY_TIMEOUT_SECONDS, MAX_QUERY_TIMEOUT_SECONDS)

        fun normalizeTimezoneMode(raw: String?): String =
            if (raw?.trim().equals(TIMEZONE_UTC, ignoreCase = true)) TIMEZONE_UTC else TIMEZONE_KST

        fun zoneIdForMode(mode: String?): ZoneId =
            if (normalizeTimezoneMode(mode) == TIMEZONE_UTC) UTC_ZONE_ID else KST_ZONE_ID

        fun toTimeoutMillis(seconds: Int): Long =
            clampTimeoutSeconds(seconds) * 1000L

        /**
         * Returns true ONLY when a query actually timed out and was NOT manually stopped by the user.
         */
        fun shouldShowTimeoutGuide(isTimedOut: Boolean, isStopRequested: Boolean): Boolean =
            isTimedOut && !isStopRequested

        fun getInstance(): MongoLensSettings {
            val app = runCatching { ApplicationManager.getApplication() }.getOrNull()
            return if (app != null && !app.isDisposed) {
                runCatching { app.getService(MongoLensSettings::class.java) }.getOrNull() ?: headlessFallback
            } else {
                headlessFallback
            }
        }
    }
}
