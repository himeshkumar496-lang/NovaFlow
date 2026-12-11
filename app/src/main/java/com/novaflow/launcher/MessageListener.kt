package com.novaflow.launcher

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

internal data class MessageAlert(val key: String, val pkg: String, val app: String, val title: String, val body: String, val action: Notification.Action?)

class MessageListener : NotificationListenerService() {
    companion object { internal val counts = mutableStateOf<Map<String,Int>>(emptyMap()); internal val messages = mutableStateOf<List<MessageAlert>>(emptyList()) }
    override fun onListenerConnected() { refresh() }
    override fun onNotificationPosted(sbn: StatusBarNotification) { refresh() }
    override fun onNotificationRemoved(sbn: StatusBarNotification) { refresh() }
    override fun onListenerDisconnected() { counts.value=emptyMap(); messages.value = emptyList(); super.onListenerDisconnected() }
    override fun onDestroy() { counts.value=emptyMap(); messages.value = emptyList(); super.onDestroy() }
    private fun refresh() {
        counts.value=runCatching { activeNotifications.orEmpty().filter { it.notification.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT) == 0 }.groupingBy { it.packageName }.eachCount() }.getOrDefault(emptyMap())
        messages.value = runCatching { activeNotifications.orEmpty().sortedByDescending { it.postTime }.mapNotNull { sbn ->
            val n = sbn.notification
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return@mapNotNull null
            if (n.category != Notification.CATEGORY_MESSAGE && n.extras.getString(Notification.EXTRA_TEMPLATE)?.contains("MessagingStyle") != true) return@mapNotNull null
            val body = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return@mapNotNull null
            val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
           val action = n.actions?.firstOrNull { a ->
    android.os.Build.VERSION.SDK_INT >= 28 &&
    a.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY &&
    a.remoteInputs?.any { it.allowFreeFormInput } == true
}
            MessageAlert(sbn.key, sbn.packageName, app, n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(), body, action)
        }.take(30) }.getOrDefault(emptyList())
    }
}

private fun reply(context: Context, alert: MessageAlert, text: String): Boolean = runCatching {
    val current = MessageListener.messages.value.firstOrNull { it.key == alert.key } ?: return false
    val action = current.action ?: return false
    val input = action.remoteInputs.firstOrNull { it.allowFreeFormInput } ?: return false
    val intent = Intent()
    RemoteInput.addResultsToIntent(arrayOf(input), intent, Bundle().apply { putCharSequence(input.resultKey, text) })
    action.actionIntent.send(context, 0, intent)
    true
}.getOrDefault(false)

private fun messageGlass(opacity: Float, radius: Int = 26): Modifier {
    val shape = RoundedCornerShape(radius.dp)
    return Modifier.clip(shape).background(Brush.verticalGradient(listOf(
        Color.White.copy(alpha = opacity.coerceIn(.05f,.45f)),
        Color(0xFF101A30).copy(alpha = .42f)
    ))).border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha=.55f), Color.White.copy(alpha=.08f), Color.White.copy(alpha=.24f))), shape)
}

@Composable internal fun MessageHub(opacity: Float, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val blocked = context.getSharedPreferences("nova",Context.MODE_PRIVATE).getStringSet("blockedNotifications",emptySet()).orEmpty()
    val alerts = MessageListener.messages.value.filterNot { it.pkg in blocked }
    val hide = context.getSharedPreferences("nova",Context.MODE_PRIVATE).getBoolean("hidePreviews",false)
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom=20.dp)) {
        item { Column(messageGlass(opacity).fillMaxWidth().padding(16.dp)) {
            Text("${alerts.size} active messages", style=MaterialTheme.typography.titleMedium)
            Text("Notification previews only · Replies go through the original app", style=MaterialTheme.typography.bodySmall, color=Color.White.copy(alpha=.8f))
        } }
        if (alerts.isEmpty()) item { Text("No active message notifications.", modifier=messageGlass(opacity).fillMaxWidth().padding(20.dp)) }
        items(alerts, key = { it.key }) { alert ->
            var draft by remember(alert.key) { mutableStateOf("") }
            var status by remember(alert.key) { mutableStateOf("") }
            Column(messageGlass(opacity).fillMaxWidth().padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment=Alignment.CenterVertically, horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    Box(messageGlass(opacity, 16).size(42.dp), contentAlignment=Alignment.Center) { Text(alert.app.take(1).uppercase()) }
                    Column(Modifier.weight(1f)) {
                        Text(alert.app, style = MaterialTheme.typography.labelMedium, color=Color.White.copy(alpha=.8f))
                        Text(if(hide) "New message" else alert.title, style = MaterialTheme.typography.titleMedium)
                    }
                }
                Text(if(hide) "Message preview hidden" else alert.body, modifier=messageGlass(opacity,20).fillMaxWidth().padding(14.dp))
                if (alert.action != null) {
                    OutlinedTextField(draft, { draft = it; status = "" }, placeholder = { Text("Type a reply…") }, modifier = Modifier.fillMaxWidth(), shape=RoundedCornerShape(24.dp), maxLines=4,
                        colors=OutlinedTextFieldDefaults.colors(focusedContainerColor=Color.White.copy(alpha=.12f), unfocusedContainerColor=Color.White.copy(alpha=.06f), focusedBorderColor=Color.White.copy(alpha=.65f), unfocusedBorderColor=Color.White.copy(alpha=.22f)))
                    Button(enabled = draft.isNotBlank(), modifier=messageGlass(opacity,24).align(Alignment.End), shape=RoundedCornerShape(24.dp), colors=ButtonDefaults.buttonColors(containerColor=Color.Transparent, contentColor=Color.White, disabledContainerColor=Color.Transparent), onClick = {
                        if (reply(context, alert, draft.trim())) { draft = ""; status = "Reply submitted to app" } else status = "Reply unavailable; open the original app"
                    }) { Text("Send reply  ↑") }
                } else Text("Direct reply unavailable for this notification", style=MaterialTheme.typography.bodySmall)
                if (status.isNotEmpty()) Text(status, style=MaterialTheme.typography.bodySmall)
            }
        }
    }
}
