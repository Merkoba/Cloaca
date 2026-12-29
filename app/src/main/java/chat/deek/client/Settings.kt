package chat.deek.client

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** When GIFs and other pictures without a thumbnail load by themselves. */
enum class FullSize(val label: String) { ALWAYS("Always"), WIFI("On Wi-Fi only"), TAP("Only when I tap") }

data class Settings(val fullSize: FullSize = FullSize.WIFI, val dataSaver: Boolean = false) {
    /** Whether a picture may be downloaded without being tapped. [big] means there is no small version of it. */
    fun loadsAlone(big: Boolean, metered: Boolean): Boolean = when {
        dataSaver && metered -> false
        !big || fullSize == FullSize.ALWAYS -> true
        else -> fullSize == FullSize.WIFI && !metered
    }

    fun save(prefs: SharedPreferences) = prefs.edit().putString("fullSize", fullSize.name).putBoolean("dataSaver", dataSaver).apply()

    companion object {
        fun load(prefs: SharedPreferences) = Settings(
            FullSize.entries.firstOrNull { it.name == prefs.getString("fullSize", null) } ?: FullSize.WIFI,
            prefs.getBoolean("dataSaver", false),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(vm: ChatViewModel, onClose: () -> Unit) = ModalBottomSheet(onClose, containerColor = Surface1) {
    val s = vm.settings

    Column(Modifier.padding(start = 20.dp, end = 20.dp, bottom = 32.dp)) {
        Text("Settings", style = MaterialTheme.typography.titleLarge)
        Text(if (vm.metered) "You're on mobile data now" else "You're on Wi-Fi now", color = Muted)
        Text("Load GIFs by themselves", Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleMedium)
        Text("Also WebP and other pictures the site has no small version of", color = Muted, style = MaterialTheme.typography.bodySmall)

        FullSize.entries.forEach { option ->
            Row(
                Modifier.fillMaxWidth().selectable(s.fullSize == option, role = Role.RadioButton) { vm.change(s.copy(fullSize = option)) }.padding(vertical = 10.dp),
                Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
            ) { RadioButton(s.fullSize == option, null); Text(option.label) }
        }

        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).toggleable(s.dataSaver, role = Role.Switch) { vm.change(s.copy(dataSaver = it)) }.padding(vertical = 8.dp),
            Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Data saver", style = MaterialTheme.typography.titleMedium)
                Text("On mobile data, no pictures load by themselves. Tap one to load it.", color = Muted, style = MaterialTheme.typography.bodySmall)
            }

            Switch(s.dataSaver, null)
        }
    }
}
