package dev.brahmkshatriya.echo.ui.playlist.importlist

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.brahmkshatriya.echo.R
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.UNIFIED_ID
import dev.brahmkshatriya.echo.ui.download.DownloadViewModel
import dev.brahmkshatriya.echo.utils.ContextUtils.observe
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/** Paste song names (or leave empty to use the built-in list) -> playlist -> optional download all. */
class ImportPlaylistBottomSheet : BottomSheetDialogFragment() {

    // Activity scope so the import keeps running if this sheet is closed.
    private val viewModel by activityViewModel<ImportPlaylistViewModel>()
    private val downloadViewModel by activityViewModel<DownloadViewModel>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun builtInList() = runCatching {
        requireContext().assets.open("import/my_songs.txt").bufferedReader().use { it.readText() }
    }.getOrDefault("")

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val heading = TextView(ctx).apply {
            text = getString(R.string.import_from_list)
            textSize = 20f
            gravity = Gravity.CENTER
        }
        val nameLayout = TextInputLayout(ctx).apply { hint = getString(R.string.playlist_name) }
        val nameEdit = TextInputEditText(nameLayout.context).apply {
            setText(getString(R.string.import_default_name))
            setSingleLine()
        }
        nameLayout.addView(nameEdit)

        val builtIn = countOf(builtInList())
        val listLayout = TextInputLayout(ctx).apply {
            hint = getString(R.string.import_list_hint, builtIn)
        }
        val listEdit = TextInputEditText(listLayout.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 5
            maxLines = 8
            gravity = Gravity.TOP
        }
        listLayout.addView(listEdit)

        val startButton = MaterialButton(ctx).apply {
            text = getString(R.string.import_start)
            minHeight = dp(56)
        }
        val progress = LinearProgressIndicator(ctx).apply { max = 100 }
        val status = TextView(ctx).apply { textSize = 15f }
        val downloadButton = MaterialButton(ctx).apply {
            text = getString(R.string.import_download_all)
            minHeight = dp(56)
        }

        fun gap() = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) }
        listOf(
            heading, gap(), nameLayout, gap(), listLayout, gap(), startButton,
            progress, gap(), status, gap(), downloadButton
        // No params here: passing them would replace the gaps' 12dp height and a plain View
        // with WRAP_CONTENT fills the whole sheet, pushing everything below it off screen.
        ).forEach { root.addView(it) }

        startButton.setOnClickListener {
            val title = nameEdit.text.toString().ifBlank { getString(R.string.import_default_name) }
            val text = listEdit.text.toString().ifBlank { builtInList() }
            if (ImportPlaylistViewModel.parse(text).isEmpty()) {
                listLayout.error = getString(R.string.import_list_empty)
                return@setOnClickListener
            }
            viewModel.start(title, text)
        }
        downloadButton.setOnClickListener {
            val playlist = viewModel.state.value.playlist ?: return@setOnClickListener
            downloadViewModel.addToDownload(requireActivity(), UNIFIED_ID, playlist, null)
            dismiss()
        }

        observe(viewModel.state) { s ->
            val inputs = !s.running && !s.finished
            nameLayout.isVisible = inputs
            listLayout.isVisible = inputs
            startButton.isVisible = inputs
            progress.isVisible = s.running
            downloadButton.isVisible = s.finished && s.found > 0
            status.isVisible = s.running || s.finished
            if (s.total > 0) {
                progress.setProgressCompat(s.done * 100 / s.total, true)
            }
            status.text = when {
                s.running -> getString(R.string.import_progress, s.done, s.total, s.found)
                s.finished -> finishedText(s)
                else -> ""
            }
        }
        // Scrolls so the buttons stay reachable with the keyboard open or a long result.
        return NestedScrollView(ctx).apply { addView(root) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        viewModel.reset()
    }

    private fun countOf(text: String) = ImportPlaylistViewModel.parse(text).size

    private fun finishedText(s: ImportPlaylistViewModel.State): String {
        val head = getString(R.string.import_done, s.found, s.title, s.missing.size)
        if (s.missing.isEmpty()) return head
        val shown = s.missing.take(15).joinToString("\n")
        val more = if (s.missing.size > 15) "\n…" else ""
        return "$head\n\n$shown$more"
    }
}
