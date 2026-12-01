package com.maekom.mongolens.mongo

import com.maekom.mongolens.config.MongoLensSettings
import org.bson.BsonDateTime
import org.bson.BsonString
import org.bson.BsonValue
import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Date

/**
 * Pure Kotlin (ZERO IntelliJ UI dependencies) relative date macro parser, timezone boundary calculator,
 * pre-parse JSON macro replacer, and live preview formatter.
 *
 * Supported tokens (case-insensitive):
 * - `#now`, `#today`, `#yesterday`, `#thisweek` (Monday 00:00:00.000), `#thismonth` (1st day 00:00:00.000)
 * - Relative offsets `#last<N><unit>`: `#last15m`, `#last1h`, `#last1hour`, `#last24h`, `#last7d`, `#last7days`, `#last30d`, `#last30days`, ...
 * - Trailing arithmetic modifiers: `#today-9h`, `#today+1d`, `#now-30m`, etc.
 */
object DateMacroResolver {

    val KST_ZONE: ZoneId = ZoneId.of("Asia/Seoul")
    val UTC_ZONE: ZoneId = ZoneOffset.UTC

    enum class MacroTimezone(val code: String, val zoneId: ZoneId) {
        KST("KST", KST_ZONE),
        UTC("UTC", UTC_ZONE);

        companion object {
            fun fromCode(code: String?): MacroTimezone =
                if (code?.trim().equals("UTC", ignoreCase = true)) UTC else KST
        }
    }

    data class MacroPreset(
        val token: String,
        val labelKo: String,
        val labelEn: String
    )

    data class PreviewInfo(
        val timezone: MacroTimezone,
        val badgeText: String,
        val detailText: String,
        val fullText: String
    )

    val PRESET_MACROS: List<MacroPreset> = listOf(
        MacroPreset("#now", "현재 시각", "Current time"),
        MacroPreset("#today", "오늘 00:00", "Today 00:00"),
        MacroPreset("#yesterday", "어제 00:00", "Yesterday 00:00"),
        MacroPreset("#last15m", "최근 15분", "Last 15 min"),
        MacroPreset("#last1hour", "최근 1시간", "Last 1 hour"),
        MacroPreset("#last24h", "최근 24시간", "Last 24 hours"),
        MacroPreset("#last7days", "최근 7일", "Last 7 days"),
        MacroPreset("#last30days", "최근 30일", "Last 30 days"),
        MacroPreset("#thisweek", "이번 주 월요일 00:00", "This week (Mon 00:00)"),
        MacroPreset("#thismonth", "이번 달 1일 00:00", "This month (1st 00:00)")
    )

    private const val UNIT_PATTERN = """(?:minutes?|mins?|m|hours?|hrs?|h|days?|d|weeks?|wks?|w)"""
    private val FULL_MACRO_REGEX = Regex(
        """^#(now|today|yesterday|thisweek|thismonth|last(\d+)($UNIT_PATTERN))((?:[+-]\d+$UNIT_PATTERN)*)$""",
        RegexOption.IGNORE_CASE
    )
    private val ARITH_MOD_REGEX = Regex(
        """([+-])(\d+)($UNIT_PATTERN)""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_MACRO_REGEX = Regex(
        """#(?:now|today|yesterday|thisweek|thismonth|last\d+$UNIT_PATTERN)(?:[+-]\d+$UNIT_PATTERN)*(?![A-Za-z0-9_])""",
        RegexOption.IGNORE_CASE
    )

    private val UTC_ISO_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        .withZone(UTC_ZONE)
    private val KST_ISO_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS+09:00")
        .withZone(KST_ZONE)
    private val KST_DISPLAY_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(KST_ZONE)

    fun currentTimezone(): MacroTimezone =
        MacroTimezone.fromCode(MongoLensSettings.getInstance().macroTimezoneMode)

    fun formatUtcIso(instant: Instant): String = UTC_ISO_FMT.format(instant)

    fun formatKstIso(instant: Instant): String = KST_ISO_FMT.format(instant)

    fun formatKstDisplay(instant: Instant): String = KST_DISPLAY_FMT.format(instant)

    fun formatForStringSchema(instant: Instant, timezone: MacroTimezone = currentTimezone()): String =
        when (timezone) {
            MacroTimezone.KST -> formatKstIso(instant)
            MacroTimezone.UTC -> formatUtcIso(instant)
        }

    /**
     * Resolves a single date macro token (with or without outer quotes) to a UTC `Instant`.
     * Day/week/month boundaries (`#today`, `#yesterday`, `#thisweek`, `#thismonth`) are strictly computed
     * at `00:00:00.000` in the selected `timezone` and then converted to UTC `Instant`.
     */
    fun resolveInstant(
        rawToken: String,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC()
    ): Instant? {
        val unquoted = stripOuterQuotes(rawToken.trim())
        val match = FULL_MACRO_REGEX.matchEntire(unquoted) ?: return null

        val basePart = match.groupValues[1].lowercase()
        val lastAmountStr = match.groupValues[2]
        val lastUnitStr = match.groupValues[3]
        val arithTail = match.groupValues[4]

        val nowInstant = clock.instant()
        val zonedNow = nowInstant.atZone(timezone.zoneId)

        var resolved: Instant = when {
            basePart == "now" -> nowInstant
            basePart == "today" -> zonedNow.toLocalDate().atStartOfDay(timezone.zoneId).toInstant()
            basePart == "yesterday" -> zonedNow.toLocalDate().minusDays(1).atStartOfDay(timezone.zoneId).toInstant()
            basePart == "thisweek" -> zonedNow.toLocalDate()
                .with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                .atStartOfDay(timezone.zoneId)
                .toInstant()
            basePart == "thismonth" -> zonedNow.toLocalDate()
                .withDayOfMonth(1)
                .atStartOfDay(timezone.zoneId)
                .toInstant()
            basePart.startsWith("last") -> {
                val n = lastAmountStr.toLongOrNull() ?: return null
                subtractUnit(nowInstant, n, lastUnitStr) ?: return null
            }
            else -> return null
        }

        if (arithTail.isNotEmpty()) {
            for (mod in ARITH_MOD_REGEX.findAll(arithTail)) {
                val sign = mod.groupValues[1]
                val n = mod.groupValues[2].toLongOrNull() ?: return null
                val unit = mod.groupValues[3]
                val delta = if (sign == "-") -n else n
                resolved = addSignedUnit(resolved, delta, unit) ?: return null
            }
        }
        return resolved
    }

    fun isMacroToken(raw: String): Boolean {
        val unquoted = stripOuterQuotes(raw.trim())
        return FULL_MACRO_REGEX.matches(unquoted)
    }

    fun findMacrosInText(text: String): List<String> {
        if (!text.contains('#')) return emptyList()
        return EMBEDDED_MACRO_REGEX.findAll(text)
            .map { it.value }
            .distinctBy { it.lowercase() }
            .toList()
    }

    /**
     * Resolves a macro value for a target field schema type:
     * - Schema `String`: returns ISO string formatted in the active timezone (`+09:00` for KST, `Z` for UTC).
     * - Schema `Date` or unknown/null: returns `java.util.Date.from(instant)`.
     * - Non-macro input: returns `null` so callers fall back to standard parsing.
     */
    fun resolveForSchemaType(
        rawValue: String,
        schemaType: String?,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC()
    ): Any? {
        val instant = resolveInstant(rawValue, timezone, clock) ?: return null
        return if (schemaType?.trim().equals("string", ignoreCase = true)) {
            formatForStringSchema(instant, timezone)
        } else {
            Date.from(instant)
        }
    }

    /**
     * Resolves a macro value directly into a `BsonValue` (`BsonString` for String schema, `BsonDateTime` otherwise).
     */
    fun resolveToBsonValue(
        rawValue: String,
        schemaType: String?,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC()
    ): BsonValue? {
        val resolved = resolveForSchemaType(rawValue, schemaType, timezone, clock) ?: return null
        return when (resolved) {
            is String -> BsonString(resolved)
            is Date -> BsonDateTime(resolved.time)
            else -> null
        }
    }

    /**
     * Pre-Parse JSON replacement executed BEFORE `Document.parse()` / `BsonDocument.parse()`:
     * - Replaces unquoted macros such as `{ "created_at": { "$gte": #today } }` -> `{ "created_at": { "$gte": { "$date": "..." } } }`
     * - Replaces quoted standalone macro strings such as `{ "created_at": { "$gte": "#today" } }` or `'#today'`
     *   while leaving non-macro strings (e.g. `"hello #today world"`) completely untouched!
     * - When `fieldTypes` identifies the enclosing field as `String`, emits a JSON string formatted in `timezone`
     *   (`+09:00` for KST, `Z` for UTC) instead of `{ "$date": "..." }`.
     */
    fun replaceDateMacrosInJson(
        json: String,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC(),
        fieldTypes: Map<String, String> = emptyMap()
    ): String {
        if (!json.contains('#')) return json

        val sb = StringBuilder(json.length + 64)
        var i = 0
        val keyStack = ArrayDeque<String?>()
        var pendingKey: String? = null
        var expectingValue = false

        fun activeFieldSchemaType(): String? {
            if (fieldTypes.isEmpty()) return null
            val fieldKey = pendingKey?.takeIf { !it.startsWith("$") }
                ?: keyStack.lastOrNull { it != null && !it.startsWith("$") }
                ?: return null
            return fieldTypes[fieldKey] ?: fieldTypes[fieldKey.substringAfterLast('.')]
        }

        fun formatMacroJsonLiteral(instant: Instant): String {
            val st = activeFieldSchemaType()
            return if (st?.trim().equals("string", ignoreCase = true)) {
                "\"${formatForStringSchema(instant, timezone)}\""
            } else {
                """{"${'$'}date": "${formatUtcIso(instant)}"}"""
            }
        }

        while (i < json.length) {
            val c = json[i]
            when {
                c == '"' || c == '\'' -> {
                    val quoteChar = c
                    val start = i
                    i++
                    val content = StringBuilder()
                    while (i < json.length) {
                        val ch = json[i]
                        if (ch == '\\' && i + 1 < json.length) {
                            content.append(ch).append(json[i + 1])
                            i += 2
                            continue
                        }
                        if (ch == quoteChar) {
                            i++
                            break
                        }
                        content.append(ch)
                        i++
                    }
                    val rawTokenText = content.toString()
                    // Check if this string is followed by ':' (meaning it's a JSON key, not a value)
                    var look = i
                    while (look < json.length && json[look].isWhitespace()) look++
                    val isObjectKey = look < json.length && json[look] == ':'

                    if (!isObjectKey) {
                        val instant = resolveInstant(rawTokenText, timezone, clock)
                        if (instant != null) {
                            sb.append(formatMacroJsonLiteral(instant))
                            expectingValue = false
                            continue
                        }
                    } else {
                        pendingKey = rawTokenText
                    }
                    sb.append(json, start, i)
                }

                c == '#' -> {
                    val m = EMBEDDED_MACRO_REGEX.matchAt(json, i)
                    if (m != null) {
                        val instant = resolveInstant(m.value, timezone, clock)
                        if (instant != null) {
                            sb.append(formatMacroJsonLiteral(instant))
                            i = m.range.last + 1
                            expectingValue = false
                            continue
                        }
                    }
                    sb.append(c)
                    i++
                }

                c == '{' -> {
                    keyStack.addLast(pendingKey)
                    pendingKey = null
                    expectingValue = false
                    sb.append(c)
                    i++
                }

                c == '}' -> {
                    if (keyStack.isNotEmpty()) keyStack.removeLast()
                    pendingKey = null
                    expectingValue = false
                    sb.append(c)
                    i++
                }

                c == ':' -> {
                    expectingValue = true
                    sb.append(c)
                    i++
                }

                c == ',' -> {
                    pendingKey = null
                    expectingValue = false
                    sb.append(c)
                    i++
                }

                // Track unquoted object keys (e.g. `{ created_at: { $gte: #today } }`)
                !expectingValue && (c.isLetter() || c == '_' || c == '$') -> {
                    val start = i
                    while (i < json.length && (json[i].isLetterOrDigit() || json[i] == '_' || json[i] == '$' || json[i] == '.' || json[i] == '-')) {
                        i++
                    }
                    val ident = json.substring(start, i)
                    var look = i
                    while (look < json.length && json[look].isWhitespace()) look++
                    if (look < json.length && json[look] == ':') {
                        pendingKey = ident
                    }
                    sb.append(ident)
                }

                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /**
     * Formats the 1-line inline preview bar shown ONLY when the input contains at least one valid date macro:
     * - KST: `🕒 [KST 기준 ⇄] 2026-12-01 00:00:00 → DB 쿼리(UTC): 2026-11-30T15:00:00.000Z`
     * - UTC: `🕒 [UTC 기준 ⇄] 2026-12-01T00:00:00.000Z | 한국 시간(KST): 2026-12-01 09:00:00`
     */
    fun buildPreviewInfo(
        text: String,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC()
    ): PreviewInfo? {
        val macros = findMacrosInText(text)
        if (macros.isEmpty()) return null

        val resolvedPairs = macros.mapNotNull { token ->
            resolveInstant(token, timezone, clock)?.let { token to it }
        }
        if (resolvedPairs.isEmpty()) return null

        val badgeText = when (timezone) {
            MacroTimezone.KST -> "[KST 기준 ⇄]"
            MacroTimezone.UTC -> "[UTC 기준 ⇄]"
        }

        val detailText = if (resolvedPairs.size == 1) {
            formatSinglePreviewDetail(resolvedPairs[0].second, timezone)
        } else {
            resolvedPairs.take(2).joinToString("  ·  ") { (tok, inst) ->
                "$tok → ${formatSinglePreviewDetail(inst, timezone)}"
            }
        }

        val fullText = "🕒 $badgeText $detailText"
        return PreviewInfo(
            timezone = timezone,
            badgeText = badgeText,
            detailText = detailText,
            fullText = fullText
        )
    }

    private fun formatSinglePreviewDetail(instant: Instant, timezone: MacroTimezone): String =
        when (timezone) {
            MacroTimezone.KST -> "${formatKstDisplay(instant)} → DB 쿼리(UTC): ${formatUtcIso(instant)}"
            MacroTimezone.UTC -> "${formatUtcIso(instant)} | 한국 시간(KST): ${formatKstDisplay(instant)}"
        }

    /**
     * Formats the right-side live timestamp shown in the compact macro popup list.
     * In UTC mode, includes the KST time alongside UTC so Korean developers avoid 9-hour confusion.
     */
    fun formatPopupTimestamp(
        instant: Instant,
        timezone: MacroTimezone = currentTimezone()
    ): String = when (timezone) {
        MacroTimezone.KST -> "${formatKstDisplay(instant)} (KST)"
        MacroTimezone.UTC -> "${formatUtcIso(instant)}  |  KST ${formatKstDisplay(instant)}"
    }

    private fun stripOuterQuotes(s: String): String {
        if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length - 1).trim()
        }
        return s
    }

    private fun subtractUnit(instant: Instant, amount: Long, unit: String): Instant? =
        addSignedUnit(instant, -amount, unit)

    private fun addSignedUnit(instant: Instant, delta: Long, unit: String): Instant? {
        return when (unit.lowercase()) {
            "m", "min", "mins", "minute", "minutes" -> instant.plus(delta, ChronoUnit.MINUTES)
            "h", "hr", "hrs", "hour", "hours" -> instant.plus(delta, ChronoUnit.HOURS)
            "d", "day", "days" -> instant.plus(delta, ChronoUnit.DAYS)
            "w", "wk", "wks", "week", "weeks" -> instant.plus(delta * 7L, ChronoUnit.DAYS)
            else -> null
        }
    }
}
