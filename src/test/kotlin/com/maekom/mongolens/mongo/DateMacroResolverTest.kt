package com.maekom.mongolens.mongo

import com.maekom.mongolens.config.MongoLensSettings
import org.bson.BsonDateTime
import org.bson.BsonString
import org.bson.Document
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Date

/**
 * Exhaustive JUnit 5 verification suite for v0.3.3 Relative Date Macros & Timezone Engine:
 * 1. Fixed Clock KST/UTC day/week/month boundary resolution (including cross-midnight KST vs UTC date split)
 * 2. Relative offset macros (#last15m, #last1hour, #last7days, #last30days) & arithmetic (#today-9h, #today+1d, #now-30m)
 * 3. Live 1-line preview formatting (KST -> DB UTC, UTC with KST alongside, null when no macro)
 * 4. Pre-Parse JSON replacement for unquoted `{ "created_at": { "$gte": #today } }` & quoted `"#today"` without JsonParseException
 * 5. Schema-aware Date vs String output (`Date` / `{ "$date": ... }` vs KST `+09:00` / UTC `Z`) + CompassPipelineSerializer & Settings
 */
class DateMacroResolverTest {

    // 2026-12-01T01:30:00Z == 2026-12-01 10:30:00 KST (Tuesday)
    private val fixedInstant: Instant = Instant.parse("2026-12-01T01:30:00Z")
    private val fixedClock: Clock = Clock.fixed(fixedInstant, ZoneOffset.UTC)

    @Test
    fun `1 - resolves KST and UTC day, week, and month boundaries accurately using fixed clock`() {
        // #now is identical UTC instant regardless of timezone
        assertEquals(fixedInstant, DateMacroResolver.resolveInstant("#now", DateMacroResolver.MacroTimezone.KST, fixedClock))
        assertEquals(fixedInstant, DateMacroResolver.resolveInstant("#NOW", DateMacroResolver.MacroTimezone.UTC, fixedClock))

        // #today: 2026-12-01 00:00:00 KST == 2026-11-30T15:00:00Z vs 2026-12-01 00:00:00 UTC
        assertEquals(
            Instant.parse("2026-11-30T15:00:00Z"),
            DateMacroResolver.resolveInstant("#today", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T00:00:00Z"),
            DateMacroResolver.resolveInstant("#today", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )

        // #yesterday
        assertEquals(
            Instant.parse("2026-11-29T15:00:00Z"),
            DateMacroResolver.resolveInstant("#yesterday", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-30T00:00:00Z"),
            DateMacroResolver.resolveInstant("#yesterday", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )

        // #thisweek: 2026-12-01 is Tuesday -> Monday is 2026-11-30 00:00:00
        assertEquals(
            Instant.parse("2026-11-29T15:00:00Z"),
            DateMacroResolver.resolveInstant("#thisweek", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-30T00:00:00Z"),
            DateMacroResolver.resolveInstant("#thisweek", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )

        // #thismonth: 2026-12-01 00:00:00
        assertEquals(
            Instant.parse("2026-11-30T15:00:00Z"),
            DateMacroResolver.resolveInstant("#thismonth", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T00:00:00Z"),
            DateMacroResolver.resolveInstant("#thismonth", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )

        // Cross-midnight KST/UTC split: 2026-11-30T16:00:00Z == 2026-12-01 01:00:00 KST (Dec 1 in KST, Nov 30 in UTC)
        val crossMidnightClock = Clock.fixed(Instant.parse("2026-11-30T16:00:00Z"), ZoneOffset.UTC)
        assertEquals(
            Instant.parse("2026-11-30T15:00:00Z"),
            DateMacroResolver.resolveInstant("#today", DateMacroResolver.MacroTimezone.KST, crossMidnightClock)
        )
        assertEquals(
            Instant.parse("2026-11-30T00:00:00Z"),
            DateMacroResolver.resolveInstant("#today", DateMacroResolver.MacroTimezone.UTC, crossMidnightClock)
        )
        assertEquals(
            Instant.parse("2026-11-01T00:00:00Z"),
            DateMacroResolver.resolveInstant("#thismonth", DateMacroResolver.MacroTimezone.UTC, crossMidnightClock)
        )
    }

    @Test
    fun `2 - resolves relative offset tokens and time arithmetic expressions case-insensitively`() {
        assertEquals(
            Instant.parse("2026-12-01T01:15:00Z"),
            DateMacroResolver.resolveInstant("#last15m", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T00:30:00Z"),
            DateMacroResolver.resolveInstant("#last1hour", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T00:30:00Z"),
            DateMacroResolver.resolveInstant("#LAST1H", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-30T01:30:00Z"),
            DateMacroResolver.resolveInstant("#last24h", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-24T01:30:00Z"),
            DateMacroResolver.resolveInstant("#last7days", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-01T01:30:00Z"),
            DateMacroResolver.resolveInstant("#last30d", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )

        // Arithmetic modifiers: #today-9h, #today+1d, #now-30m
        assertEquals(
            Instant.parse("2026-11-30T06:00:00Z"),
            DateMacroResolver.resolveInstant("#today-9h", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-11-30T15:00:00Z"),
            DateMacroResolver.resolveInstant("#today-9h", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T15:00:00Z"),
            DateMacroResolver.resolveInstant("#today+1d", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T01:00:00Z"),
            DateMacroResolver.resolveInstant("#now-30m", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
    }

    @Test
    fun `3 - formats KST preview and UTC preview with KST alongside, and hides when no macro present`() {
        val kstPreview = DateMacroResolver.buildPreviewInfo(
            """{ "created_at": { "${'$'}gte": #today } }""",
            DateMacroResolver.MacroTimezone.KST,
            fixedClock
        )
        assertNotNull(kstPreview)
        assertEquals(
            "🕒 [KST 기준 ⇄] 2026-12-01 00:00:00 → DB 쿼리(UTC): 2026-11-30T15:00:00.000Z",
            kstPreview!!.fullText
        )

        val utcPreview = DateMacroResolver.buildPreviewInfo(
            """{ "created_at": { "${'$'}gte": #today } }""",
            DateMacroResolver.MacroTimezone.UTC,
            fixedClock
        )
        assertNotNull(utcPreview)
        assertEquals(
            "🕒 [UTC 기준 ⇄] 2026-12-01T00:00:00.000Z | 한국 시간(KST): 2026-12-01 09:00:00",
            utcPreview!!.fullText
        )

        // Popup row timestamp in UTC mode MUST display KST alongside UTC
        val popupUtc = DateMacroResolver.formatPopupTimestamp(
            Instant.parse("2026-12-01T00:00:00Z"),
            DateMacroResolver.MacroTimezone.UTC
        )
        assertTrue(popupUtc.contains("2026-12-01T00:00:00.000Z"))
        assertTrue(popupUtc.contains("2026-12-01 09:00:00"))

        // Plain filter without macros MUST return null so the 22px preview bar stays hidden
        assertNull(
            DateMacroResolver.buildPreviewInfo("""{ "status": "ACTIVE" }""", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
    }

    @Test
    fun `4 - pre-parse JSON replacement handles unquoted and quoted macros without JsonParseException`() {
        // Unquoted macro in JSON filter -> valid Extended JSON { "$date": "..." } parseable by Document.parse!
        val unquotedRaw = """{ "created_at": { "${'$'}gte": #today } }"""
        val replacedUnquoted = DateMacroResolver.replaceDateMacrosInJson(
            unquotedRaw,
            DateMacroResolver.MacroTimezone.KST,
            fixedClock
        )
        val parsedDoc = Document.parse(replacedUnquoted)
        val gteVal = parsedDoc.get("created_at", Document::class.java)["\$gte"]
        assertEquals(Date.from(Instant.parse("2026-11-30T15:00:00Z")), gteVal)

        // Quoted standalone macro -> also resolves to Date by default
        val quotedRaw = """{ "created_at": { "${'$'}gte": "#today" } }"""
        val replacedQuoted = DateMacroResolver.replaceDateMacrosInJson(
            quotedRaw,
            DateMacroResolver.MacroTimezone.UTC,
            fixedClock
        )
        val parsedQuoted = Document.parse(replacedQuoted)
        assertEquals(
            Date.from(Instant.parse("2026-12-01T00:00:00Z")),
            parsedQuoted.get("created_at", Document::class.java)["\$gte"]
        )

        // Non-macro sentence containing '#today' inside quotes MUST stay untouched
        val sentenceRaw = """{ "memo": "meeting #today at 3pm" }"""
        val replacedSentence = DateMacroResolver.replaceDateMacrosInJson(
            sentenceRaw,
            DateMacroResolver.MacroTimezone.KST,
            fixedClock
        )
        assertEquals("meeting #today at 3pm", Document.parse(replacedSentence).getString("memo"))

        // MongoShellNormalizer.parseBsonDocument also parses unquoted #today cleanly with zero exception
        val prevMode = MongoLensSettings.getInstance().macroTimezoneMode
        try {
            MongoLensSettings.getInstance().macroTimezoneMode = "KST"
            val bson = MongoShellNormalizer.parseBsonDocument("""{ created_at: { ${'$'}gte: #today } }""")
            assertTrue(bson.getDocument("created_at")["\$gte"] is BsonDateTime)
        } finally {
            MongoLensSettings.getInstance().macroTimezoneMode = prevMode
        }
    }

    @Test
    fun `5 - resolves Date vs String schema types, CompassPipelineSerializer, and persistent timezone settings`() {
        // Date schema -> java.util.Date / BsonDateTime
        assertEquals(
            Date.from(Instant.parse("2026-11-30T15:00:00Z")),
            DateMacroResolver.resolveForSchemaType("#today", "Date", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            BsonDateTime(Instant.parse("2026-11-30T15:00:00Z").toEpochMilli()),
            DateMacroResolver.resolveToBsonValue("#today", "Date", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )

        // String schema -> KST (+09:00) vs UTC (Z) formatted string
        assertEquals(
            "2026-12-01T00:00:00.000+09:00",
            DateMacroResolver.resolveForSchemaType("#today", "String", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            "2026-12-01T00:00:00.000Z",
            DateMacroResolver.resolveForSchemaType("#today", "String", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )
        assertEquals(
            BsonString("2026-12-01T00:00:00.000+09:00"),
            DateMacroResolver.resolveToBsonValue("#today", "String", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )

        // CompassPipelineSerializer resolves Date & String macros across top Filter, Base condition, and Target $filter
        val spec = JoinSpec(
            leftCollection = "orders",
            allLeftFields = listOf("_id", "created_at", "date_str"),
            selectedLeftFields = listOf("_id", "created_at", "date_str"),
            baseConditions = listOf(
                JoinCondition(JoinConditionTarget.LEFT, "created_at", JoinConditionOperator.GTE, "#today"),
                JoinCondition(JoinConditionTarget.LEFT, "date_str", JoinConditionOperator.GTE, "#today")
            ),
            targets = listOf(
                JoinTargetSpec(
                    targetCollection = "auth_history",
                    localField = "_id",
                    foreignField = "order_id",
                    matchStrategy = JoinMatchStrategy.LATEST_ONE,
                    allColumns = listOf("order_id", "logged_at"),
                    selectedColumns = listOf("logged_at"),
                    conditions = listOf(
                        JoinCondition(JoinConditionTarget.RIGHT, "logged_at", JoinConditionOperator.GTE, "#last7days")
                    ),
                    excludeUnmatched = true,
                    fieldTypes = mapOf("logged_at" to "Date")
                )
            ),
            limitOption = 50,
            leftFieldTypes = mapOf("created_at" to "Date", "date_str" to "String")
        )

        val jsonKst = CompassPipelineSerializer.formatCompassPipelineJson(
            joinSpec = spec,
            timezone = DateMacroResolver.MacroTimezone.KST,
            clock = fixedClock
        )
        // Original JoinSpec retains raw macro strings untouched!
        assertEquals("#today", spec.baseConditions[0].rawValue)
        assertEquals("#last7days", spec.targets[0].conditions[0].rawValue)

        // Output JSON contains zero unresolved `#` macros, Date as $date UTC, String as +09:00 KST!
        assertFalse(jsonKst.contains("#today"))
        assertFalse(jsonKst.contains("#last7days"))
        assertTrue(jsonKst.contains("\"\$date\": \"2026-11-30T15:00:00.000Z\""))
        assertTrue(jsonKst.contains("2026-12-01T00:00:00.000+09:00"))
        assertTrue(jsonKst.contains("\"\$date\": \"2026-11-24T01:30:00.000Z\""))

        // Parseable as valid JSON array for MongoDB Compass
        val stages = Document.parse("{\"p\": $jsonKst}").getList("p", Document::class.java)
        val topMatch = stages[0].get("\$match", Document::class.java)
        assertEquals(
            Date.from(Instant.parse("2026-11-30T15:00:00Z")),
            topMatch.get("created_at", Document::class.java)["\$gte"]
        )
        assertEquals(
            "2026-12-01T00:00:00.000+09:00",
            topMatch.get("date_str", Document::class.java).getString("\$gte")
        )

        // MongoLensSettings timezone persistence & normalization
        val settings = MongoLensSettings()
        assertEquals("KST", settings.macroTimezoneMode)
        assertEquals("UTC", settings.toggleMacroTimezoneMode())
        assertEquals("UTC", settings.getState().macroTimezoneMode)
        settings.loadState(MongoLensSettings.State(queryTimeoutSeconds = 40, macroTimezoneMode = "INVALID"))
        assertEquals("KST", settings.macroTimezoneMode)
    }

    @Test
    fun `6 - resolves #tomorrow and #tomorrow-9h, preserves literal #today in sentences, and handles mixed Date and String fields`() {
        // #tomorrow at KST (2026-12-02 00:00:00 KST == 2026-12-01T15:00:00Z) & UTC (2026-12-02T00:00:00Z)
        assertEquals(
            Instant.parse("2026-12-01T15:00:00Z"),
            DateMacroResolver.resolveInstant("#tomorrow", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-02T00:00:00Z"),
            DateMacroResolver.resolveInstant("#tomorrow", DateMacroResolver.MacroTimezone.UTC, fixedClock)
        )
        assertEquals(
            Instant.parse("2026-12-01T06:00:00Z"),
            DateMacroResolver.resolveInstant("#tomorrow-9h", DateMacroResolver.MacroTimezone.KST, fixedClock)
        )

        // Mixed Date (`created_at`) + String (`req_dt`) + literal sentence (`memo`) in ONE JSON document
        val mixedJson = """
            {
              "memo": "이슈 #today 확인",
              "created_at": { "${'$'}gte": #yesterday, "${'$'}lt": #today },
              "req_dt": { "${'$'}gte": #today, "${'$'}lt": #tomorrow }
            }
        """.trimIndent()

        val replaced = DateMacroResolver.replaceDateMacrosInJson(
            json = mixedJson,
            timezone = DateMacroResolver.MacroTimezone.KST,
            clock = fixedClock,
            fieldTypes = mapOf("created_at" to "Date", "req_dt" to "String")
        )
        val parsed = Document.parse(replaced)
        assertEquals("이슈 #today 확인", parsed.getString("memo"))

        val createdAt = parsed.get("created_at", Document::class.java)
        assertEquals(Date.from(Instant.parse("2026-11-29T15:00:00Z")), createdAt["\$gte"])
        assertEquals(Date.from(Instant.parse("2026-11-30T15:00:00Z")), createdAt["\$lt"])

        val reqDt = parsed.get("req_dt", Document::class.java)
        assertEquals("2026-12-01T00:00:00.000+09:00", reqDt.getString("\$gte"))
        assertEquals("2026-12-02T00:00:00.000+09:00", reqDt.getString("\$lt"))
    }

    @Test
    fun `7 - yesterday range preset parses cleanly and serializes consistently in CompassPipelineSerializer`() {
        val rawFilter = """{ "created_at": { "${'$'}gte": #yesterday, "${'$'}lt": #today } }"""
        val spec = JoinSpec(
            leftCollection = "orders",
            allLeftFields = listOf("_id", "created_at"),
            selectedLeftFields = listOf("_id", "created_at"),
            targets = listOf(
                JoinTargetSpec(
                    targetCollection = "users",
                    localField = "_id",
                    foreignField = "order_id",
                    matchStrategy = JoinMatchStrategy.UNWIND_ALL,
                    allColumns = listOf("_id", "name"),
                    selectedColumns = listOf("name"),
                    excludeUnmatched = false
                )
            ),
            limitOption = 50,
            leftFieldTypes = mapOf("created_at" to "Date")
        )

        val json1 = CompassPipelineSerializer.formatCompassPipelineJson(
            joinSpec = spec,
            filterRaw = rawFilter,
            timezone = DateMacroResolver.MacroTimezone.KST,
            clock = fixedClock
        )
        // Re-running with same snapshot clock (e.g. pagination / pipeline copy) yields 100% identical output
        val json2 = CompassPipelineSerializer.formatCompassPipelineJson(
            joinSpec = spec,
            filterRaw = rawFilter,
            timezone = DateMacroResolver.MacroTimezone.KST,
            clock = fixedClock
        )
        assertEquals(json1, json2)

        val stages = Document.parse("{\"p\": $json1}").getList("p", Document::class.java)
        val topMatch = stages[0].get("\$match", Document::class.java).get("created_at", Document::class.java)
        assertEquals(Date.from(Instant.parse("2026-11-29T15:00:00Z")), topMatch["\$gte"])
        assertEquals(Date.from(Instant.parse("2026-11-30T15:00:00Z")), topMatch["\$lt"])
    }

    @Test
    fun `8 - context-aware Case A, B, C range insertion and multi-macro 22px preview formatting`() {
        // Case A: after colon
        val caseA = """{ "user_id": "1234", "created_at": #어제"""
        val resA = DateMacroResolver.buildContextAwareRangeInsertion(caseA, caseA.length, "#yesterday", "#today")
        assertEquals("""{ "user_id": "1234", "created_at": { "${'$'}gte": #yesterday, "${'$'}lt": #today }""", resA.updatedText)

        // Case B: inside operator object with existing '}' (must add comma and NOT duplicate '}')
        val caseB = """{ "created_at": { "${'$'}ne": null, #yes }"""
        val caretB = caseB.indexOf("#yes") + 4
        val resB = DateMacroResolver.buildContextAwareRangeInsertion(caseB, caretB, "#yesterday", "#today")
        assertEquals("""{ "created_at": { "${'$'}ne": null, "${'$'}gte": #yesterday, "${'$'}lt": #today }""", resB.updatedText)

        // Case C: empty filter
        val resC = DateMacroResolver.buildContextAwareRangeInsertion("", 0, "#yesterday", "#today", defaultDateField = "created_at")
        assertEquals("""{ "created_at": { "${'$'}gte": #yesterday, "${'$'}lt": #today } }""", resC.updatedText)

        // Multi-macro 22px preview formatting (KST & UTC)
        val kstMulti = DateMacroResolver.buildPreviewInfo(resC.updatedText, DateMacroResolver.MacroTimezone.KST, fixedClock)
        assertNotNull(kstMulti)
        assertEquals(
            "🕒 [KST 기준 ⇄] 2026-11-30 00:00:00 ~ 2026-12-01 00:00:00 → DB(UTC): 2026-11-29T15:00:00.000Z ~ 2026-11-30T15:00:00.000Z",
            kstMulti!!.fullText
        )

        val utcMulti = DateMacroResolver.buildPreviewInfo(resC.updatedText, DateMacroResolver.MacroTimezone.UTC, fixedClock)
        assertNotNull(utcMulti)
        assertEquals(
            "🕒 [UTC 기준 ⇄] 2026-11-30T00:00:00.000Z ~ 2026-12-01T00:00:00.000Z | 한국(KST): 2026-11-30 09:00:00 ~ 2026-12-01 09:00:00",
            utcMulti!!.fullText
        )
    }
}
