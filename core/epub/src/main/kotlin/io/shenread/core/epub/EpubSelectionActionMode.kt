package io.shenread.core.epub

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.readium.r2.navigator.SelectableNavigator

/** Read selection before finishing ActionMode: finishing clears the WebView selection. */
internal class EpubSelectionActionMode(
    private val context: Context,
    private val scope: CoroutineScope,
    private val navigator: () -> SelectableNavigator?,
    private val customMenu: Boolean = false,
    private val selectAll: suspend () -> Unit = {},
    private val onEdit: ((io.shenread.core.model.book.EpubLocation) -> Unit)? = null,
    private val onReadAloud: ((io.shenread.core.model.book.EpubLocation) -> Unit)? = null,
    private val onSelectionModeChanged: (ActionMode?) -> Unit = {},
    private val selectionLocation: suspend (
        org.readium.r2.shared.publication.Locator,
    ) -> io.shenread.core.model.book.EpubLocation = { it.toApp() },
    private val onLookup: ((String) -> Unit)?,
) : ActionMode.Callback {
    private var busy = false
    private var activeMode: ActionMode? = null
    private var dismissal: Job? = null

    override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
        dismissal?.cancel()
        dismissal = null
        activeMode = mode
        onSelectionModeChanged(mode)
        if (customMenu) return true
        if (onEdit != null) menu.add(Menu.NONE, R.id.epub_edit, 0, "修改")
        if (onReadAloud != null) menu.add(Menu.NONE, R.id.epub_read_aloud, 0, "从这里开始朗读")
        if (onLookup != null) {
            menu.add(Menu.NONE, R.id.epub_lookup, 0, "查词").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        }
        menu.add(Menu.NONE, android.R.id.copy, 1, "复制").setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(Menu.NONE, android.R.id.shareText, 2, "分享")
        menu.add(Menu.NONE, android.R.id.selectAll, 3, "全选")
        return true
    }

    override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean = false

    override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
        if (item.itemId == android.R.id.selectAll) {
            scope.launch { selectAll() }
            return true
        }
        if (item.itemId !in
            setOf(R.id.epub_edit, R.id.epub_lookup, R.id.epub_read_aloud, android.R.id.copy, android.R.id.shareText)
        ) {
            return false
        }
        if (busy) return true
        val reader = navigator() ?: return false
        busy = true
        scope.launch {
            try {
                val selection = reader.currentSelection()?.locator
                val text = selection?.text?.highlight?.takeIf { it.isNotBlank() }
                if (text != null) {
                    when (item.itemId) {
                        R.id.epub_edit -> onEdit?.invoke(selectionLocation(requireNotNull(selection)))

                        R.id.epub_read_aloud -> onReadAloud?.invoke(selectionLocation(requireNotNull(selection)))

                        R.id.epub_lookup -> onLookup?.invoke(text)

                        android.R.id.copy -> context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("正文", text))

                        android.R.id.shareText -> context.startActivity(
                            Intent.createChooser(
                                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text),
                                "分享正文",
                            ),
                        )
                    }
                } else {
                    Toast.makeText(context, "未读取到选中文字，请重新选择", Toast.LENGTH_SHORT).show()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "无法处理选中文字，请重新选择后重试", Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
                mode.finish()
                reader.clearSelection()
            }
        }
        return true
    }

    override fun onDestroyActionMode(mode: ActionMode) {
        if (activeMode !== mode) return
        activeMode = null
        // Chromium replaces its floating menu when a selection is expanded. A destroy/create
        // pair is not a dismissal: retain ownership and the DOM range through this event turn.
        dismissal = scope.launch {
            yield()
            if (activeMode != null) return@launch
            onSelectionModeChanged(null)
            navigator()?.clearSelection()
        }
    }
}
