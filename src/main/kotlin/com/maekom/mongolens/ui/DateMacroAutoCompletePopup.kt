package com.maekom.mongolens.ui

import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.maekom.mongolens.config.MongoLensSettings
import com.maekom.mongolens.i18n.I18n
import com.maekom.mongolens.mongo.DateMacroResolver
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Clock
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.ScrollPaneConstants

/**
 * Non-focusable (`isFocusable = false`) compact inline popup with:
 * - Fixed minimum & preferred width `680px` (`JBUI.scale(680)`) + `JBUI.Borders.empty(10, 16)` padding
 *   so UTC+KST timestamps and operator buttons (`이후 (>=)` ~ `미만 (<)` / `After (>=)` ~ `Less (<)`) NEVER clip.
 * - Full runtime KO/EN I18n via `I18n` (`MongoLensI18n`) across title, section headers, operator toggles,
 *   5 range presets, and 11 single-point macros with bilingual keyword filtering.
 * - Tight dynamic row sizing + `popup.pack(true, true)` eliminating empty whitespace between sections.
 * - Unified Darcula / New UI Dark & Light theme toggle highlight styling.
 */
class DateMacroAutoCompletePopup(
    private val onSelectRange: (DateMacroResolver.RangePreset) -> Unit,
    private val onSelectSingle: (operator: String?, token: String) -> Unit
) {
    companion object {
        val POPUP_WIDTH_PX: Int get() = JBUI.scale(680)
        private val ROW_HEIGHT_PX: Int get() = JBUI.scale(26)
        private val MAX_SCROLL_HEIGHT_PX: Int get() = JBUI.scale(430)
    }

    private var popup: JBPopup? = null
    private var selectedOperator: String? = "\$gte"

    private val titleLabel = JBLabel(
        I18n.t("macro.popup.title"),
        DateMacroUiHelper.createClockIcon(hovered = true),
        JBLabel.LEFT
    ).apply {
        isFocusable = false
        font = font.deriveFont(Font.BOLD, (font.size2D + 0.5f).coerceAtLeast(12f))
    }

    private val rangeSectionHeaderLabel = JBLabel(I18n.t("macro.popup.rangeSection")).apply {
        isFocusable = false
        font = font.deriveFont(Font.BOLD, (font.size2D - 0.5f).coerceAtLeast(11f))
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
        border = JBUI.Borders.empty(2, 2, 4, 2)
    }

    private val singleSectionHeaderLabel = JBLabel(I18n.t("macro.popup.singleSection")).apply {
        isFocusable = false
        font = font.deriveFont(Font.BOLD, (font.size2D - 0.5f).coerceAtLeast(11f))
        foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
    }

    private val rangeListModel = DefaultListModel<DateMacroResolver.RangePreset>()
    private val rangeList = JBList(rangeListModel).apply {
        isFocusable = false
        fixedCellHeight = ROW_HEIGHT_PX
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = RangePresetCellRenderer()
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val idx = locationToIndex(e.point)
                if (idx >= 0) {
                    val chosen = rangeListModel.getElementAt(idx)
                    dismiss()
                    onSelectRange(chosen)
                }
            }
        })
    }

    private val singleListModel = DefaultListModel<DateMacroResolver.MacroPreset>()
    private val singleList = JBList(singleListModel).apply {
        isFocusable = false
        fixedCellHeight = ROW_HEIGHT_PX
        selectionMode = ListSelectionModel.SINGLE_SELECTION
        cellRenderer = SingleMacroCellRenderer()
        addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val idx = locationToIndex(e.point)
                if (idx >= 0) {
                    val chosen = singleListModel.getElementAt(idx)
                    dismiss()
                    onSelectSingle(selectedOperator, chosen.token)
                }
            }
        })
    }

    private val kstToggleBtn = createTzToggleButton("KST (UTC+9)", DateMacroResolver.MacroTimezone.KST)
    private val utcToggleBtn = createTzToggleButton("UTC (UTC+0)", DateMacroResolver.MacroTimezone.UTC)

    private val opButtons = linkedMapOf<String, JButton>()

    private fun createTzToggleButton(label: String, tz: DateMacroResolver.MacroTimezone): JButton =
        JButton(label).apply {
            isFocusable = false
            isFocusPainted = false
            font = font.deriveFont(Font.BOLD, (font.size2D - 1.0f).coerceAtLeast(10.5f))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener {
                MongoLensSettings.getInstance().macroTimezoneMode = tz.code
                refreshVisualState()
            }
        }

    private fun createOperatorChip(mongoOp: String): JButton =
        JButton(DateMacroResolver.operatorLabel(mongoOp)).apply {
            isFocusable = false
            isFocusPainted = false
            font = font.deriveFont(Font.BOLD, (font.size2D - 1.0f).coerceAtLeast(10.5f))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener {
                selectedOperator = if (selectedOperator == mongoOp) null else mongoOp
                refreshOperatorChips()
            }
        }.also { opButtons[mongoOp] = it }

    private val rangeSectionPanel = JPanel(BorderLayout(0, 0)).apply {
        isOpaque = false
        isFocusable = false
        alignmentX = Component.LEFT_ALIGNMENT
        border = JBUI.Borders.emptyBottom(6)
        add(rangeSectionHeaderLabel, BorderLayout.NORTH)
        add(rangeList, BorderLayout.CENTER)
    }

    private val singleSectionPanel = JPanel(BorderLayout(0, 2)).apply {
        isOpaque = false
        isFocusable = false
        alignmentX = Component.LEFT_ALIGNMENT
        val secHeader = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            isFocusable = false
            border = JBUI.Borders.empty(4, 2, 4, 2)
            val opBar = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                isFocusable = false
                add(createOperatorChip("\$gte"))
                add(createOperatorChip("\$lte"))
                add(createOperatorChip("\$gt"))
                add(createOperatorChip("\$lt"))
            }
            add(singleSectionHeaderLabel, BorderLayout.WEST)
            add(opBar, BorderLayout.EAST)
        }
        add(secHeader, BorderLayout.NORTH)
        add(singleList, BorderLayout.CENTER)
    }

    private val sectionsStack = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
        isFocusable = false
        add(rangeSectionPanel)
        add(singleSectionPanel)
    }

    private val scrollPane = JBScrollPane(
        sectionsStack,
        ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED,
        ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
    ).apply {
        isFocusable = false
        border = JBUI.Borders.empty()
        viewport.isOpaque = false
        isOpaque = false
    }

    private val contentPanel = JPanel(BorderLayout(0, 6)).apply {
        isFocusable = false
        border = JBUI.Borders.empty(10, 16)
        val header = JPanel(BorderLayout(10, 0)).apply {
            isOpaque = false
            isFocusable = false
            val toggles = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                isOpaque = false
                isFocusable = false
                add(kstToggleBtn)
                add(utcToggleBtn)
            }
            add(titleLabel, BorderLayout.WEST)
            add(toggles, BorderLayout.EAST)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.emptyBottom(6)
            )
        }
        add(header, BorderLayout.NORTH)
        add(scrollPane, BorderLayout.CENTER)
    }

    /**
     * EAST-priority renderer: right-side range tokens sit in `BorderLayout.EAST` so they never truncate,
     * while the localized preset label fills `BorderLayout.CENTER`.
     */
    private class RangePresetCellRenderer : ListCellRenderer<DateMacroResolver.RangePreset> {
        private val rowPanel = JPanel(BorderLayout(12, 0)).apply {
            border = JBUI.Borders.empty(3, 8)
        }
        private val titleLabel = JBLabel().apply {
            font = font.deriveFont(Font.BOLD)
        }
        private val rangeLabel = JBLabel().apply {
            font = font.deriveFont((font.size2D - 0.5f).coerceAtLeast(10.5f))
        }

        init {
            rowPanel.add(titleLabel, BorderLayout.CENTER)
            rowPanel.add(rangeLabel, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(
            list: JList<out DateMacroResolver.RangePreset>,
            value: DateMacroResolver.RangePreset?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            if (value == null) return rowPanel
            titleLabel.text = value.displayLabel()
            rangeLabel.text = "${value.startMacro} ~ ${value.endMacro}"
            if (isSelected) {
                rowPanel.background = list.selectionBackground
                titleLabel.foreground = list.selectionForeground
                rangeLabel.foreground = list.selectionForeground
            } else {
                rowPanel.background = list.background
                titleLabel.foreground = UiHelpers.COLOR_GREEN_FG
                rangeLabel.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            }
            return rowPanel
        }
    }

    /**
     * EAST-priority renderer: full UTC + KST timestamp sits in `BorderLayout.EAST` (guaranteed zero clipping),
     * while localized single-point description (`오늘 자정 (#today)` / `Today 00:00 (#today)`) fills `CENTER`.
     */
    private class SingleMacroCellRenderer : ListCellRenderer<DateMacroResolver.MacroPreset> {
        private val rowPanel = JPanel(BorderLayout(12, 0)).apply {
            border = JBUI.Borders.empty(3, 8)
        }
        private val labelField = JBLabel().apply {
            font = font.deriveFont(Font.BOLD)
        }
        private val timeLabel = JBLabel().apply {
            font = font.deriveFont((font.size2D - 0.5f).coerceAtLeast(10.5f))
        }

        init {
            rowPanel.add(labelField, BorderLayout.CENTER)
            rowPanel.add(timeLabel, BorderLayout.EAST)
        }

        override fun getListCellRendererComponent(
            list: JList<out DateMacroResolver.MacroPreset>,
            value: DateMacroResolver.MacroPreset?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean
        ): Component {
            if (value == null) return rowPanel
            val tz = DateMacroResolver.currentTimezone()
            val instant = DateMacroResolver.resolveInstant(value.token, tz, Clock.systemUTC())
            val timeText = if (instant != null) DateMacroResolver.formatPopupTimestamp(instant, tz) else ""

            labelField.text = value.displayLabel()
            timeLabel.text = timeText

            if (isSelected) {
                rowPanel.background = list.selectionBackground
                labelField.foreground = list.selectionForeground
                timeLabel.foreground = list.selectionForeground
            } else {
                rowPanel.background = list.background
                labelField.foreground = UiHelpers.COLOR_BLUE_FG
                timeLabel.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            }
            return rowPanel
        }
    }

    fun isShowing(): Boolean = popup?.let { !it.isDisposed && it.isVisible } ?: false

    fun dismiss() {
        popup?.takeIf { !it.isDisposed }?.cancel()
        popup = null
    }

    fun showOrUpdate(anchor: JComponent, point: Point? = null, filterPrefix: String = "#") {
        val cleanQuery = filterPrefix.trim().removePrefix("#").lowercase()
        val matchedRanges = DateMacroResolver.RANGE_PRESETS.filter { it.matchesFilter(cleanQuery) }
        val matchedSingles = DateMacroResolver.PRESET_MACROS.filter { it.matchesFilter(cleanQuery) }

        if (matchedRanges.isEmpty() && matchedSingles.isEmpty()) {
            dismiss()
            return
        }

        rangeListModel.clear()
        matchedRanges.forEach { rangeListModel.addElement(it) }
        rangeList.visibleRowCount = matchedRanges.size.coerceAtLeast(1)
        rangeSectionPanel.isVisible = matchedRanges.isNotEmpty()

        singleListModel.clear()
        matchedSingles.forEach { singleListModel.addElement(it) }
        singleList.visibleRowCount = matchedSingles.size.coerceAtLeast(1)
        singleSectionPanel.isVisible = matchedSingles.isNotEmpty()

        refreshI18nTexts()
        refreshVisualState()
        updateTightPopupDimensions(matchedRanges.size, matchedSingles.size)

        val existing = popup
        if (existing != null && !existing.isDisposed && existing.isVisible) {
            existing.pack(true, true)
            return
        }

        if (!anchor.isShowing) return

        val created = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(contentPanel, null)
            .setRequestFocus(false)
            .setFocusable(false)
            .setCancelOnClickOutside(true)
            .setCancelKeyEnabled(true)
            .setMovable(false)
            .setResizable(false)
            .createPopup()

        created.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                if (popup === created) popup = null
            }
        })

        popup = created
        val showPoint = point ?: Point(0, anchor.height + JBUI.scale(2))
        created.show(RelativePoint(anchor, showPoint))
        created.pack(true, true)
    }

    private fun refreshI18nTexts() {
        titleLabel.text = I18n.t("macro.popup.title")
        rangeSectionHeaderLabel.text = I18n.t("macro.popup.rangeSection")
        singleSectionHeaderLabel.text = I18n.t("macro.popup.singleSection")
        for ((op, btn) in opButtons) {
            btn.text = DateMacroResolver.operatorLabel(op)
        }
    }

    private fun updateTightPopupDimensions(rangeCount: Int, singleCount: Int) {
        val innerWidth = POPUP_WIDTH_PX - JBUI.scale(32)
        val rangeListHeight = if (rangeCount > 0) rangeCount * ROW_HEIGHT_PX else 0
        val singleListHeight = if (singleCount > 0) singleCount * ROW_HEIGHT_PX else 0

        if (rangeCount > 0) {
            rangeList.preferredSize = Dimension(innerWidth, rangeListHeight)
            rangeList.maximumSize = Dimension(Int.MAX_VALUE, rangeListHeight)
            rangeSectionPanel.preferredSize = Dimension(innerWidth, rangeListHeight + JBUI.scale(28))
            rangeSectionPanel.maximumSize = Dimension(Int.MAX_VALUE, rangeListHeight + JBUI.scale(28))
        }
        if (singleCount > 0) {
            singleList.preferredSize = Dimension(innerWidth, singleListHeight)
            singleList.maximumSize = Dimension(Int.MAX_VALUE, singleListHeight)
            singleSectionPanel.preferredSize = Dimension(innerWidth, singleListHeight + JBUI.scale(34))
            singleSectionPanel.maximumSize = Dimension(Int.MAX_VALUE, singleListHeight + JBUI.scale(34))
        }

        val totalSectionsHeight =
            (if (rangeCount > 0) rangeListHeight + JBUI.scale(28) else 0) +
                (if (singleCount > 0) singleListHeight + JBUI.scale(34) else 0) +
                JBUI.scale(4)
        val scrollHeight = totalSectionsHeight.coerceIn(JBUI.scale(60), MAX_SCROLL_HEIGHT_PX)

        scrollPane.preferredSize = Dimension(innerWidth, scrollHeight)
        scrollPane.minimumSize = Dimension(innerWidth, scrollHeight)
        contentPanel.minimumSize = Dimension(POPUP_WIDTH_PX, scrollHeight + JBUI.scale(62))
        contentPanel.preferredSize = Dimension(POPUP_WIDTH_PX, scrollHeight + JBUI.scale(62))
        contentPanel.revalidate()
        contentPanel.repaint()
    }

    private fun refreshVisualState() {
        val active = DateMacroResolver.currentTimezone()
        styleToggleButton(kstToggleBtn, active == DateMacroResolver.MacroTimezone.KST)
        styleToggleButton(utcToggleBtn, active == DateMacroResolver.MacroTimezone.UTC)
        refreshOperatorChips()
        rangeList.repaint()
        singleList.repaint()
    }

    private fun refreshOperatorChips() {
        for ((op, btn) in opButtons) {
            styleToggleButton(btn, selectedOperator == op)
        }
    }

    /**
     * Unified theme-aware toggle highlight for both Dark (Darcula / New UI Dark) and Light themes.
     */
    private fun styleToggleButton(btn: JButton, selected: Boolean) {
        if (selected) {
            btn.isOpaque = true
            btn.isContentAreaFilled = true
            btn.background = UiHelpers.COLOR_BLUE_BG
            btn.foreground = UiHelpers.COLOR_BLUE_FG
            btn.border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBUI.CurrentTheme.Focus.focusColor(), 1, true),
                JBUI.Borders.empty(2, 8)
            )
        } else {
            btn.isOpaque = false
            btn.isContentAreaFilled = false
            btn.background = JBUI.CurrentTheme.Popup.BACKGROUND
            btn.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            btn.border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(2, 8)
            )
        }
    }
}
