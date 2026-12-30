package com.unoone.agent.ui.screens
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.unoone.agent.privacy.OfflineOnly
import com.unoone.agent.research.PublicResearch

/** The topic is explicitly entered, never harvested from a conversation, email or memory. */
@Composable internal fun ResearchSheet(onClose:()->Unit, onCommand:(String)->Unit) {
    val context=LocalContext.current
    var topic by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val q=topic.trim()
    val online=!OfflineOnly.isOn(context)
    val ready=online && PublicResearch.schedulable("research $q")
    // Use the current window rather than a second modal window with its own focus/IME loop.
    androidx.activity.compose.BackHandler(onBack=onClose)
    Column(Modifier.widthIn(max=640.dp).fillMaxSize().padding(horizontal=20.dp)) {
        Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically) {
            Text("Research", Modifier.weight(1f), style=MaterialTheme.typography.headlineSmall)
            TextButton(onClick=onClose){ Text("Close") }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(topic,{topic=it.take(100);notice=""},Modifier.fillMaxWidth(),singleLine=true,label={Text("Public topic")},placeholder={Text("For example, ISRO")})
            Text(when {
                !online -> "Offline only is on. No search will run."
                q.isNotEmpty() && !ready -> "Use a public topic without personal details or actions."
                else -> "Get dated headlines from Google News and background from Wikipedia. Your topic goes to those sites, not to a cloud AI."
            },style=MaterialTheme.typography.bodyMedium)
            Button({onCommand("research $q")}, Modifier.fillMaxWidth(),enabled=ready) { Text("Make a briefing") }
            OutlinedButton({onCommand("every morning at 8 am latest updates on $q")}, Modifier.fillMaxWidth(),enabled=ready) { Text("Daily headlines · 8 AM") }
            Text("The daily check starts only after you say “save it”.",style=MaterialTheme.typography.bodySmall)
            TextButton({notice=PublicTab.open(context,q)},enabled=ready){Text("Browse in Chrome instead")}
            if(notice.isNotBlank()) Text(notice)
        }
    }
}
