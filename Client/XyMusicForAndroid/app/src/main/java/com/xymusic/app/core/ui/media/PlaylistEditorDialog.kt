package com.xymusic.app.core.ui.media

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.component.glassButtonColors
import com.xymusic.app.core.ui.component.glassFieldColors
import com.xymusic.app.ui.theme.spacing

@Composable
internal fun PlaylistEditorDialog(
    onDismiss: () -> Unit,
    onSubmit: (String, String?) -> Unit,
    title: String = stringResource(R.string.playlist_create),
    submitLabel: String = stringResource(R.string.playlist_create),
    initialName: String = "",
    initialDescription: String = "",
    drawBackdrop: (DrawScope.() -> Unit)? = null,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    var description by remember(initialDescription) { mutableStateOf(initialDescription) }
    GlassDialog(
        onDismissRequest = onDismiss,
        drawBackdrop = drawBackdrop,
        title = title,
        maxWidth = 560.dp,
        actions = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            Button(
                onClick = { onSubmit(name.trim(), description.trim().takeIf(String::isNotBlank)) },
                enabled = name.isNotBlank(),
                shape = MaterialTheme.shapes.small,
                colors = glassButtonColors(),
            ) {
                Text(submitLabel)
            }
        },
    ) {
        PlaylistEditorForm(
            name = name,
            onNameChange = { if (it.length <= 100) name = it },
            description = description,
            onDescriptionChange = { if (it.length <= 1_000) description = it },
        )
    }
}

@Composable
private fun PlaylistEditorForm(
    name: String,
    onNameChange: (String) -> Unit,
    description: String,
    onDescriptionChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium)) {
        OutlinedTextField(
            colors = glassFieldColors(),
            shape = MaterialTheme.shapes.small,
            value = name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.playlist_name)) },
            singleLine = true,
        )
        OutlinedTextField(
            colors = glassFieldColors(),
            shape = MaterialTheme.shapes.small,
            value = description,
            onValueChange = onDescriptionChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.playlist_description)) },
            minLines = 2,
            maxLines = 4,
        )
    }
}
