package niaromi.presentation.more.settings.screen

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import niaromi.icons.materialsymbols.MaterialSymbols
import niaromi.icons.materialsymbols.automirroredrounded.Help
import niaromi.presentation.core.i18n.stringResource
import tachiyomi.i18n.MR

@Composable
internal fun SettingsHelp(title: String, message: String) {
    var visible by remember { mutableStateOf(false) }
    IconButton(onClick = { visible = true }) {
        Icon(MaterialSymbols.AutoMirroredRounded.Help, stringResource(MR.strings.label_help))
    }
    if (visible) {
        AlertDialog(
            onDismissRequest = { visible = false },
            title = { Text(title) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { visible = false }) { Text(stringResource(MR.strings.action_ok)) }
            },
        )
    }
}
