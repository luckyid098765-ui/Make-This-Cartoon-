package com.example.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.studioDataStore: DataStore<Preferences> by preferencesDataStore(name = "ai_master_settings")

data class BackendSettings(
    val backendBaseUrl: String = BuildConfig.DEFAULT_BACKEND_URL,
    val selectedProviderId: String = "",
    val selectedModelId: String = "",
    val activeJobId: String = ""
)

class AppSettingsDataStore(private val context: Context) {
    private object Keys {
        val BACKEND_BASE_URL = stringPreferencesKey("backend_base_url")
        val SELECTED_PROVIDER = stringPreferencesKey("selected_provider")
        val SELECTED_MODEL = stringPreferencesKey("selected_model")
        val ACTIVE_JOB_ID = stringPreferencesKey("active_job_id")
    }

    val settingsFlow: Flow<BackendSettings> = context.studioDataStore.data.map { prefs ->
        BackendSettings(
            backendBaseUrl = prefs[Keys.BACKEND_BASE_URL]?.takeIf { it.isNotBlank() }
                ?: BuildConfig.DEFAULT_BACKEND_URL,
            selectedProviderId = prefs[Keys.SELECTED_PROVIDER].orEmpty(),
            selectedModelId = prefs[Keys.SELECTED_MODEL].orEmpty(),
            activeJobId = prefs[Keys.ACTIVE_JOB_ID].orEmpty()
        )
    }

    suspend fun saveSettings(
        backendBaseUrl: String,
        selectedProviderId: String,
        selectedModelId: String
    ) {
        val normalized = backendBaseUrl.trim().trimEnd('/')
        context.studioDataStore.edit { prefs ->
            prefs[Keys.BACKEND_BASE_URL] = normalized
            prefs[Keys.SELECTED_PROVIDER] = selectedProviderId.trim()
            prefs[Keys.SELECTED_MODEL] = selectedModelId.trim()
        }
    }

    suspend fun saveActiveJobId(jobId: String?) {
        context.studioDataStore.edit { prefs ->
            if (jobId.isNullOrBlank()) {
                prefs.remove(Keys.ACTIVE_JOB_ID)
            } else {
                prefs[Keys.ACTIVE_JOB_ID] = jobId
            }
        }
    }
}
