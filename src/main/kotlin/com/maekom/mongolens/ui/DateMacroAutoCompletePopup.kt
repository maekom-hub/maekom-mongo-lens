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

/**
 * Non-focusable (`isFocusable = false`) compact inline popup with two clearly separated sections:
 * 1. `📅 원클릭 기간 범위` (`DateMacroResolver.RANGE_PRESETS`)
 * 2. `🕒 단일 시점 매크로` (`DateMacroResolver.PRESET_MACROS`) with `[ >= | <= | > | < ]` operator chips
 *    (operator chips apply ONLY to single-point macros, never to range presets).
 */
class DateMacroAutoCompletePopup(
    private val onSelectRange: (DateMacroResolver.RangePreset) -> Unit,
    private val onSelectSingle: (operator: String?, token: String) -> Unit
) {
    private var popup: JBPopup? = null
    private var selectedOperator: String? = "\$gte"

    private val rangeListModel = DefaultListModel<DateMacroResolver.RangePreset>()
    private val rangeList = JBList(rangeListModel).apply {
        isFocusable = false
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
            margin = JBUI.insets(2, 8)
            font = font.deriveFont(Font.BOLD, (font.size2D - 1.0f).coerceAtLeast(10.5f))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener {
                MongoLensSettings.getInstance().macroTimezoneMode = tz.code
                refreshVisualState()
            }
        }

    private fun createOperatorChip(label: String, mongoOp: String): JButton =
        JButton(label).apply {
            isFocusable = false
            margin = JBUI.insets(1, 6)
            font = font.deriveFont(Font.BOLD, (font.size2D - 1.5f).coerceAtLeast(10f))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addActionListener {
                selectedOperator = if (selectedOperator == mongoOp) null else mongoOp
                refreshOperatorChips()
            }
        }.also { opButtons[mongoOp] = it }

    private val rangeSectionPanel = JPanel(BorderLayout(0, 2)).apply {
        isOpaque = false
        isFocusable = false
        val secHeader = JBLabel("📅 원클릭 기간 범위").apply {
            isFocusable = false
            font = font.deriveFont(Font.BOLD, (font.size2D - 0.5f).coerceAtLeast(10.5f))
            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            border = JBUI.Borders.empty(2, 4, 2, 4)
        }
        add(secHeader, BorderLayout.NORTH)
        add(rangeList, BorderLayout.CENTER)
    }

    private val singleSectionPanel = JPanel(BorderLayout(0, 2)).apply {
        isOpaque = false
        isFocusable = false
        val secHeader = JPanel(BorderLayout(6, 0)).apply {
            isOpaque = false
            isFocusable = false
            border = JBUI.Borders.empty(4, 4, 2, 4)
            val lbl = JBLabel("🕒 단일 시점 매크로").apply {
                isFocusable = false
                font = font.deriveFont(Font.BOLD, (font.size2D - 0.5f).coerceAtLeast(10.5f))
                foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            }
            val opBar = JPanel(FlowLayout(FlowLayout.RIGHT, 2, 0)).apply {
                isOpaque = false
                isFocusable = false
                add(createOperatorChip(">=", "\$gte"))
                add(createOperatorChip("<=", "\$lte"))
                add(createOperatorChip(">", "\$gt"))
                add(createOperatorChip("<", "\$lt"))
            }
            add(lbl, BorderLayout.WEST)
            add(opBar, BorderLayout.EAST)
        }
        add(secHeader, BorderLayout.NORTH)
        add(singleList, BorderLayout.CENTER)
    }

    private val contentPanel = JPanel(BorderLayout(0, 4)).apply {
        isFocusable = false
        border = JBUI.Borders.empty(6)
        val header = JPanel(BorderLayout(8, 0)).apply {
            isOpaque = false
            isFocusable = false
            val titleLbl = JBLabel(
                I18n.t("macro.popup.title"),
                DateMacroUiHelper.createClockIcon(hovered = true),
                JBLabel.LEFT
            ).apply {
                isFocusable = false
                font = font.deriveFont(Font.BOLD, (font.size2D - 0.5f).coerceAtLeast(11f))
            }
            val toggles = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                isFocusable = false
                add(kstToggleBtn)
                add(utcToggleBtn)
            }
            add(titleLbl, BorderLayout.WEST)
            add(toggles, BorderLayout.EAST)
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, JBColor.border()),
                JBUI.Borders.emptyBottom(4)
            )
        }
        val sectionsStack = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            isOpaque = false
            isFocusable = false
            add(rangeSectionPanel)
            add(singleSectionPanel)
        }
        val scroll = JBScrollPane(sectionsStack).apply {
            isFocusable = false
            border = JBUI.Borders.empty()
            preferredSize = Dimension(JBUI.scale(430), JBUI.scale(310))
        }
        add(header, BorderLayout.NORTH)
        add(scroll, BorderLayout.CENTER)
    }

    private class RangePresetCellRenderer : ListCellRenderer<DateMacroResolver.RangePreset> {
        private val rowPanel = JPanel(BorderLayout(10, 0)).apply {
            border = JBUI.Borders.empty(3, 6)
        }
        private val titleLabel = JBLabel().apply {
            font = font.deriveFont(Font.BOLD)
        }
        private val rangeLabel = JBLabel().apply {
            font = font.deriveFont((font.size2D - 0.5f).coerceAtLeast(10.5f))
        }

        init {
            rowPanel.add(titleLabel, BorderLayout.WEST)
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
            titleLabel.text = value.labelKo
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

    private class SingleMacroCellRenderer : ListCellRenderer<DateMacroResolver.MacroPreset> {
        private val rowPanel = JPanel(BorderLayout(10, 0)).apply {
            border = JBUI.Borders.empty(3, 6)
        }
        private val tokenLabel = JBLabel().apply {
            font = font.deriveFont(Font.BOLD)
        }
        private val timeLabel = JBLabel().apply {
            font = font.deriveFont((font.size2D - 0.5f).coerceAtLeast(10.5f))
        }

        init {
            rowPanel.add(tokenLabel, BorderLayout.WEST)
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

            tokenLabel.text = value.token
            timeLabel.text = timeText

            if (isSelected) {
                rowPanel.background = list.selectionBackground
                tokenLabel.foreground = list.selectionForeground
                timeLabel.foreground = list.selectionForeground
            } else {
                rowPanel.background = list.background
                tokenLabel.foreground = UiHelpers.COLOR_BLUE_FG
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
        val matchedSingles = if (cleanQuery.isEmpty()) {
            DateMacroResolver.PRESET_MACROS
        } else {
            DateMacroResolver.PRESET_MACROS.filter {
                it.token.lowercase().contains(cleanQuery) ||
                    it.labelKo.lowercase().contains(cleanQuery) ||
                    it.labelEn.lowercase().contains(cleanQuery)
            }
        }

        if (matchedRanges.isEmpty() && matchedSingles.isEmpty()) {
            dismiss()
            return
        }

        rangeListModel.clear()
        matchedRanges.forEach { rangeListModel.addElement(it) }
        rangeSectionPanel.isVisible = matchedRanges.isNotEmpty()

        singleListModel.clear()
        matchedSingles.forEach { singleListModel.addElement(it) }
        singleSectionPanel.isVisible = matchedSingles.isNotEmpty()

        refreshVisualState()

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

    private fun styleToggleButton(btn: JButton, selected: Boolean) {
        if (selected) {
            btn.background = UiHelpers.COLOR_BLUE_BG
            btn.foreground = UiHelpers.COLOR_BLUE_FG
            btn.isOpaque = true
        } else {
            btn.background = JBUI.CurrentTheme.Popup.BACKGROUND
            btn.foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            btn.isOpaque = false
        }
    }
}
