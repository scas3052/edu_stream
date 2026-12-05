package org.edustream.app.ui.onboarding

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import org.edustream.app.AppGraph
import org.edustream.app.data.ApiError
import org.edustream.app.data.ApiResult
import org.edustream.app.data.message
import org.edustream.app.data.mock.MockBackend
import org.edustream.app.data.title
import org.edustream.app.ui.LocalGraph
import org.edustream.app.ui.common.Logo

class KeyEntryViewModel(private val graph: AppGraph) : ViewModel() {
    var key by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<ApiError?>(null)
        private set

    fun submit(onSuccess: () -> Unit) {
        val candidate = key.trim()
        if (candidate.isEmpty() || busy) return
        busy = true
        error = null
        viewModelScope.launch {
            when (val r = graph.api.catalog(keyOverride = candidate)) {
                is ApiResult.Ok -> if (r.value.isEmpty()) {
                    error = ApiError.NoAccess
                } else {
                    graph.secureKeys.save(candidate)
                    graph.repository.setCatalog(r.value)
                    onSuccess()
                }
                is ApiResult.Err -> error = r.error
            }
            busy = false
        }
    }
}

@Composable
fun KeyEntryScreen(changing: Boolean, onBack: () -> Unit, onDone: () -> Unit) {
    val graph = LocalGraph.current
    val vm: KeyEntryViewModel = viewModel { KeyEntryViewModel(graph) }
    val demo = graph.settings.usingDemo

    Column(
        Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (changing) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
        } else {
            Spacer(Modifier.height(32.dp))
        }
        Logo()
        Text(if (changing) "Change your key" else "Welcome", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Enter the API key your teacher gave you. It decides which lessons you can watch and is stored encrypted on this device.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = vm.key,
            onValueChange = { vm.key = it },
            label = { Text("API key") },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { vm.submit(onDone) }),
            isError = vm.error != null,
            modifier = Modifier.fillMaxWidth(),
        )
        vm.error?.let { e ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(Modifier.padding(16.dp)) {
                    Text(e.title(), fontWeight = FontWeight.SemiBold)
                    Text(e.message(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Button(onClick = { vm.submit(onDone) }, enabled = vm.key.isNotBlank() && !vm.busy, modifier = Modifier.fillMaxWidth().height(48.dp)) {
            if (vm.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Text("Continue")
        }
        if (demo) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Science, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                        Spacer(Modifier.width(8.dp))
                        Text("Demo mode", fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        "No school server is configured, so the app uses its built-in demo backend - which, like the real one, sends ads. Tap a key to try it:",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    MockBackend.DEMO_KEYS.forEach { k ->
                        Column {
                            AssistChip(onClick = { vm.key = k.key }, label = { Text(k.key, fontFamily = FontFamily.Monospace) })
                            Text(k.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
