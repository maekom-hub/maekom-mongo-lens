package com.maekom.mongolens.ui

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.event.DocumentEvent as EditorDocumentEvent
import com.intellij.openapi.editor.event.DocumentListener as EditorDocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.fields.ExtendableTextComponent
import com.intellij.ui.components.fields.ExtendableTextField
import com.intellij.util.ui.JBUI
import com.maekom.mongolens.config.MongoLensSettings
import com.maekom.mongolens.i18n.I18n
import com.maekom.mongolens.mongo.DateMacroResolver
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Component
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Point
import java.awt.RenderingHints
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.time.Clock
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.Icon
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Minimal, native IntelliJ UI components for Relative Date Macros:
 * 1. Crisp theme-aware clock icon (`createClockIcon`) for `ExtendableTextField` right-side extension & Filter input.
 * 2. Non-focusable (`isFocusable = false`) compact inline popup with `[ KST (UTC+9) | UTC (UTC+0) ]` toggle
 *    and live timestamp list (never steals focus or blocks normal typing; closes immediately on ESC).
 * 3. Ultra-slim 22px `DateMacroPreviewBar` shown ONLY when a macro is present, featuring a one-click `[KST ⇄ UTC]` pill.
 */
object DateMacroUiHelper {

    fun createClockIcon(hovered: Boolean = false): Icon = object : Icon {
        override fun getIconWidth(): Int = JBUI.scale(14)
        override fun getIconHeight(): Int = JBUI.scale(14)

        override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
            val g2 = g.create() as Graphics2D
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g2.color = if (hovered) {
                    UiHelpers.COLOR_BLUE_FG
                } else {
                    JBColor(Color(0x6E7681), Color(0x9AA0A6))
                }
                val d = JBUI.scale(11)
                val ox = x + (iconWidth - d) / 2
                val oy = y + (iconHeight - d) / 2
                g2.stroke = BasicStroke(1.3f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
                g2.drawOval(ox, oy, d, d)
                val cx = ox + d / 2
                val cy = oy + d / 2
                g2.drawLine(cx, cy, cx, oy + JBUI.scale(3))
                g2.drawLine(cx, cy, cx + JBUI.scale(3), cy + JBUI.scale(1))
            } finally {
                g2.dispose()
            }
        }
    }

    /**
     * Extracts the active `#...` prefix immediately before `caretOffset`, returning `(startOffset, prefix)` or `null`.
     */
    fun extractHashPrefixBeforeCaret(text: String, caretOffset: Int): Pair<Int, String>? {
        val safeOffset = caretOffset.coerceIn(0, text.length)
        if (safeOffset <= 0) return null
        var idx = safeOffset - 1
        while (idx >= 0) {
            val ch = text[idx]
            if (ch == '#') {
                return idx to text.substring(idx, safeOffset)
            }
            if (!(ch.isLetterOrDigit() || ch == '+' || ch == '-')) {
                return null
            }
            idx--
        }
        return null
    }

    /**
     * Ultra-slim 22px live preview bar displayed directly under Filter / Join condition inputs
     * ONLY when a date macro is detected. Clicking the `[KST 기준 ⇄]` / `[UTC 기준 ⇄]` badge toggles timezone live.
     */
    class DateMacroPreviewBar(
        parentDisposable: Disposable,
        private val onVisibilityChanged: () -> Unit = {}
    ) : JPanel(FlowLayout(FlowLayout.LEFT, JBUI.scale(5), 1)) {

        private var lastInputText: String = ""

        private val iconLabel = JBLabel(createClockIcon(hovered = true)).apply {
            isFocusable = false
        }

        private val tzBadgeLabel = JBLabel().apply {
            isOpaque = true
            isFocusable = false
            background = UiHelpers.COLOR_BLUE_BG
            foreground = UiHelpers.COLOR_BLUE_FG
            font = font.deriveFont(Font.BOLD, (font.size2D - 1.0f).coerceAtLeast(10.5f))
            border = BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(JBColor.border(), 1, true),
                JBUI.Borders.empty(1, 5)
            )
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = I18n.t("macro.preview.toggleTooltip")
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    MongoLensSettings.getInstance().toggleMacroTimezoneMode()
                }
            })
        }

        private val detailLabel = JBLabel().apply {
            isFocusable = false
            foreground = JBUI.CurrentTheme.ContextHelp.FOREGROUND
            font = font.deriveFont((font.size2D - 1.0f).coerceAtLeast(10.5f))
        }

        init {
            isOpaque = false
            isFocusable = false
            border = JBUI.Borders.empty(1, 2, 0, 2)
            preferredSize = Dimension(0, JBUI.scale(22))
            minimumSize = Dimension(0, JBUI.scale(22))
            maximumSize = Dimension(Int.MAX_VALUE, JBUI.scale(22))
            isVisible = false

            add(iconLabel)
            add(tzBadgeLabel)
            add(detailLabel)

            MongoLensSettings.getInstance().addTimezoneListener(parentDisposable) {
                SwingUtilities.invokeLater { updateForText(lastInputText) }
            }
            I18n.addListener(parentDisposable) {
                SwingUtilities.invokeLater {
                    tzBadgeLabel.toolTipText = I18n.t("macro.preview.toggleTooltip")
                    updateForText(lastInputText)
                }
            }
        }

        fun updateForText(text: String) {
            lastInputText = text
            val info = DateMacroResolver.buildPreviewInfo(text)
            val wasVisible = isVisible
            if (info == null) {
                isVisible = false
                toolTipText = null
                detailLabel.toolTipText = null
            } else {
                tzBadgeLabel.text = info.badgeText
                detailLabel.text = info.detailText
                toolTipText = info.fullText
                detailLabel.toolTipText = info.fullText
                isVisible = true
            }
            revalidate()
            repaint()
            if (wasVisible != isVisible) {
                onVisibilityChanged()
            }
        }
    }

    /**
     * Compact non-focusable (`isFocusable = false`) inline popup displaying:
     * - Top segmented `[ KST (UTC+9) | UTC (UTC+0) ]` toggle
     * - Live macro list with real-time converted timestamps (UTC mode also shows KST time alongside)
     * Never steals focus from the input field; closes immediately on ESC or outside click.
     */
    class DateMacroInlinePopup(
        private val onSelectToken: (String) -> Unit
    ) {
        private var popup: JBPopup? = null
        private val listModel = DefaultListModel<DateMacroResolver.MacroPreset>()
        private val macroList = JBList(listModel).apply {
            isFocusable = false
            selectionMode = ListSelectionModel.SINGLE_SELECTION
            cellRenderer = MacroPresetCellRenderer()
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    val idx = locationToIndex(e.point)
                    if (idx >= 0) {
                        val chosen = listModel.getElementAt(idx)
                        dismiss()
                        onSelectToken(chosen.token)
                    }
                }
            })
        }

        private val kstToggleBtn = createTzToggleButton("KST (UTC+9)", DateMacroResolver.MacroTimezone.KST)
        private val utcToggleBtn = createTzToggleButton("UTC (UTC+0)", DateMacroResolver.MacroTimezone.UTC)

        private fun createTzToggleButton(label: String, tz: DateMacroResolver.MacroTimezone): JButton =
            JButton(label).apply {
                isFocusable = false
                margin = JBUI.insets(2, 8)
                font = font.deriveFont(Font.BOLD, (font.size2D - 1.0f).coerceAtLeast(10.5f))
                cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                addActionListener {
                    MongoLensSettings.getInstance().macroTimezoneMode = tz.code
                    refreshTimezoneButtonsAndList()
                }
            }

        private val contentPanel = JPanel(BorderLayout(0, 4)).apply {
            isFocusable = false
            border = JBUI.Borders.empty(6)
            val header = JPanel(BorderLayout(8, 0)).apply {
                isOpaque = false
                isFocusable = false
                val titleLbl = JBLabel(I18n.t("macro.popup.title"), createClockIcon(hovered = true), JBLabel.LEFT).apply {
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
            val scroll = JBScrollPane(macroList).apply {
                isFocusable = false
                border = JBUI.Borders.empty()
                preferredSize = Dimension(JBUI.scale(390), JBUI.scale(220))
            }
            add(header, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
        }

        private class MacroPresetCellRenderer : ListCellRenderer<DateMacroResolver.MacroPreset> {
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
            val cleanPrefix = filterPrefix.trim().lowercase()
            val matches = if (cleanPrefix.isEmpty() || cleanPrefix == "#") {
                DateMacroResolver.PRESET_MACROS
            } else {
                DateMacroResolver.PRESET_MACROS.filter {
                    it.token.lowercase().startsWith(cleanPrefix) || it.token.lowercase().contains(cleanPrefix.removePrefix("#"))
                }
            }
            if (matches.isEmpty()) {
                dismiss()
                return
            }

            listModel.clear()
            matches.forEach { listModel.addElement(it) }
            macroList.visibleRowCount = matches.size.coerceIn(1, 10)
            refreshTimezoneButtonsAndList()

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

        private fun refreshTimezoneButtonsAndList() {
            val active = DateMacroResolver.currentTimezone()
            styleToggleButton(kstToggleBtn, active == DateMacroResolver.MacroTimezone.KST)
            styleToggleButton(utcToggleBtn, active == DateMacroResolver.MacroTimezone.UTC)
            macroList.repaint()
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

    /**
     * IntelliJ native `ExtendableTextField` enhanced with:
     * - Right-side mini clock icon (`ExtendableTextComponent.Extension`)
     * - `#today, #last1hour` placeholder hint
     * - Non-focusable inline macro popup on `#` typing or clock icon click (ESC closes cleanly)
     */
    class DateMacroExtendableField(
        initialText: String = "",
        private val onTextChanged: (String) -> Unit = {},
        private val onRangePresetSelected: ((DateMacroResolver.RangePreset) -> Unit)? = null
    ) : ExtendableTextField(initialText) {

        private var suppressPopupTrigger = false
        private val macroPopup = DateMacroAutoCompletePopup(
            onSelectRange = { preset ->
                if (onRangePresetSelected != null) {
                    SwingUtilities.invokeLater { onRangePresetSelected.invoke(preset) }
                } else {
                    insertMacroAtCaret(preset.startMacro)
                }
            },
            onSelectSingle = { _, token ->
                insertMacroAtCaret(token)
            }
        )

        init {
            emptyText.text = I18n.t("join.dialog.condValueHint")

            val clockExt = ExtendableTextComponent.Extension.create(
                createClockIcon(hovered = false),
                createClockIcon(hovered = true),
                I18n.t("macro.icon.tooltip")
            ) {
                if (isEnabled) {
                    if (macroPopup.isShowing()) {
                        macroPopup.dismiss()
                    } else {
                        macroPopup.showOrUpdate(this, filterPrefix = "#")
                    }
                }
            }
            addExtension(clockExt)

            document.addDocumentListener(object : DocumentListener {
                override fun insertUpdate(e: DocumentEvent?) = handleDocChange()
                override fun removeUpdate(e: DocumentEvent?) = handleDocChange()
                override fun changedUpdate(e: DocumentEvent?) = handleDocChange()
            })

            addKeyListener(object : KeyAdapter() {
                override fun keyPressed(e: KeyEvent) {
                    if (e.keyCode == KeyEvent.VK_ESCAPE && macroPopup.isShowing()) {
                        macroPopup.dismiss()
                        e.consume()
                    }
                }
            })

            addFocusListener(object : FocusAdapter() {
                override fun focusLost(e: FocusEvent?) {
                    SwingUtilities.invokeLater {
                        if (!isFocusOwner) {
                            macroPopup.dismiss()
                        }
                    }
                }
            })
        }

        fun dismissMacroPopup() = macroPopup.dismiss()

        private fun handleDocChange() {
            val current = (text as String?).orEmpty()
            onTextChanged(current)
            if (suppressPopupTrigger || !isEnabled || !isFocusOwner) return

            SwingUtilities.invokeLater {
                if (!isFocusOwner || !isShowing) return@invokeLater
                val curText = (text as String?).orEmpty()
                val prefixPair = extractHashPrefixBeforeCaret(curText, caretPosition)
                if (prefixPair != null) {
                    macroPopup.showOrUpdate(this, filterPrefix = prefixPair.second)
                } else if (macroPopup.isShowing()) {
                    macroPopup.dismiss()
                }
            }
        }

        private fun insertMacroAtCaret(token: String) {
            SwingUtilities.invokeLater {
                suppressPopupTrigger = true
                try {
                    val cur = (text as String?).orEmpty()
                    val pos = caretPosition.coerceIn(0, cur.length)
                    val res = DateMacroResolver.buildContextAwareSingleInsertion(cur, pos, operator = null, macroToken = token)
                    text = res.updatedText
                    caretPosition = res.nextCaretOffset.coerceIn(0, res.updatedText.length)
                    requestFocusInWindow()
                } finally {
                    suppressPopupTrigger = false
                    onTextChanged((text as String?).orEmpty())
                }
            }
        }
    }

    /**
     * Attaches the minimal inline clock trigger + `#` non-focusable macro popup + 22px live preview bar
     * directly to `FindQueryPanel`'s `MongoJsonEditor` without adding any extra toolbar rows.
     */
    class FilterEditorMacroController(
        private val project: Project,
        private val filterEditor: MongoJsonEditor,
        private val previewBar: DateMacroPreviewBar,
        private val defaultDateFieldSupplier: () -> String = { "created_at" }
    ) {
        private var suppressTrigger = false

        private val macroPopup = DateMacroAutoCompletePopup(
            onSelectRange = { preset ->
                insertContextAwareIntoEditor { text, offset ->
                    DateMacroResolver.buildContextAwareRangeInsertion(
                        text = text,
                        caretOffset = offset,
                        startMacro = preset.startMacro,
                        endMacro = preset.endMacro,
                        defaultDateField = defaultDateFieldSupplier()
                    )
                }
            },
            onSelectSingle = { operator, token ->
                insertContextAwareIntoEditor { text, offset ->
                    DateMacroResolver.buildContextAwareSingleInsertion(
                        text = text,
                        caretOffset = offset,
                        operator = operator,
                        macroToken = token,
                        defaultDateField = defaultDateFieldSupplier()
                    )
                }
            }
        )

        val inlineClockButton: JButton = JButton(createClockIcon(hovered = false)).apply {
            rolloverIcon = createClockIcon(hovered = true)
            isFocusable = false
            isBorderPainted = false
            isContentAreaFilled = false
            isOpaque = false
            margin = JBUI.emptyInsets()
            preferredSize = Dimension(JBUI.scale(24), JBUI.scale(28))
            minimumSize = Dimension(JBUI.scale(24), JBUI.scale(28))
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = I18n.t("macro.icon.tooltip")
            addActionListener {
                if (filterEditor.isEnabled) {
                    if (macroPopup.isShowing()) {
                        macroPopup.dismiss()
                    } else {
                        val anchor = filterEditor
                        val pt = Point((anchor.width - DateMacroAutoCompletePopup.POPUP_WIDTH_PX).coerceAtLeast(0), anchor.height + JBUI.scale(2))
                        macroPopup.showOrUpdate(anchor, point = pt, filterPrefix = "#")
                    }
                }
            }
        }

        init {
            filterEditor.document.addDocumentListener(object : EditorDocumentListener {
                override fun documentChanged(event: EditorDocumentEvent) {
                    val curText = (filterEditor.document.text as String?).orEmpty()
                    SwingUtilities.invokeLater {
                        previewBar.updateForText(curText)
                        if (suppressTrigger || !filterEditor.isEnabled) return@invokeLater
                        val ed = filterEditor.editor as? EditorEx ?: return@invokeLater
                        if (ed.isDisposed || !ed.contentComponent.isFocusOwner) return@invokeLater
                        val offset = ed.caretModel.offset.coerceIn(0, curText.length)
                        val prefixPair = extractHashPrefixBeforeCaret(curText, offset)
                        if (prefixPair != null) {
                            val caretPt = ed.visualPositionToXY(ed.caretModel.visualPosition)
                            macroPopup.showOrUpdate(
                                anchor = ed.contentComponent,
                                point = Point(caretPt.x, caretPt.y + ed.lineHeight + JBUI.scale(2)),
                                filterPrefix = prefixPair.second
                            )
                        } else if (macroPopup.isShowing()) {
                            macroPopup.dismiss()
                        }
                    }
                }
            })

            filterEditor.addSettingsProvider { ed ->
                ed.contentComponent.addKeyListener(object : KeyAdapter() {
                    override fun keyPressed(e: KeyEvent) {
                        if (e.keyCode == KeyEvent.VK_ESCAPE && macroPopup.isShowing()) {
                            macroPopup.dismiss()
                            e.consume()
                        }
                    }
                })
                ed.contentComponent.addFocusListener(object : FocusAdapter() {
                    override fun focusLost(e: FocusEvent?) {
                        ApplicationManager.getApplication().invokeLater {
                            if (!ed.isDisposed && !ed.contentComponent.isFocusOwner) {
                                macroPopup.dismiss()
                            }
                        }
                    }
                })
            }
        }

        fun dismissPopup() = macroPopup.dismiss()

        fun refreshTooltip() {
            inlineClockButton.toolTipText = I18n.t("macro.icon.tooltip")
        }

        private fun insertContextAwareIntoEditor(
            builder: (text: String, offset: Int) -> DateMacroResolver.ContextInsertionResult
        ) {
            SwingUtilities.invokeLater {
                val ed = filterEditor.editor as? EditorEx
                suppressTrigger = true
                try {
                    if (ed != null && !ed.isDisposed && !project.isDisposed) {
                        val doc = ed.document
                        val text = (doc.text as String?).orEmpty()
                        val offset = ed.caretModel.offset.coerceIn(0, text.length)
                        val res = builder(text, offset)
                        WriteCommandAction.runWriteCommandAction(project) {
                            doc.setText(res.updatedText)
                            ed.caretModel.moveToOffset(res.nextCaretOffset.coerceIn(0, res.updatedText.length))
                        }
                        ed.contentComponent.requestFocusInWindow()
                    } else {
                        val cur = filterEditor.safeText()
                        val res = builder(cur, cur.length)
                        filterEditor.text = res.updatedText
                    }
                } finally {
                    suppressTrigger = false
                    previewBar.updateForText(filterEditor.safeText())
                }
            }
        }
    }
}
