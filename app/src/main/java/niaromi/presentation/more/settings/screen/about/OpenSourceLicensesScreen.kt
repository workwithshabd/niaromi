package niaromi.presentation.more.settings.screen.about

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.mikepenz.aboutlibraries.ui.compose.android.produceLibraries
import com.mikepenz.aboutlibraries.ui.compose.m3.LibrariesContainer
import com.mikepenz.aboutlibraries.ui.compose.variant.LibraryDetailMode
import niaromi.R
import niaromi.core.navigation.LocalNavigator
import niaromi.presentation.components.AppBar
import niaromi.presentation.core.components.material.Scaffold
import niaromi.presentation.core.i18n.stringResource
import tachiyomi.i18n.MR

@Composable
fun OpenSourceLicensesScreen() {
    val navigator = LocalNavigator.current
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(MR.strings.licenses),
                navigateUp = navigator::pop,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        val libraries by produceLibraries(R.raw.aboutlibraries)
        var showLicense by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().padding(contentPadding)) {
            TextButton(onClick = { showLicense = true }) { Text("Aniyomi source API · Apache 2.0") }
            LibrariesContainer(
                libraries = libraries,
                modifier = Modifier.fillMaxSize(),
                detailMode = LibraryDetailMode.Sheet,
            )
        }
        if (showLicense) {
            val context = LocalContext.current
            val license = remember {
                context.resources.openRawResource(R.raw.aniyomi_license).bufferedReader().use { it.readText() }
            }
            AlertDialog(
                onDismissRequest = { showLicense = false },
                title = { Text("Aniyomi source API") },
                text = { Text(license, Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { TextButton(onClick = { showLicense = false }) { Text("OK") } },
            )
        }
    }
}
