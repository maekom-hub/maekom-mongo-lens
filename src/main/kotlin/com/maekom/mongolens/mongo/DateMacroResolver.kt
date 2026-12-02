package com.maekom.mongolens.mongo

import com.maekom.mongolens.config.MongoLensSettings
import com.maekom.mongolens.i18n.I18n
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
        val labelEn: String,
        val i18nKey: String = ""
    ) {
        fun displayLabel(lang: I18n.Lang = I18n.getLang()): String =
            if (lang == I18n.Lang.EN) labelEn else labelKo

        fun matchesFilter(query: String): Boolean {
            val q = query.trim().removePrefix("#").lowercase()
            if (q.isEmpty()) return true
            return token.lowercase().contains(q) ||
                labelKo.lowercase().contains(q) ||
                labelEn.lowercase().contains(q)
        }
    }

    data class PreviewInfo(
        val timezone: MacroTimezone,
        val badgeText: String,
        val detailText: String,
        val fullText: String
    )

    data class RangePreset(
        val id: String,
        val labelKo: String,
        val labelEn: String,
        val keywords: List<String>,
        val startMacro: String,
        val endMacro: String,
        val i18nKey: String = ""
    ) {
        fun displayLabel(lang: I18n.Lang = I18n.getLang()): String =
            if (lang == I18n.Lang.EN) labelEn else labelKo

        fun matchesFilter(query: String): Boolean {
            val q = query.trim().removePrefix("#").lowercase()
            if (q.isEmpty()) return true
            return labelKo.lowercase().contains(q) ||
                labelEn.lowercase().contains(q) ||
                startMacro.lowercase().contains(q) ||
                endMacro.lowercase().contains(q) ||
                keywords.any { it.lowercase().contains(q) }
        }
    }

    val RANGE_PRESETS: List<RangePreset> = listOf(
        RangePreset(
            id = "today_range",
            labelKo = "오늘 하루치",
            labelEn = "Today (Full Day)",
            keywords = listOf("오늘", "today", "하루"),
            startMacro = "#today",
            endMacro = "#tomorrow",
            i18nKey = "macro.range.today"
        ),
        RangePreset(
            id = "yesterday_range",
            labelKo = "어제 하루치",
            labelEn = "Yesterday (Full Day)",
            keywords = listOf("어제", "yesterday", "하루"),
            startMacro = "#yesterday",
            endMacro = "#today",
            i18nKey = "macro.range.yesterday"
        ),
        RangePreset(
            id = "last1h_range",
            labelKo = "최근 1시간 범위",
            labelEn = "Last 1 Hour Range",
            keywords = listOf("1시간", "1h", "1hour", "최근"),
            startMacro = "#last1hour",
            endMacro = "#now",
            i18nKey = "macro.range.last1h"
        ),
        RangePreset(
            id = "last7d_range",
            labelKo = "최근 7일 범위",
            labelEn = "Last 7 Days Range",
            keywords = listOf("7일", "7d", "7days", "최근"),
            startMacro = "#last7days",
            endMacro = "#now",
            i18nKey = "macro.range.last7d"
        ),
        RangePreset(
            id = "thismonth_range",
            labelKo = "이번 달 전체",
            labelEn = "This Month to Now",
            keywords = listOf("이번달", "month", "thismonth", "달"),
            startMacro = "#thismonth",
            endMacro = "#now",
            i18nKey = "macro.range.thismonth"
        )
    )

    val PRESET_MACROS: List<MacroPreset> = listOf(
        MacroPreset("#now", "현재 시각 (#now)", "Current Time (#now)", "macro.single.now"),
        MacroPreset("#today", "오늘 자정 (#today)", "Today 00:00 (#today)", "macro.single.today"),
        MacroPreset("#yesterday", "어제 자정 (#yesterday)", "Yesterday 00:00 (#yesterday)", "macro.single.yesterday"),
        MacroPreset("#tomorrow", "내일 자정 (#tomorrow)", "Tomorrow 00:00 (#tomorrow)", "macro.single.tomorrow"),
        MacroPreset("#last15m", "15분 전 (#last15m)", "Last 15 Mins (#last15m)", "macro.single.last15m"),
        MacroPreset("#last1hour", "1시간 전 (#last1hour)", "Last 1 Hour (#last1hour)", "macro.single.last1hour"),
        MacroPreset("#last24h", "24시간 전 (#last24h)", "Last 24 Hours (#last24h)", "macro.single.last24h"),
        MacroPreset("#last7days", "7일 전 (#last7days)", "Last 7 Days (#last7days)", "macro.single.last7days"),
        MacroPreset("#last30days", "30일 전 (#last30days)", "Last 30 Days (#last30days)", "macro.single.last30days"),
        MacroPreset("#thisweek", "이번 주 월요일 (#thisweek)", "This Week Mon (#thisweek)", "macro.single.thisweek"),
        MacroPreset("#thismonth", "이번 달 1일 (#thismonth)", "This Month 1st (#thismonth)", "macro.single.thismonth")
    )

    fun operatorLabel(mongoOp: String, lang: I18n.Lang = I18n.getLang()): String = when (mongoOp) {
        "\$gte" -> if (lang == I18n.Lang.EN) "After (>=)" else "이후 (>=)"
        "\$lte" -> if (lang == I18n.Lang.EN) "Before (<=)" else "이전 (<=)"
        "\$gt" -> if (lang == I18n.Lang.EN) "Greater (>)" else "초과 (>)"
        "\$lt" -> if (lang == I18n.Lang.EN) "Less (<)" else "미만 (<)"
        else -> mongoOp
    }

    private const val UNIT_PATTERN = """(?:minutes?|mins?|m|hours?|hrs?|h|days?|d|weeks?|wks?|w)"""
    private val FULL_MACRO_REGEX = Regex(
        """^#(now|today|tomorrow|yesterday|thisweek|thismonth|last(\d+)($UNIT_PATTERN))((?:[+-]\d+$UNIT_PATTERN)*)$""",
        RegexOption.IGNORE_CASE
    )
    private val ARITH_MOD_REGEX = Regex(
        """([+-])(\d+)($UNIT_PATTERN)""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_MACRO_REGEX = Regex(
        """#(?:now|today|tomorrow|yesterday|thisweek|thismonth|last\d+$UNIT_PATTERN)(?:[+-]\d+$UNIT_PATTERN)*(?![A-Za-z0-9_])""",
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
            basePart == "tomorrow" -> zonedNow.toLocalDate().plusDays(1).atStartOfDay(timezone.zoneId).toInstant()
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
     * - KO KST: `🕒 [KST 기준 ⇄] 2026-12-01 00:00:00 → DB 쿼리(UTC): 2026-11-30T15:00:00.000Z`
     * - KO UTC: `🕒 [UTC 기준 ⇄] 2026-12-01T00:00:00.000Z | 한국 시간(KST): 2026-12-01 09:00:00`
     * - EN KST: `🕒 [KST Base ⇄] 2026-12-01 00:00:00 → DB Query(UTC): 2026-11-30T15:00:00.000Z`
     * - EN UTC: `🕒 [UTC Base ⇄] 2026-12-01T00:00:00.000Z | Korea(KST): 2026-12-01 09:00:00`
     */
    fun buildPreviewInfo(
        text: String,
        timezone: MacroTimezone = currentTimezone(),
        clock: Clock = Clock.systemUTC(),
        lang: I18n.Lang = I18n.getLang()
    ): PreviewInfo? {
        val macros = findMacrosInText(text)
        if (macros.isEmpty()) return null

        val resolvedPairs = macros.mapNotNull { token ->
            resolveInstant(token, timezone, clock)?.let { token to it }
        }
        if (resolvedPairs.isEmpty()) return null

        val isEn = lang == I18n.Lang.EN
        val badgeText = when (timezone) {
            MacroTimezone.KST -> if (isEn) "[KST Base ⇄]" else "[KST 기준 ⇄]"
            MacroTimezone.UTC -> if (isEn) "[UTC Base ⇄]" else "[UTC 기준 ⇄]"
        }

        val detailText = if (resolvedPairs.size == 1) {
            formatSinglePreviewDetail(resolvedPairs[0].second, timezone, isEn)
        } else {
            val first = resolvedPairs[0].second
            val last = resolvedPairs.last().second
            val dbPrefix = "→ DB(UTC):"
            val kstPrefix = if (isEn) "| Korea(KST):" else "| 한국(KST):"
            when (timezone) {
                MacroTimezone.KST ->
                    "${formatKstDisplay(first)} ~ ${formatKstDisplay(last)} $dbPrefix ${formatUtcIso(first)} ~ ${formatUtcIso(last)}"
                MacroTimezone.UTC ->
                    "${formatUtcIso(first)} ~ ${formatUtcIso(last)} $kstPrefix ${formatKstDisplay(first)} ~ ${formatKstDisplay(last)}"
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

    private fun formatSinglePreviewDetail(instant: Instant, timezone: MacroTimezone, isEn: Boolean): String =
        when (timezone) {
            MacroTimezone.KST -> {
                val dbLabel = if (isEn) "→ DB Query(UTC):" else "→ DB 쿼리(UTC):"
                "${formatKstDisplay(instant)} $dbLabel ${formatUtcIso(instant)}"
            }
            MacroTimezone.UTC -> {
                val kstLabel = if (isEn) "| Korea(KST):" else "| 한국 시간(KST):"
                "${formatUtcIso(instant)} $kstLabel ${formatKstDisplay(instant)}"
            }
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
        MacroTimezone.UTC -> "${formatUtcIso(instant)} | KST ${formatKstDisplay(instant)}"
    }

    data class ContextInsertionResult(
        val updatedText: String,
        val nextCaretOffset: Int
    )

    /**
     * Context-aware JSON insertion for both Range Presets (`{ "$gte": #yesterday, "$lt": #today }`)
     * and Single-Point Macros (`#today` or `{ "$gte": #today }`), replacing `#...` before the caret
     * plus any trailing alphanumeric residue after the caret:
     * - Case A (after `:`): `{ "$gte": #yesterday, "$lt": #today }`
     * - Case B (inside `{ ... }` operator object): `"$gte": #yesterday, "$lt": #today` (auto-adds `, ` if needed; never duplicates `}`)
     * - Case C (empty or only `{`): `{ "<defaultDateField>": { "$gte": #yesterday, "$lt": #today } }`
     */
    fun buildContextAwareRangeInsertion(
        text: String,
        caretOffset: Int,
        startMacro: String,
        endMacro: String,
        defaultDateField: String = "created_at"
    ): ContextInsertionResult {
        val pairs = """"${'$'}gte": $startMacro, "${'$'}lt": $endMacro"""
        return insertPairsContextAware(text, caretOffset, pairs, defaultDateField)
    }

    fun buildContextAwareSingleInsertion(
        text: String,
        caretOffset: Int,
        operator: String?,
        macroToken: String,
        defaultDateField: String = "created_at"
    ): ContextInsertionResult {
        if (operator.isNullOrBlank()) {
            val safeCaret = caretOffset.coerceIn(0, text.length)
            val (start, end) = findMacroReplaceRange(text, safeCaret)
            val updated = text.substring(0, start) + macroToken + text.substring(end)
            return ContextInsertionResult(updated, start + macroToken.length)
        }
        val pair = """"$operator": $macroToken"""
        return insertPairsContextAware(text, caretOffset, pair, defaultDateField)
    }

    private fun insertPairsContextAware(
        text: String,
        caretOffset: Int,
        operatorPairs: String,
        defaultDateField: String
    ): ContextInsertionResult {
        val safeCaret = caretOffset.coerceIn(0, text.length)
        val (replaceStart, replaceEnd) = findMacroReplaceRange(text, safeCaret)
        val before = text.substring(0, replaceStart)
        val after = text.substring(replaceEnd)
        val beforeTrimmed = before.trimEnd()
        val afterTrimmed = after.trimStart()

        // Case C: empty or just `{`
        if (beforeTrimmed.isEmpty() || (beforeTrimmed == "{" && (afterTrimmed.isEmpty() || afterTrimmed == "}"))) {
            val snippet = """{ "$defaultDateField": { $operatorPairs } }"""
            return ContextInsertionResult(snippet, snippet.length - 4)
        }

        // Case A: directly after `:` (e.g. `{ "created_at": #`)
        if (beforeTrimmed.endsWith(":")) {
            val insert = "{ $operatorPairs }"
            val updated = before + insert + after
            return ContextInsertionResult(updated, before.length + insert.length)
        }

        // Case B: already inside `{ ... }` (e.g. `{ "created_at": { #` or `{ "created_at": { "$ne": null, #`)
        val needsLeadingComma = beforeTrimmed.isNotEmpty() &&
            !beforeTrimmed.endsWith("{") &&
            !beforeTrimmed.endsWith(",")
        val prefix = if (needsLeadingComma) ", " else ""
        val hasClosingBrace = afterTrimmed.startsWith("}")
        val suffix = if (hasClosingBrace) "" else " }"
        val insert = prefix + operatorPairs + suffix
        val updated = before + insert + after
        return ContextInsertionResult(updated, before.length + insert.length)
    }

    private fun findMacroReplaceRange(text: String, caretOffset: Int): Pair<Int, Int> {
        var start = caretOffset
        while (start > 0) {
            val ch = text[start - 1]
            if (ch == '#') {
                start--
                break
            }
            if (!(ch.isLetterOrDigit() || ch == '+' || ch == '-' || isHangulChar(ch))) {
                start = caretOffset
                break
            }
            start--
        }
        if (start == caretOffset && caretOffset > 0 && text[caretOffset - 1] == '#') {
            start = caretOffset - 1
        }
        var end = caretOffset
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] == '+' || text[end] == '-')) {
            end++
        }
        return start to end
    }

    private fun isHangulChar(ch: Char): Boolean = ch in '\uAC00'..'\uD7A3' || ch in '\u3131'..'\u318E'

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
