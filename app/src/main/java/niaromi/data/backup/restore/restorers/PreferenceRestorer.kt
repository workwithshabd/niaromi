package niaromi.data.backup.restore.restorers

import android.content.Context
import android.util.Log
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.source.sourcePreferences
import niaromi.core.common.preference.AndroidPreferenceStore
import niaromi.core.common.preference.PreferenceStore
import niaromi.core.common.preference.plusAssign
import niaromi.data.backup.create.BackupCreateWorker
import niaromi.data.backup.models.BackupCategory
import niaromi.data.backup.models.BackupPreference
import niaromi.data.backup.models.BackupSourcePreferences
import niaromi.data.backup.models.BooleanPreferenceValue
import niaromi.data.backup.models.FloatPreferenceValue
import niaromi.data.backup.models.IntPreferenceValue
import niaromi.data.backup.models.LongPreferenceValue
import niaromi.data.backup.models.StringPreferenceValue
import niaromi.data.backup.models.StringSetPreferenceValue
import niaromi.data.library.LibraryUpdateWorker
import niaromi.domain.category.interactor.GetCategories
import niaromi.domain.category.model.Category
import niaromi.domain.download.service.DownloadPreferences
import niaromi.domain.library.service.LibraryPreferences

@Inject
class PreferenceRestorer(
    private val context: Context,
    private val getCategories: GetCategories,
    private val preferenceStore: PreferenceStore,
) {
    suspend fun restoreApp(
        preferences: List<BackupPreference>,
        backupCategories: List<BackupCategory>?,
    ) {
        restorePreferences(
            preferences,
            preferenceStore,
            backupCategories,
        )

        LibraryUpdateWorker.setupTask(context)
        BackupCreateWorker.setupTask(context)
    }

    suspend fun restoreSource(preferences: List<BackupSourcePreferences>) {
        preferences.forEach {
            val sourcePrefs = AndroidPreferenceStore(sourcePreferences(it.sourceKey))
            restorePreferences(it.prefs, sourcePrefs)
        }
    }

    fun restoreWatchData(preferences: List<BackupSourcePreferences>) {
        preferences.forEach { entry ->
            if (entry.sourceKey !in WATCH_PREF_NAMES) return@forEach
            val target = context.getSharedPreferences(entry.sourceKey, Context.MODE_PRIVATE).edit()
            entry.prefs.forEach { (key, value) ->
                when (value) {
                    is IntPreferenceValue -> target.putInt(key, value.value)
                    is LongPreferenceValue -> target.putLong(key, value.value)
                    is FloatPreferenceValue -> target.putFloat(key, value.value)
                    is StringPreferenceValue -> target.putString(key, value.value)
                    is BooleanPreferenceValue -> target.putBoolean(key, value.value)
                    is StringSetPreferenceValue -> target.putStringSet(key, value.value)
                }
            }
            target.apply()
        }
    }

    companion object {
        private val WATCH_PREF_NAMES = setOf("watch", "watch_library", "watch_later", "watch_info", "watch_episodes")
    }

    private suspend fun restorePreferences(
        toRestore: List<BackupPreference>,
        preferenceStore: PreferenceStore,
        backupCategories: List<BackupCategory>? = null,
    ) {
        val allCategories = if (backupCategories != null) getCategories.await() else emptyList()
        val categoriesByName = allCategories.associateBy { it.name }
        val backupCategoriesById = backupCategories?.associateBy { it.id.toString() }.orEmpty()
        val prefs = preferenceStore.getAll()
        toRestore.forEach { (key, value) ->
            try {
                when (value) {
                    is IntPreferenceValue -> {
                        if (prefs[key] is Int?) {
                            val newValue = if (key == LibraryPreferences.DEFAULT_CATEGORY_PREF_KEY) {
                                backupCategoriesById[value.value.toString()]
                                    ?.let { categoriesByName[it.name]?.id?.toInt() }
                            } else {
                                value.value
                            }

                            newValue?.let { preferenceStore.getInt(key).set(it) }
                        }
                    }
                    is LongPreferenceValue -> {
                        if (prefs[key] is Long?) {
                            preferenceStore.getLong(key).set(value.value)
                        }
                    }
                    is FloatPreferenceValue -> {
                        if (prefs[key] is Float?) {
                            preferenceStore.getFloat(key).set(value.value)
                        }
                    }
                    is StringPreferenceValue -> {
                        if (prefs[key] is String?) {
                            preferenceStore.getString(key).set(value.value)
                        }
                    }
                    is BooleanPreferenceValue -> {
                        if (prefs[key] is Boolean?) {
                            preferenceStore.getBoolean(key).set(value.value)
                        }
                    }
                    is StringSetPreferenceValue -> {
                        if (prefs[key] is Set<*>?) {
                            val restored = restoreCategoriesPreference(
                                key,
                                value.value,
                                preferenceStore,
                                backupCategoriesById,
                                categoriesByName,
                            )
                            if (!restored) preferenceStore.getStringSet(key).set(value.value)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("PreferenceRestorer", "Failed to restore preference <$key>", e)
            }
        }
    }

    private fun restoreCategoriesPreference(
        key: String,
        value: Set<String>,
        preferenceStore: PreferenceStore,
        backupCategoriesById: Map<String, BackupCategory>,
        categoriesByName: Map<String, Category>,
    ): Boolean {
        val categoryPreferences = LibraryPreferences.categoryPreferenceKeys + DownloadPreferences.categoryPreferenceKeys
        if (key !in categoryPreferences) return false

        val ids = value.mapNotNull {
            backupCategoriesById[it]?.name?.let { name ->
                categoriesByName[name]?.id?.toString()
            }
        }

        if (ids.isNotEmpty()) {
            preferenceStore.getStringSet(key) += ids
        }
        return true
    }
}
