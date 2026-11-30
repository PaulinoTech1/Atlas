package dev.paulinotech.atlas.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.paulinotech.atlas.acquisition.nfc.NfcHceVault
import dev.paulinotech.atlas.acquisition.nfc.NfcProtocolDecoder
import dev.paulinotech.atlas.acquisition.nfc.NfcUiState
import dev.paulinotech.atlas.acquisition.nfc.NfcViewModel
import dev.paulinotech.atlas.model.RadioCapability
import java.text.DateFormat

fun LazyListScope.nfcContent(radio: RadioCapability, vm: NfcViewModel, state: NfcUiState, activity: Activity, sessionNotice: String,
    unsaved: UnsavedCue, onSave: () -> Unit) {
    radioControlItem(state.reading) {
        var confirmNdef by rememberSaveable { mutableStateOf(false) }
        RadioControlCard(
            active = state.reading, activity = "Reading",
            startedAtMillis = state.sessionStartedAtMillis, limitMillis = state.sessionLimitMillis,
            counts = "${state.tags.size} tags this session",
            notice = sessionNotice,
            unsaved = unsaved, onSave = onSave,
            summary = { Text("Hardware: ${radio.availability.label} · ${radio.state.label}", style = MaterialTheme.typography.titleMedium) }
        ) {
            if (state.reading) Button(onClick = { vm.stop() }) { Text("Stop NFC reader") }
            else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Button(onClick = { vm.start(activity) }) { Text("Start NFC reader") }
                OutlinedButton(onClick = { confirmNdef = true }) { Text("Read NDEF on an authorized tag") }
            }
            if (confirmNdef) AlertDialog(onDismissRequest = { confirmNdef = false }, title = { Text("Read tag content?") },
                text = { Text("NDEF may contain private data. Scanning a security key such as a YubiKey can generate a one-time credential. Use metadata-only mode for security keys; enable NDEF only for a tag whose contents you intend to read.") },
                confirmButton = { TextButton(onClick = { confirmNdef = false; vm.start(activity, readNdef = true) }) { Text("Start NDEF reader") } },
                dismissButton = { TextButton(onClick = { confirmNdef = false }) { Text("Cancel") } })
            StatusText(state.status)
            state.error?.let { DiagnosticNotice("NFC", it) }
            WhatIsThisButton(AtlasToolGuide.NFC_READER)
        }
    }
    // NFC has no runtime permission; its authorization notice takes the place of the access card.
    item(key = "nfc-access") {
        SectionCard {
            ExpandableNotice("Hold a tag you own or are authorized to inspect near the phone.",
                "Reader mode operates only while this screen is active. Hold a tag you own or are authorized to inspect near the phone. Metadata-only mode does not request NDEF content.")
        }
    }
    item { ItemColumn {
        SectionTitle("Detected tags")
        if (state.tags.isEmpty()) Explanation("No physical tag has been read in this session.")
        ClearHistoryControl("Clear NFC history", state.tags.isNotEmpty() || state.exchanges.isNotEmpty(),
            state.reading, unsaved, vm::clear)
    } }
    // B8: keyed by time + tag id rather than list index, so new tags at the top do not re-key every row.
    val tagKeys = StableKeys.of(state.tags, { tag -> "tag-${tag.observedAtMillis}-${tag.idHex}" }, { tag -> "tag-${tag.observedAtMillis}" })
    items(state.tags.size, key = { tagKeys[it] }) { index ->
        val tag = state.tags[index]
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, tonalElevation = 1.dp) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(TimeFormats.dateTime(tag.observedAtMillis, DateFormat.MEDIUM, DateFormat.MEDIUM), style = MaterialTheme.typography.titleMedium)
                Text("Tag ID: ${tag.idHex ?: "Unavailable"} · technologies: ${tag.technologies.joinToString().ifEmpty { "Unavailable" }}")
                if (tag.ndefStatus.contains("failed", ignoreCase = true)) DiagnosticNotice("NFC", tag.ndefStatus)
                else Text("NDEF: ${tag.ndefStatus}")
                if (tag.ndefType != null) Text("NDEF type: ${tag.ndefType} · maximum ${tag.ndefMaxBytes ?: "unknown"} bytes · writable ${tag.ndefWritable ?: "unknown"}")
                tag.ndefRecords.forEachIndexed { recIndex, record ->
                    val decoded = NfcProtocolDecoder.decodeNdef(record)
                    Text("Record ${recIndex + 1}: ${decoded.kind} (${record.payloadBytes} B)", style = MaterialTheme.typography.titleSmall)
                    Text(decoded.summary, style = MaterialTheme.typography.bodyMedium)
                    Text("Raw TNF ${record.tnf} · type ${record.typeHex} · hex ${record.payloadHex.take(96)}", style = MaterialTheme.typography.bodySmall)
                }
                tag.ultralightChipLabel?.let { chip ->
                    Text("Chip: $chip", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                }
                if (tag.ultralightPagesHex.isNotEmpty()) {
                    val pageDump = tag.ultralightPagesHex.chunked(4).mapIndexed { grp, row ->
                        val base = grp * 4
                        "P%02d-%02d: %s".format(base, base + row.size - 1, row.joinToString(" "))
                    }.joinToString("\n")
                    Text(pageDump, style = MaterialTheme.typography.bodySmall)
                }
                if (tag.ndefRecords.isNotEmpty()) {
                    OutlinedButton(onClick = { NfcHceVault.saveFromScannedTag(tag) }) {
                        Text("Save NDEF to HCE Token Vault")
                    }
                }
                Text(if (tag.isoDep) "ISO-DEP supported · max transceive ${tag.isoDepMaxTransceiveBytes ?: "unknown"} bytes · extended APDU ${tag.isoDepExtendedApdu ?: "unknown"}"
                    else "ISO-DEP unavailable")
                tag.isoDepHistoricalHex?.let { Text("Historical bytes: $it", style = MaterialTheme.typography.bodySmall) }
                tag.isoDepHighLayerHex?.let { Text("Higher-layer response: $it", style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
    item(key = "nfc-hce-vault") { NfcHceVaultCard() }
    item { ApduControls(vm, state) }
    item { NdefWriterCard(vm, state) }
    aboutCollection("nfc-about", listOf(
        "Reader sessions stop after 60 seconds or when the app leaves the foreground. Android does not grant access to protected secure-element credentials."))
}

@Composable
private fun ApduControls(vm: NfcViewModel, state: NfcUiState) {
    var command by rememberSaveable { mutableStateOf("") }
    var confirm by rememberSaveable { mutableStateOf(false) }
    ItemColumn {
        SectionTitle("ISO-DEP APDU console")
        ExpandableNotice("Only send APDUs to an authorized tag; a command can change tag state.",
            "Only send APDUs to an authorized tag. Read-only SELECT presets inspect applet presence without modifying tag state. APDU payloads are never saved to telemetry.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            NfcProtocolDecoder.READ_ONLY_APDU_PRESETS.forEach { preset ->
                FilterChip(
                    selected = command.equals(preset.hex, ignoreCase = true),
                    onClick = { command = preset.hex },
                    label = { Text(preset.label) }
                )
            }
        }
        OutlinedTextField(value = command, onValueChange = { command = it.take(700) }, label = { Text("APDU bytes in hex") },
            singleLine = false, modifier = Modifier.fillMaxWidth())
        OutlinedButton(onClick = { confirm = true }, enabled = state.reading && state.tags.firstOrNull()?.isoDep == true && !state.apduBusy) {
            Text(if (state.apduBusy) "Waiting for tag" else "Review and send APDU")
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Send this APDU?") },
            text = { Text("Command: ${command.take(522)}\n\nSend only to a tag you are authorized to use. The tag may reject or act on this command.") },
            confirmButton = { TextButton(enabled = state.reading && !state.apduBusy, onClick = { confirm = false; vm.sendApdu(command) }) { Text("Send") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
        state.exchanges.take(10).forEach { exchange ->
            val swMeaning = NfcProtocolDecoder.decodeStatusWord(exchange.statusWord)
            Text("${TimeFormats.time(exchange.atMillis)} · $swMeaning", style = MaterialTheme.typography.titleSmall)
            Text("TX ${exchange.commandHex} → RX ${exchange.responseHex}", style = MaterialTheme.typography.bodySmall)
        }
        WhatIsThisButton(AtlasToolGuide.NFC_APDU_CONSOLE)
    }
}

@Composable
private fun NdefWriterCard(vm: NfcViewModel, state: NfcUiState) {
    var isUri by rememberSaveable { mutableStateOf(true) }
    var content by rememberSaveable { mutableStateOf("") }
    var confirmWrite by rememberSaveable { mutableStateOf(false) }
    val writable = state.tags.firstOrNull()?.ndefWritable == true
    ItemColumn {
        SectionTitle("Authorized NDEF tag writer")
        Text("Write a URI or plain text record to your own unlocked NDEF/NTAG tag while reader mode is active.",
            style = MaterialTheme.typography.bodySmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = isUri, onClick = { isUri = true }, label = { Text("URI") })
            FilterChip(selected = !isUri, onClick = { isUri = false }, label = { Text("Plain Text") })
        }
        OutlinedTextField(
            value = content,
            onValueChange = { content = it.take(256) },
            label = { Text(if (isUri) "https://example.com" else "Text payload") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(
            onClick = { confirmWrite = true },
            enabled = state.reading && writable && content.isNotBlank() && !state.apduBusy
        ) {
            Text(if (writable) "Review and write NDEF" else "Scan a writable NDEF tag first")
        }
        if (confirmWrite) AlertDialog(
            onDismissRequest = { confirmWrite = false },
            title = { Text("Overwrite NDEF tag?") },
            text = { Text("Write ${if (isUri) "URI" else "Text"}:\n${content.take(256)}\n\nKeep your authorized tag steady against the Pixel NFC coil.") },
            confirmButton = { TextButton(onClick = { confirmWrite = false; vm.writeNdef(isUri, content) }) { Text("Write tag") } },
            dismissButton = { TextButton(onClick = { confirmWrite = false }) { Text("Cancel") } }
        )
        WhatIsThisButton(AtlasToolGuide.NFC_NDEF_WRITER)
    }
}

@Composable
private fun NfcHceVaultCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val hce by NfcHceVault.state.collectAsStateWithLifecycle()
    var newLabel by rememberSaveable { mutableStateOf("") }
    var newPayload by rememberSaveable { mutableStateOf("") }
    var newIsUri by rememberSaveable { mutableStateOf(true) }

    Surface(Modifier.fillMaxWidth().testTag("nfc-hce-vault-card"), shape = MaterialTheme.shapes.medium, tonalElevation = if (hce.enabled) 3.dp else 1.dp) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Text("HCE Virtual Token Vault (Type 4 NDEF)", style = MaterialTheme.typography.titleMedium)
                Switch(checked = hce.enabled, enabled = !hce.storageReadOnly, onCheckedChange = { NfcHceVault.setEnabled(it) })
            }
            hce.error?.let { err ->
                DiagnosticNotice("NFC VAULT", err)
                if (hce.storageReadOnly) {
                    OutlinedButton(onClick = { NfcHceVault.reload(ctx) }) { Text("Retry Reading Vault") }
                }
            }
            Text(hce.status, style = MaterialTheme.typography.bodySmall,
                color = if (hce.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Emulates NFC Forum Type 4 NDEF tags & Atlas Diagnostic AID under category \"other\" (Google Wallet tap-to-pay is untouched; Android randomizes UID).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            // Saved tokens list
            hce.tokens.forEach { tok ->
                val selected = tok.id == hce.activeTokenId
                Surface(
                    Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.small,
                    tonalElevation = if (selected) 4.dp else 1.dp
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                            Text("${tok.label} [${tok.kind}]", style = MaterialTheme.typography.titleSmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (!selected) TextButton(onClick = { NfcHceVault.selectToken(tok.id) }) { Text("Select") }
                                else Text("ACTIVE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                TextButton(onClick = { NfcHceVault.deleteToken(tok.id) }) { Text("Delete") }
                            }
                        }
                        Text(tok.payload, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            // Add custom virtual token
            Text("Create virtual NDEF token", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = newIsUri, onClick = { newIsUri = true }, label = { Text("URI") })
                FilterChip(selected = !newIsUri, onClick = { newIsUri = false }, label = { Text("Plain Text") })
            }
            OutlinedTextField(value = newLabel, onValueChange = { newLabel = it.take(40) },
                label = { Text("Token label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = newPayload, onValueChange = { newPayload = it.take(256) },
                label = { Text(if (newIsUri) "https://example.com" else "Text to emulate") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedButton(
                onClick = {
                    val saved = NfcHceVault.addToken(newLabel, newIsUri, newPayload)
                    if (saved != null) {
                        newLabel = ""; newPayload = ""
                    }
                },
                enabled = newPayload.isNotBlank() && !hce.storageReadOnly
            ) { Text("Save token to vault") }

            // Live incoming HCE APDU monitor
            if (hce.apduLogs.isNotEmpty()) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                    Text("Live HCE APDU monitor (${hce.apduLogs.size})", style = MaterialTheme.typography.titleSmall)
                    TextButton(onClick = { NfcHceVault.clearLogs() }) { Text("Clear log") }
                }
                hce.apduLogs.take(10).forEach { entry ->
                    Text("${TimeFormats.time(entry.atMillis)} · ${entry.note}", style = MaterialTheme.typography.labelMedium)
                    Text("RX ${entry.commandHex} → TX ${entry.responseHex}", style = MaterialTheme.typography.bodySmall)
                }
            }
            WhatIsThisButton(AtlasToolGuide.NFC_HCE_VAULT)
        }
    }
}
