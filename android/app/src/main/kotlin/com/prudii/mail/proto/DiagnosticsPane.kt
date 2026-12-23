package com.prudii.mail.proto

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.prudii.mail.BuildConfig
import com.prudii.mail.R
import java.io.IOException
import kotlinx.coroutines.launch

/**
 * The log of the fetches, for the 24 h test. Only the debug build has it, and only in German: it is no feature of the
 * app. Returns null where there is none.
 */
internal fun diagnosticsFooter(
    enabled: Boolean = BuildConfig.DIAGNOSTICS,
    share: suspend () -> Boolean,
): (@Composable () -> Unit)? = if (enabled) ({ DiagnosticsPane(share) }) else null

/** [share] returns false when nothing on the device can take the file. */
@Composable
internal fun DiagnosticsPane(share: suspend () -> Boolean, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var problem by rememberSaveable { mutableStateOf<Int?>(null) }
    Column(modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.log_text),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedButton(
            {
                problem = null
                scope.launch {
                    problem = try {
                        if (share()) null else R.string.open_failed
                    } catch (_: IOException) {
                        R.string.log_failed
                    }
                }
            },
            Modifier.heightIn(min = 48.dp),
        ) { Text(stringResource(R.string.log_share)) }
        problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
    }
}
