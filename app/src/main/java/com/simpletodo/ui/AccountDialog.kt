package com.simpletodo.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.simpletodo.AppGraph
import com.simpletodo.sync.CloudConfig
import com.simpletodo.sync.CloudUser
import com.simpletodo.sync.DeviceLinks
import com.simpletodo.sync.LinkResult
import com.simpletodo.sync.LinkedDevice
import com.simpletodo.sync.SignInProblem
import com.simpletodo.sync.SyncStatus
import com.simpletodo.ui.theme.TodoAccents
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * "Sync & devices": the optional account, in one sheet.
 *
 * Signed out, it is a single offer that can be turned down. Signed in, it is where a PC is
 * connected (by typing the code the PC shows), where connected PCs are listed and removed, and
 * where the account is signed out of or deleted.
 */
@Composable
fun AccountDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cloud = remember(context) { AppGraph.get(context).cloud }
    LaunchedEffect(Unit) {
        cloud.prepare()
        cloud.syncNow()
    }
    val account by cloud.account.collectAsState()
    val scope = rememberCoroutineScope()

    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun withActivity(block: suspend (Activity) -> Unit) {
        val activity = context.findActivity() ?: return
        busy = true
        problem = null
        scope.launch {
            try {
                block(activity)
            } catch (e: SignInProblem) {
                // An empty message is the user closing Google's picker: nothing to say about that.
                problem = e.message?.ifEmpty { null }
            } finally {
                busy = false
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .padding(horizontal = 20.dp, vertical = 24.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 22.dp),
            ) {
                val user = account.user
                if (user == null) {
                    SignedOut(
                        busy = busy,
                        problem = problem,
                        onSignIn = { withActivity { cloud.signIn(it) } },
                        onDismiss = onDismiss,
                    )
                } else {
                    SignedIn(
                        user = user,
                        busy = busy,
                        problem = problem,
                        onSignOut = { confirmSignOut = true },
                        onDelete = { confirmDelete = true },
                        onDismiss = onDismiss,
                    )
                }
            }
        }
    }

    if (confirmSignOut) {
        ConfirmDialog(
            title = "Sign out?",
            message = "Your lists stay on this phone, but stop syncing with your PC until you sign in again.",
            confirmLabel = "Sign out",
            onDismiss = { confirmSignOut = false },
            onConfirm = {
                confirmSignOut = false
                scope.launch { cloud.signOut() }
            },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "Delete account?",
            message = "This deletes your lists from the cloud and disconnects every PC. The lists on " +
                "this phone stay. It can't be undone.",
            confirmLabel = "Delete",
            destructive = true,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                withActivity { cloud.deleteAccount(it) }
            },
        )
    }
}

@Composable
private fun SignedOut(
    busy: Boolean,
    problem: String?,
    onSignIn: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        CatMascot(pose = CatPose.Jump, size = 96.dp)
    }
    Spacer(Modifier.height(12.dp))
    Text(
        text = "Sync with your PC",
        style = MaterialTheme.typography.headlineSmall,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "Sign in to keep your lists in step with the TodoWidget app on your computer, " +
            "with lists right on your desktop.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Text(
        text = "It's optional. Without an account, nothing leaves this phone.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(20.dp))
    Button(
        onClick = onSignIn,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(48.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Text("Continue with Google")
        }
    }
    ProblemText(problem)
    Spacer(Modifier.height(4.dp))
    TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("Not now") }
}

@Composable
private fun SignedIn(
    user: CloudUser,
    busy: Boolean,
    problem: String?,
    onSignOut: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val cloud = remember(context) { AppGraph.get(context).cloud }
    val status by cloud.engine.status.collectAsState()
    val devices by remember(user.uid) { cloud.links.devices() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var unlinkTarget by remember { mutableStateOf<LinkedDevice?>(null) }

    Row(verticalAlignment = Alignment.CenterVertically) {
        val label = (user.name ?: user.email ?: "?").trim().firstOrNull()?.uppercaseChar() ?: '?'
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(TodoAccents.colorAt(0)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label.toString(),
                style = MaterialTheme.typography.titleMedium,
                color = TodoAccents.onAccent,
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = user.name ?: "Signed in",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
            )
            if (user.email != null) {
                Text(
                    text = user.email,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }

    Spacer(Modifier.height(14.dp))
    StatusRow(status = status, onSyncNow = { cloud.syncNow() })

    Spacer(Modifier.height(14.dp))
    HorizontalDivider()
    Spacer(Modifier.height(14.dp))

    Text("Your PCs", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(6.dp))
    when (val list = devices) {
        null -> Text(
            text = "Checking…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        else -> if (list.isEmpty()) {
            Text(
                text = "No PC connected yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            list.forEach { device -> DeviceRow(device, onRemove = { unlinkTarget = device }) }
        }
    }

    Spacer(Modifier.height(16.dp))
    ConnectPc()

    Spacer(Modifier.height(16.dp))
    HorizontalDivider()
    ProblemText(problem)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onSignOut, enabled = !busy) { Text("Sign out") }
        TextButton(onClick = onDelete, enabled = !busy) {
            Text("Delete account", color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.weight(1f))
        if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        TextButton(onClick = onDismiss) { Text("Done") }
    }

    val target = unlinkTarget
    if (target != null) {
        ConfirmDialog(
            title = "Remove ${target.name}?",
            message = "It stops showing your lists straight away. You can connect it again with a new code.",
            confirmLabel = "Remove",
            destructive = true,
            onDismiss = { unlinkTarget = null },
            onConfirm = {
                unlinkTarget = null
                scope.launch { runCatching { cloud.links.unlink(target.id) } }
            },
        )
    }
}

@Composable
private fun StatusRow(status: SyncStatus, onSyncNow: () -> Unit) {
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }
    val (icon, text) = when (status) {
        SyncStatus.Off -> Icons.Rounded.Sync to "Starting sync…"
        SyncStatus.Syncing -> Icons.Rounded.Sync to "Syncing…"
        is SyncStatus.Synced -> Icons.Rounded.CloudDone to "Synced ${ago(status.at, now)}"
        is SyncStatus.Offline -> Icons.Rounded.CloudOff to "Offline. Changes sync when you're back online."
        is SyncStatus.Failed -> Icons.Rounded.ErrorOutline to status.message
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (status is SyncStatus.Failed) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onSyncNow, enabled = status != SyncStatus.Syncing) { Text("Sync now") }
    }
}

private fun ago(at: Long, now: Long): String =
    if (now - at < DateUtils.MINUTE_IN_MILLIS) {
        "just now"
    } else {
        DateUtils.getRelativeTimeSpanString(at, now, DateUtils.MINUTE_IN_MILLIS).toString().lowercase()
    }

@Composable
private fun DeviceRow(device: LinkedDevice, onRemove: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Computer,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(device.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            if (device.linkedAt > 0) {
                Text(
                    text = "Connected " + DateUtils.formatDateTime(
                        null,
                        device.linkedAt,
                        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onRemove) {
            Icon(Icons.Rounded.Close, contentDescription = "Remove ${device.name}")
        }
    }
}

/** The code field. The PC shows the code; it is typed here, never the other way round. */
@Composable
private fun ConnectPc() {
    val context = LocalContext.current
    val cloud = remember(context) { AppGraph.get(context).cloud }
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LinkResult?>(null) }
    val complete = DeviceLinks.normaliseCode(code) != null

    fun connect() {
        if (!complete || working) return
        working = true
        result = null
        scope.launch {
            val outcome = cloud.links.link(code)
            result = outcome
            working = false
            if (outcome is LinkResult.Linked) {
                code = ""
                // So the PC has the lists the moment it switches over, not at the next edit.
                cloud.syncNow()
            }
        }
    }

    Text("Connect a PC", style = MaterialTheme.typography.titleSmall)
    Spacer(Modifier.height(4.dp))
    Text(
        text = "Open TodoWidget on your PC. It shows a code; type it here.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(10.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = code,
            onValueChange = { raw ->
                code = raw.uppercase().filter { it.isLetterOrDigit() }.take(DeviceLinks.CODE_LENGTH)
                result = null
            },
            modifier = Modifier.weight(1f),
            singleLine = true,
            shape = MaterialTheme.shapes.small,
            placeholder = { Text("K7M2-QX9P", fontFamily = FontFamily.Monospace) },
            textStyle = MaterialTheme.typography.titleMedium.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
            ),
            visualTransformation = CodeTransformation,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
                autoCorrectEnabled = false,
                imeAction = ImeAction.Go,
            ),
            keyboardActions = KeyboardActions(onGo = { connect() }),
        )
        Button(onClick = { connect() }, enabled = complete && !working) {
            if (working) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
            } else {
                Text("Connect")
            }
        }
    }
    when (val r = result) {
        is LinkResult.Linked -> {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Connected ${r.deviceName}. Your lists will appear on it in a moment.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        is LinkResult.Refused -> ProblemText(r.message)
        null -> Unit
    }
    TextButton(
        onClick = { openLink(context, CloudConfig.DESKTOP_DOWNLOAD_URL) },
        modifier = Modifier.padding(top = 2.dp),
    ) { Text("Get the PC app") }
}

@Composable
private fun ProblemText(message: String?) {
    if (message.isNullOrEmpty()) return
    Spacer(Modifier.height(8.dp))
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

/** Shows `K7M2QX9P` as `K7M2-QX9P` without the dash being part of what is typed. */
private object CodeTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val shown = if (raw.length > 4) raw.substring(0, 4) + "-" + raw.substring(4) else raw
        return TransformedText(
            AnnotatedString(shown),
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = if (offset > 4) offset + 1 else offset
                override fun transformedToOriginal(offset: Int) = if (offset > 4) offset - 1 else offset
            },
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
