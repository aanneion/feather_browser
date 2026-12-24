package com.example.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.model.UserScriptEntity
import com.example.userscripts.UserScriptManager
import com.example.userscripts.UserScriptMetadata
import com.example.userscripts.UserScriptMetadataParser
import kotlinx.coroutines.launch

private const val NEW_SCRIPT_TEMPLATE = """// ==UserScript==
// @name         My Script
// @namespace    feather.userscripts
// @version      1.0
// @description  Describe what this script does
// @match        *://example.com/*
// @grant        GM_addStyle
// @run-at       document-idle
// ==/UserScript==

(function () {
  'use strict';
  GM_addStyle('body { outline: 3px solid #3B82F6; }');
})();
"""

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UserScriptsScreen(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scripts by UserScriptManager.scripts.collectAsStateWithLifecycle()
    val masterEnabled by UserScriptManager.masterEnabled.collectAsStateWithLifecycle()

    var editing by remember { mutableStateOf<UserScriptEntity?>(null) }
    var editorCode by remember { mutableStateOf<String?>(null) }
    var showAddByUrl by remember { mutableStateOf(false) }
    var urlInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var pendingInstall by remember { mutableStateOf<Pair<String, String>?>(null) }
    var pendingDelete by remember { mutableStateOf<UserScriptEntity?>(null) }

    fun toast(message: String) =
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    Scaffold(
        topBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.statusBars)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to Browser",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "User Scripts",
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "${scripts.size} installed · applies to all profiles",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = {
                                if (busy) return@IconButton
                                busy = true
                                scope.launch {
                                    val updated = runCatching {
                                        UserScriptManager.checkForUpdates()
                                    }.getOrDefault(0)
                                    busy = false
                                    toast(
                                        if (updated > 0) "Updated $updated script(s)"
                                        else "Scripts are up to date"
                                    )
                                }
                            }
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Check for updates")
                        }
                    }
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                    )
                }
            }
        },
        modifier = modifier
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Enable user scripts", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Master switch for every installed script",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = masterEnabled,
                    onCheckedChange = { UserScriptManager.setMasterEnabled(it) }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { showAddByUrl = true },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add by URL")
                }
                Button(
                    onClick = {
                        editing = null
                        editorCode = NEW_SCRIPT_TEMPLATE
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Write script")
                }
            }

            if (scripts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "No user scripts yet.\nInstall one from a URL or write your own.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(scripts, key = { it.id }) { script ->
                        val metadata = remember(script.code) {
                            UserScriptMetadataParser.parse(script.code, script.name)
                        }
                        UserScriptRow(
                            script = script,
                            metadata = metadata,
                            masterEnabled = masterEnabled,
                            onToggle = { enabled ->
                                scope.launch { UserScriptManager.setEnabled(script, enabled) }
                            },
                            onEdit = {
                                editing = script
                                editorCode = script.code
                            },
                            onDelete = { pendingDelete = script }
                        )
                    }
                }
            }
        }
    }

    if (showAddByUrl) {
        AlertDialog(
            onDismissRequest = { if (!busy) showAddByUrl = false },
            title = { Text("Install from URL") },
            text = {
                Column {
                    Text(
                        "Paste a direct link to a .user.js file. You will review " +
                            "its permissions before anything is installed.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = urlInput,
                        onValueChange = { urlInput = it },
                        label = { Text("Script URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !busy && urlInput.isNotBlank(),
                    onClick = {
                        busy = true
                        val url = urlInput.trim()
                        scope.launch {
                            val code = runCatching {
                                UserScriptManager.fetchScriptText(url)
                            }.getOrNull()
                            busy = false
                            if (code == null) {
                                toast("Could not download script")
                            } else {
                                showAddByUrl = false
                                urlInput = ""
                                pendingInstall = code to url
                            }
                        }
                    }
                ) { Text(if (busy) "Downloading…" else "Review") }
            },
            dismissButton = {
                TextButton(onClick = { showAddByUrl = false }) { Text("Cancel") }
            }
        )
    }

    pendingInstall?.let { (code, sourceUrl) ->
        val metadata = remember(code) { UserScriptMetadataParser.parse(code) }
        InstallConfirmDialog(
            metadata = metadata,
            sourceUrl = sourceUrl,
            confirmEnabled = !busy,
            onConfirm = {
                busy = true
                scope.launch {
                    runCatching { UserScriptManager.install(code, sourceUrl) }
                        .onSuccess { toast("Installed ${metadata.name}") }
                        .onFailure { toast("Install failed: ${it.message}") }
                    busy = false
                    pendingInstall = null
                }
            },
            onDismiss = { pendingInstall = null }
        )
    }

    pendingDelete?.let { script ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete script?") },
            text = {
                Text(
                    "\"${script.name}\" and its stored GM values will be removed."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch { UserScriptManager.delete(script) }
                    pendingDelete = null
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel") }
            }
        )
    }

    editorCode?.let { initialCode ->
        UserScriptEditorDialog(
            title = if (editing == null) "New user script" else "Edit ${editing?.name}",
            initialCode = initialCode,
            busy = busy,
            onSave = { code ->
                busy = true
                scope.launch {
                    val existing = editing
                    runCatching {
                        if (existing == null) UserScriptManager.install(code)
                        else UserScriptManager.saveEdit(existing, code)
                    }.onSuccess { toast("Script saved") }
                        .onFailure { toast("Save failed: ${it.message}") }
                    busy = false
                    editorCode = null
                    editing = null
                }
            },
            onDismiss = {
                editorCode = null
                editing = null
            }
        )
    }
}

@Composable
private fun UserScriptRow(
    script: UserScriptEntity,
    metadata: UserScriptMetadata,
    masterEnabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val requestsCookies = metadata.grants.any {
        it.equals("GM_cookie", ignoreCase = true) || it.equals("GM.cookie", ignoreCase = true)
    }
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = script.name,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = listOfNotNull(
                        metadata.version.takeIf { it.isNotBlank() }?.let { "v$it" },
                        metadata.author.takeIf { it.isNotBlank() },
                        if (script.sourceUrl.isNotBlank()) "from URL" else "local"
                    ).joinToString(" · ")
                    Text(
                        text = subtitle,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = script.enabled,
                    enabled = masterEnabled,
                    onCheckedChange = onToggle
                )
            }
            if (metadata.description.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = metadata.description,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val runsOn = (metadata.matches + metadata.includes)
                .ifEmpty { listOf("all sites") }
                .joinToString(", ")
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Runs on: $runsOn",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (requestsCookies) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "⚠ Can access cookies (GM_cookie), including login sessions",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.error
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Edit")
                }
                TextButton(onClick = onDelete) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun InstallConfirmDialog(
    metadata: UserScriptMetadata,
    sourceUrl: String,
    confirmEnabled: Boolean = true,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val requestsCookies = metadata.grants.any {
        it.equals("GM_cookie", ignoreCase = true) || it.equals("GM.cookie", ignoreCase = true)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Install \"${metadata.name}\"?") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (metadata.description.isNotBlank()) {
                    Text(metadata.description, fontSize = 13.sp)
                    Spacer(Modifier.height(10.dp))
                }
                ConfirmLine("Source", sourceUrl)
                if (metadata.version.isNotBlank()) ConfirmLine("Version", metadata.version)
                if (metadata.author.isNotBlank()) ConfirmLine("Author", metadata.author)
                ConfirmLine(
                    "Runs on",
                    (metadata.matches + metadata.includes)
                        .ifEmpty { listOf("all sites") }
                        .joinToString("\n")
                )
                if (metadata.excludes.isNotEmpty() || metadata.excludeMatches.isNotEmpty()) {
                    ConfirmLine(
                        "Excluded",
                        (metadata.excludes + metadata.excludeMatches).joinToString("\n")
                    )
                }
                ConfirmLine(
                    "Permissions",
                    metadata.grants.ifEmpty { listOf("none declared") }.joinToString(", ")
                )
                if (metadata.connects.isNotEmpty()) {
                    ConfirmLine("Connects to", metadata.connects.joinToString(", "))
                }
                if (metadata.requires.isNotEmpty()) {
                    ConfirmLine("Loads libraries", metadata.requires.joinToString("\n"))
                }
                if (requestsCookies) {
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text(
                            "⚠ This script requests GM_cookie. It can read, set, and " +
                                "delete cookies — including login session cookies — " +
                                "after you approve it on each site. Only install it " +
                                "if you fully trust the source.",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = confirmEnabled) { Text("Install") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
private fun ConfirmLine(label: String, value: String) {
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    Text(text = value, fontSize = 13.sp)
    Spacer(Modifier.height(8.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UserScriptEditorDialog(
    title: String,
    initialCode: String,
    busy: Boolean,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var code by remember(initialCode) { mutableStateOf(initialCode) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                textStyle = LocalTextStyle.current.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 280.dp, max = 460.dp)
            )
        },
        confirmButton = {
            TextButton(
                enabled = !busy && code.isNotBlank(),
                onClick = { onSave(code) }
            ) { Text(if (busy) "Saving…" else "Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
