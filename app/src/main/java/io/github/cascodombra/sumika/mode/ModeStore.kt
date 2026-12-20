package io.github.cascodombra.sumika.mode

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.cascodombra.sumika.ContentMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.modeStore by preferencesDataStore(name = "mode")
private val KEY = stringPreferencesKey("content_mode")

/** Manga | Anime, saved in DataStore. Manga until the user switches. */
object ModeStore {
    fun flow(context: Context): Flow<ContentMode> =
        context.applicationContext.modeStore.data.map { ContentMode.fromKey(it[KEY]) }

    suspend fun get(context: Context): ContentMode = flow(context).first()

    suspend fun set(context: Context, mode: ContentMode) {
        context.applicationContext.modeStore.edit { it[KEY] = mode.key }
    }
}
