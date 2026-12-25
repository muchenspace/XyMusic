package com.xymusic.app.feature.library.presentation

import android.widget.Toast
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.maxLength
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.media.formatDuration
import kotlinx.coroutines.launch

// Only this scope observes the draft. Opening it does not invalidate the list or player.
@Composable
internal fun JournalEditorHost(
    editor: State<JournalDraft?>,
    drawBackdrop: (DrawScope.() -> Unit)? = null,
    onClose: (Boolean) -> Unit,
) {
    val draft = editor.value ?: return
    val viewModel: JournalEditorViewModel = hiltViewModel()
    key(draft) {
        JournalEditorDialog(draft, drawBackdrop, onClose, viewModel::save)
    }
}

@Composable
internal fun JournalEditorDialog(
    draft: JournalDraft,
    drawBackdrop: (DrawScope.() -> Unit)?,
    onClose: (Boolean) -> Unit,
    save: suspend (JournalDraft, String, Boolean) -> Int?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val field = rememberTextFieldState(initialText = draft.body)
    val canSave by remember(field) { derivedStateOf { field.text.isNotBlank() } }
    var anchor by rememberSaveable { mutableStateOf(draft.positionMs != null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    GlassDialog(
        onDismissRequest = { if (!saving) onClose(false) },
        title = stringResource(if (draft.version == 0) R.string.journal_write else R.string.journal_edit),
        subtitle = draft.title,
        drawBackdrop = drawBackdrop,
        fillWindow = true,
        actions = {
            TextButton(onClick = { onClose(false) }, enabled = !saving) { Text(stringResource(R.string.common_cancel)) }
            Button(
                enabled = !saving && canSave,
                onClick = {
                    saving = true
                    scope.launch {
                        error = save(draft, field.text.toString(), anchor)
                        saving = false
                        if (error == null) {
                            Toast.makeText(context, R.string.journal_saved, Toast.LENGTH_SHORT).show()
                            onClose(true)
                        }
                    }
                },
            ) { Text(stringResource(R.string.journal_save)) }
        },
    ) {
        OutlinedTextField(
            state = field,
            inputTransformation = remember { InputTransformation.maxLength(2_000) },
            lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 4, maxHeightInLines = 9),
            enabled = !saving,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.journal_prompt)) },
            supportingText = { Text(stringResource(R.string.journal_private, field.text.length)) },
        )
        draft.positionMs?.let { position ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = anchor, onCheckedChange = { anchor = it }, enabled = !saving)
                Text(stringResource(R.string.journal_anchor, formatDuration(position)))
            }
        }
        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}
