package app.fluid.keyboard

import android.app.AlertDialog
import android.content.ClipboardManager
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.content.getSystemService

/**
 * Explicit management surface for user-pinned keyboard snippets.
 * Clipboard contents are accessed only from the visible "Pin current clipboard" button.
 */
class PinnedSnippetsActivity : ComponentActivity() {
    private lateinit var snippetList: LinearLayout
    private lateinit var emptyState: TextView
    private val store: PinnedSnippetStore by lazy {
        SharedPreferencesPinnedSnippetStore(applicationContext)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        content.addView(
            TextView(this).apply {
                text = "Pinned snippets"
                textSize = 25f
                setPadding(0, 0, 0, dp(8))
            },
        )
        content.addView(
            TextView(this).apply {
                text = "Only snippets you explicitly pin are saved here. Fluid does not record clipboard history."
                textSize = 14f
                setPadding(0, 0, 0, dp(14))
            },
        )
        content.addView(
            Button(this).apply {
                text = "Pin current clipboard text"
                contentDescription = "Explicitly pin current clipboard text"
                setOnClickListener { pinCurrentClipboard() }
            },
        )
        content.addView(
            Button(this).apply {
                text = "Add snippet"
                setOnClickListener { showSnippetEditor(existing = null) }
            },
        )

        emptyState = TextView(this).apply {
            text = "No pinned snippets yet."
            textSize = 14f
            setPadding(0, dp(18), 0, dp(8))
        }
        content.addView(emptyState)

        snippetList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        content.addView(snippetList)

        setContentView(ScrollView(this).apply { addView(content) })
        renderSnippets()
    }

    override fun onResume() {
        super.onResume()
        if (::snippetList.isInitialized) renderSnippets()
    }

    private fun pinCurrentClipboard() {
        // Reading the clipboard is deliberately contained inside this explicit user action.
        val clipboard = getSystemService<ClipboardManager>()
        val item = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
        val text = item?.text?.toString()
        when {
            text.isNullOrEmpty() -> showMessage("There is no plain-text clipboard item to pin.")
            text.length > MAX_TEXT_CHARACTERS ->
                showMessage("Clipboard text exceeds the " + MAX_TEXT_CHARACTERS + "-character limit.")
            else -> {
                val title = text.lineSequence().firstOrNull()
                    ?.replace(WHITESPACE, " ")
                    ?.trim()
                    ?.take(MAX_TITLE_CHARACTERS)
                    ?.ifBlank { null }
                    ?: "Pinned text"
                val saved = store.add(title, text)
                if (saved == null) {
                    showMessage("Could not pin this item. The pin limit may be reached.")
                } else {
                    showMessage("Snippet pinned.")
                    renderSnippets()
                }
            }
        }
    }

    private fun showSnippetEditor(existing: PinnedSnippet?) {
        val fields = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val title = EditText(this).apply {
            hint = "Snippet title"
            contentDescription = "Snippet title"
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(existing?.title.orEmpty())
        }
        val text = EditText(this).apply {
            hint = "Snippet text"
            contentDescription = "Snippet text"
            minLines = 3
            maxLines = 8
            gravity = android.view.Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setText(existing?.text.orEmpty())
        }
        fields.addView(title)
        if (existing == null) {
            fields.addView(text)
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add pinned snippet" else "Rename snippet")
            .setView(fields)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create()
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            contentDescription = "Save pinned snippet"
            setOnClickListener {
                title.clearFocus()
                val normalizedTitle = title.text.toString().trim()
                val result = if (existing == null) {
                    store.add(normalizedTitle, text.text.toString()) != null
                } else {
                    store.rename(existing.id, normalizedTitle) &&
                        store.list().any { it.id == existing.id && it.title == normalizedTitle }
                }
                if (result) {
                    dialog.dismiss()
                    renderSnippets()
                } else {
                    showMessage(
                        if (normalizedTitle.isBlank()) "Enter a title."
                        else "Could not save. Check the text length and pin limit.",
                    )
                }
            }
        }
    }

    private fun confirmRemove(snippet: PinnedSnippet) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("Remove pinned snippet?")
            .setMessage("Remove \"" + snippet.title + "\" from your pinned snippets?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ ->
                if (store.remove(snippet.id)) renderSnippets()
            }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).contentDescription =
                "Confirm remove pinned snippet"
        }
        dialog.show()
    }

    private fun renderSnippets() {
        val snippets = store.list()
        emptyState.visibility = if (snippets.isEmpty()) View.VISIBLE else View.GONE
        snippetList.removeAllViews()
        snippets.forEach { snippet ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(12), 0, dp(12))
                contentDescription = "Pinned snippet " + snippet.title
            }
            card.addView(
                TextView(this).apply {
                    text = snippet.title
                    textSize = 17f
                },
            )
            card.addView(
                TextView(this).apply {
                    text = snippet.text.take(PREVIEW_CHARACTERS)
                    textSize = 13f
                    setPadding(0, dp(4), 0, dp(4))
                },
            )
            val actions = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            actions.addView(
                Button(this).apply {
                    text = "Rename"
                    contentDescription = "Rename pinned snippet " + snippet.title
                    setOnClickListener { showSnippetEditor(snippet) }
                },
            )
            actions.addView(
                Button(this).apply {
                    text = "Delete pin"
                    contentDescription = "Remove pinned snippet " + snippet.title
                    setOnClickListener { confirmRemove(snippet) }
                },
            )
            card.addView(actions)
            snippetList.addView(card)
        }
    }

    private fun showMessage(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_TEXT_CHARACTERS = 8_192
        const val MAX_TITLE_CHARACTERS = 48
        const val PREVIEW_CHARACTERS = 120
        val WHITESPACE = Regex("\\s+")
    }
}
