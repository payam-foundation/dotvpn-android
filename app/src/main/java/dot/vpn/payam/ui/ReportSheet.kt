// SPDX-License-Identifier: AGPL-3.0-only

package dot.vpn.payam.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dot.vpn.payam.R
import dot.vpn.payam.REPORT_ADDRESS
import dot.vpn.payam.Store
import dot.vpn.payam.hasMailApp
import dot.vpn.payam.reportFileName
import dot.vpn.payam.reportIntent
import dot.vpn.payam.reportMail
import dot.vpn.payam.reportMeta
import dot.vpn.payam.sweepReports
import dot.vpn.payam.ui.theme.DotTheme
import dot.vpn.payam.writeReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mobile.Mobile
import mobile.Report

private fun copy(ctx: Context, text: String) {
    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("", text))
}

/**
 * Report-a-problem sheet: window, optional note, then a mail with the sealed file attached.
 * If no mail app takes the intent it falls back to Save file and Copy.
 */
@Composable
fun ReportSheet(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val c = DotTheme.colors
    val scope = rememberCoroutineScope()
    var window by remember { mutableStateOf(60) }
    var note by remember { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var built by remember { mutableStateOf<Report?>(null) }
    var noMail by remember { mutableStateOf(false) }

    val sent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { sweepReports(ctx) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val r = built ?: return@rememberLauncherForActivityResult
        if (uri != null) runCatching { ctx.contentResolver.openOutputStream(uri)?.use { it.write(r.blob) } }
    }

    fun build(then: (Report) -> Unit) {
        failed = false
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val store = Store(ctx)
                    val r = Mobile.buildReport(reportMeta(), window.toLong(), note, false, store.dataDir)
                    val cfg = store.config
                    if (cfg != null) runCatching { Mobile.flushReportQueue(cfg, store.dataDir) }
                    r
                }
            }
                .onSuccess(then)
                .onFailure { failed = true }
        }
    }

    fun send() = build { r ->
        built = r
        if (!hasMailApp(ctx)) {
            noMail = true
            return@build
        }
        val uri = writeReport(ctx, r.id, r.blob)
        try {
            sent.launch(reportIntent(ctx, reportMail(r.id, r.armor), uri))
        } catch (_: ActivityNotFoundException) {
            noMail = true
        }
    }

    val dismiss = {
        sweepReports(ctx)
        onDismiss()
    }

    DotSheet(title = stringResource(R.string.report_title), onDismiss = dismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.report_hint), style = MaterialTheme.typography.bodySmall, color = c.fgMuted)
            if (noMail) {
                val r = built
                Text(stringResource(R.string.report_no_mail, REPORT_ADDRESS), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { copy(ctx, REPORT_ADDRESS) }) { Text(stringResource(R.string.report_copy_address)) }
                if (r != null) {
                    TextButton(onClick = { save.launch(reportFileName(r.id)) }) { Text(stringResource(R.string.report_save_file)) }
                    TextButton(onClick = { copy(ctx, r.armor) }) { Text(stringResource(R.string.report_copy_armor)) }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30 to R.string.report_w30, 60 to R.string.report_w60).forEach { (m, label) ->
                        Row(
                            Modifier
                                .weight(1f)
                                .selectable(
                                    selected = window == m,
                                    onClick = { window = m },
                                    role = Role.RadioButton,
                                )
                                .padding(vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = window == m, onClick = null)
                            Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
                DotTextField(
                    value = note,
                    onValueChange = { note = it.take(1024) },
                    placeholder = stringResource(R.string.report_note),
                    singleLine = false,
                    minLines = 3,
                )
                if (failed) Text(stringResource(R.string.report_failed), color = c.fgMuted)
                DotButton(stringResource(R.string.report_send), onClick = { send() }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
