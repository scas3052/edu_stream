package org.edustream.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.edustream.app.BuildConfig
import org.edustream.app.data.mock.MockBackend

/** How the app talks to the organisation's video API. Editable in Settings > Developer options. */
@Serializable
data class ApiConfig(
    val baseUrl: String = BuildConfig.DEFAULT_API_BASE_URL,
    val listPath: String = BuildConfig.DEFAULT_LIST_PATH,
    val detailPath: String = BuildConfig.DEFAULT_DETAIL_PATH,
    val keyHeader: String = BuildConfig.DEFAULT_KEY_HEADER,
    val keyPrefix: String = BuildConfig.DEFAULT_KEY_PREFIX,
    val keyQueryParam: String = BuildConfig.DEFAULT_KEY_QUERY_PARAM,
    /** Also send the key with video / image requests to other servers (only if your media server needs it). */
    val sendKeyToMediaHosts: Boolean = false,
    /** Query parameter used for "start at" share links (t=83). */
    val shareTimeParam: String = "t",
)

class BoolSetting(private val prefs: SharedPreferences, private val key: String, default: Boolean) {
    private val state = MutableStateFlow(prefs.getBoolean(key, default))
    val flow: StateFlow<Boolean> = state.asStateFlow()
    val value: Boolean get() = state.value
    fun set(v: Boolean) {
        state.value = v
        prefs.edit().putBoolean(key, v).apply()
    }
}

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _apiConfig = MutableStateFlow(loadConfig())
    val apiConfig: StateFlow<ApiConfig> = _apiConfig.asStateFlow()

    /** Demo mode: the built-in mock backend (with simulated ads) instead of a real API. On by default until an API is set. */
    val demoMode = BoolSetting(prefs, "demo_mode", _apiConfig.value.baseUrl.isBlank())
    val autoplay = BoolSetting(prefs, "autoplay", true)
    val captionsOn = BoolSetting(prefs, "captions_on", false)
    val pictureInPicture = BoolSetting(prefs, "pip", true)
    val backgroundPlay = BoolSetting(prefs, "background_play", true)
    /** Partner demo only: lets the YouTube embed keep playing with a media notification. Off unless YouTube has approved the trial. */
    val partnerBackgroundDemo = BoolSetting(prefs, "partner_bg_demo", false)
    val developerOptions = BoolSetting(prefs, "developer_options", BuildConfig.DEBUG)

    private val _captionLanguage = MutableStateFlow(prefs.getString("caption_lang", "en") ?: "en")
    val captionLanguage: StateFlow<String> = _captionLanguage.asStateFlow()

    fun setCaptionLanguage(lang: String) {
        _captionLanguage.value = lang
        prefs.edit().putString("caption_lang", lang).apply()
    }

    fun setApiConfig(config: ApiConfig) {
        _apiConfig.value = config
        prefs.edit().putString("api_config", json.encodeToString(ApiConfig.serializer(), config)).apply()
    }

    /** The configuration actually in use (demo mode or no API set -> the mock backend). */
    fun effectiveConfig(): ApiConfig =
        if (demoMode.value || _apiConfig.value.baseUrl.isBlank()) MockBackend.DEMO_CONFIG else _apiConfig.value

    val usingDemo: Boolean get() = demoMode.value || _apiConfig.value.baseUrl.isBlank()

    private fun loadConfig(): ApiConfig = prefs.getString("api_config", null)?.let {
        try {
            json.decodeFromString(ApiConfig.serializer(), it)
        } catch (_: Exception) {
            null
        }
    } ?: ApiConfig()
}
