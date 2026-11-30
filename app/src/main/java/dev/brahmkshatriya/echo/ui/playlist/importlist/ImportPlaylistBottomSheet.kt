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
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import dev.brahmkshatriya.echo.R
import dev.brahmkshatriya.echo.extensions.builtin.unified.UnifiedExtension.Companion.UNIFIED_ID
import dev.brahmkshatriya.echo.ui.common.FragmentUtils.openFragment
import dev.brahmkshatriya.echo.ui.media.MediaFragment
import dev.brahmkshatriya.echo.utils.ContextUtils.copyToClipboard
import dev.brahmkshatriya.echo.utils.ContextUtils.observe
import kotlinx.coroutines.launch
import org.koin.androidx.viewmodel.ext.android.activityViewModel

/** Paste song names (or leave empty for the built-in list) -> search -> new or existing playlist. */
class ImportPlaylistBottomSheet : BottomSheetDialogFragment() {

    // Activity scope so the import keeps running if this sheet is closed.
    private val viewModel by activityViewModel<ImportPlaylistViewModel>()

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
        fun button(textId: Int) = MaterialButton(ctx).apply {
            text = getString(textId)
            minHeight = dp(56)
        }
        val createButton = button(R.string.import_create)
        val existingButton = button(R.string.import_add_existing)
        val openButton = button(R.string.import_open)
        val resetButton = button(R.string.import_start_over)
        val copyButton = button(R.string.import_copy_missing)

        fun gap() = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, dp(12)) }
        listOf(
            heading, gap(), nameLayout, gap(), listLayout, gap(), startButton,
            progress, gap(), status, gap(), createButton, existingButton, openButton, copyButton, resetButton
        // No params here: passing them would replace the gaps' 12dp height and a plain View
        // with WRAP_CONTENT fills the whole sheet, pushing everything below it off screen.
        ).forEach { root.addView(it) }

        startButton.setOnClickListener {
            val text = listEdit.text.toString().ifBlank { builtInList() }
            if (ImportPlaylistViewModel.parse(text).isEmpty()) {
                listLayout.error = getString(R.string.import_list_empty)
                return@setOnClickListener
            }
            viewModel.start(text)
        }
        createButton.setOnClickListener {
            val title = nameEdit.text.toString().ifBlank { getString(R.string.import_default_name) }
            viewModel.createPlaylist(title)
        }
        existingButton.setOnClickListener {
            existingButton.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                val (targets, error) = viewModel.targets()
                existingButton.isEnabled = true
                if (error != null) status.text = getString(R.string.import_playlists_error, error)
                if (targets.isEmpty()) {
                    if (error == null) status.text = getString(R.string.import_no_playlists)
                    return@launch
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.import_add_existing)
                    .setItems(targets.map { it.label }.toTypedArray()) { _, i ->
                        viewModel.addTo(targets[i])
                    }
                    .show()
            }
        }
        openButton.setOnClickListener {
            val saved = viewModel.state.value.saved ?: return@setOnClickListener
            requireActivity().openFragment<MediaFragment>(
                null, MediaFragment.getBundle(saved.extensionId, saved.playlist, false)
            )
            dismiss()
        }
        resetButton.setOnClickListener { viewModel.reset() }
        copyButton.setOnClickListener {
            val names = viewModel.state.value.missing.joinToString("\n")
            requireContext().copyToClipboard(getString(R.string.import_not_found), names)
        }

        observe(viewModel.state) { s ->
            val inputs = !s.running && !s.finished
            val choosing = s.finished && !s.saving && s.saved == null
            nameLayout.isVisible = choosing
            listLayout.isVisible = inputs
            startButton.isVisible = inputs
            progress.isVisible = s.running
            createButton.isVisible = choosing && s.tracks.isNotEmpty()
            existingButton.isVisible = choosing && s.tracks.isNotEmpty()
            openButton.isVisible = s.saved != null
            resetButton.isVisible = s.finished && !s.saving
            status.isVisible = !inputs
            copyButton.isVisible = s.finished && s.missing.isNotEmpty()
            if (s.total > 0) {
                progress.setProgressCompat(s.done * 100 / s.total, true)
            }
            status.text = when {
                s.running -> getString(R.string.import_progress, s.done, s.total, s.tracks.size)
                s.saving -> getString(R.string.import_saving)
                s.saved != null -> getString(
                    if (s.saved.extensionId == UNIFIED_ID) R.string.import_saved_phone
                    else R.string.import_saved_account,
                    s.saved.added, s.saved.playlist.title
                ) + report(s)
                s.finished -> finishedText(s)
                else -> ""
            }
        }
        // Scrolls so the buttons stay reachable with the keyboard open or a long result.
        return NestedScrollView(ctx).apply { addView(root) }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Unsaved results stay, so closing the sheet by accident loses nothing.
        val s = viewModel.state.value
        // Keep the results while there are not-found names left to copy.
        if (s.saved != null && s.missing.isEmpty()) viewModel.reset()
    }

    private fun countOf(text: String) = ImportPlaylistViewModel.parse(text).size

    private fun finishedText(s: ImportPlaylistViewModel.State) =
        getString(R.string.import_found, s.tracks.size, s.missing.size) + report(s)

    // Every name, no cut-off: the sheet scrolls.
    private fun report(s: ImportPlaylistViewModel.State) = buildString {
        if (s.missing.isNotEmpty()) append("\n\n${getString(R.string.import_not_found)}\n")
            .append(s.missing.joinToString("\n"))
        if (s.skipped.isNotEmpty()) append("\n\n${getString(R.string.import_skipped)}\n")
            .append(s.skipped.joinToString("\n"))
    }
}
