package niaromi.data.library

import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import logcat.LogPriority
import niaromi.app.di.AppGraph
import niaromi.app.di.appGraph
import niaromi.core.common.i18n.stringResource
import niaromi.core.common.preference.getAndSet
import niaromi.core.common.util.system.logcat
import niaromi.core.metro.metroGraph
import niaromi.data.download.DownloadManager
import niaromi.data.notification.Notifications
import niaromi.domain.category.model.Category
import niaromi.domain.chapter.interactor.FilterChaptersForDownload
import niaromi.domain.chapter.model.Chapter
import niaromi.domain.chapter.model.NoChaptersException
import niaromi.domain.library.model.LibraryManga
import niaromi.domain.library.service.LibraryPreferences
import niaromi.domain.library.service.LibraryPreferences.Companion.DEVICE_CHARGING
import niaromi.domain.library.service.LibraryPreferences.Companion.DEVICE_NETWORK_NOT_METERED
import niaromi.domain.library.service.LibraryPreferences.Companion.DEVICE_ONLY_ON_WIFI
import niaromi.domain.library.service.LibraryPreferences.Companion.MANGA_HAS_UNREAD
import niaromi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_COMPLETED
import niaromi.domain.library.service.LibraryPreferences.Companion.MANGA_NON_READ
import niaromi.domain.library.service.LibraryPreferences.Companion.MANGA_OUTSIDE_RELEASE_PERIOD
import niaromi.domain.manga.interactor.FetchInterval
import niaromi.domain.manga.interactor.GetLibraryManga
import niaromi.domain.manga.interactor.GetManga
import niaromi.domain.manga.model.Manga
import niaromi.domain.source.interactor.UpdateMangaFromRemote
import niaromi.domain.source.model.SourceNotInstalledException
import niaromi.domain.source.service.SourceManager
import niaromi.util.storage.getUriCompat
import niaromi.util.system.createFileInCacheDir
import niaromi.util.system.isConnectedToWifi
import niaromi.util.system.isRunning
import niaromi.util.system.workManager
import tachiyomi.i18n.MR
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@OptIn(ExperimentalAtomicApi::class)
class LibraryUpdateWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var sourceManager: SourceManager

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var downloadManager: DownloadManager

    @Inject private lateinit var getLibraryManga: GetLibraryManga

    @Inject private lateinit var getManga: GetManga

    @Inject private lateinit var fetchInterval: FetchInterval

    @Inject private lateinit var filterChaptersForDownload: FilterChaptersForDownload

    @Inject private lateinit var updateMangaFromRemote: UpdateMangaFromRemote

    @Inject private lateinit var notifier: LibraryUpdateNotifier

    private var mangaToUpdate: List<LibraryManga> = mutableListOf()

    override suspend fun doWork(): Result {
        graph.inject(this)

        if (tags.contains(WORK_NAME_AUTO)) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                val restrictions = libraryPreferences.autoUpdateDeviceRestrictions.get()
                if ((DEVICE_ONLY_ON_WIFI in restrictions) && !context.isConnectedToWifi()) {
                    return Result.retry()
                }
            }

            // Find a running manual worker. If exists, try again later
            if (context.workManager.isRunning(WORK_NAME_MANUAL)) {
                return Result.retry()
            }
        }

        _progressState.value = ProgressState(isRunning = true, isPreparing = true)
        libraryPreferences.lastUpdatedTimestamp.set(Clock.System.now().toEpochMilliseconds())

        val categoryId = inputData.getLong(KEY_CATEGORY, -1L)

        return withContext(Dispatchers.IO) {
            try {
                if (categoryId == -1L && !tags.contains(WORK_NAME_AUTO) &&
                    !inputData.getBoolean(KEY_IS_INTERNAL_AUTO, false) &&
                    niaromi.ui.watch.EpisodeUpdateWorker.interval(context) == -1
                ) {
                    niaromi.ui.watch.EpisodeUpdateWorker.enqueue(context)
                }
                addMangaToQueue(categoryId)
                _progressState.update {
                    it.copy(
                        isPreparing = false,
                        completed = 0,
                        total = mangaToUpdate.size,
                        newChaptersCount = 0,
                        currentTitle = null,
                    )
                }
                updateChapterList()
                Result.success()
            } catch (e: Exception) {
                if (e is CancellationException) {
                    // Assume success although cancelled
                    Result.success()
                } else {
                    logcat(LogPriority.ERROR, e)
                    Result.failure()
                }
            } finally {
                notifier.cancelProgressNotification()
                _progressState.update {
                    it.copy(
                        isRunning = false,
                        isPreparing = false,
                        currentTitle = null,
                    )
                }
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return ForegroundInfo(
            Notifications.ID_LIBRARY_PROGRESS,
            notifier.progressNotificationBuilder.build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    /**
     * Adds list of manga to be updated.
     *
     * @param categoryId the ID of the category to update, or -1 if no category specified.
     */
    private suspend fun addMangaToQueue(categoryId: Long) {
        val isManual = WORK_NAME_MANUAL in tags && !inputData.getBoolean(KEY_IS_INTERNAL_AUTO, false)
        val isContinuous = inputData.getBoolean(KEY_IS_CONTINUOUS, false)
        val libraryManga = getLibraryManga.await()

        val listToUpdate = if (categoryId != -1L) {
            libraryManga.filter { categoryId in it.categories }
        } else if (isManual) {
            libraryManga
        } else {
            val includedCategories = libraryPreferences.updateCategories.get().map { it.toLong() }
            val excludedCategories = libraryPreferences.updateCategoriesExclude.get().map { it.toLong() }

            libraryManga.filter {
                val included = includedCategories.isEmpty() || it.categories.intersect(includedCategories).isNotEmpty()
                val excluded = it.categories.intersect(excludedCategories).isNotEmpty()
                included && !excluded
            }
        }

        if (isManual) {
            mangaToUpdate = listToUpdate.sortedBy { it.manga.title }
            return
        }

        val restrictions = libraryPreferences.autoUpdateMangaRestrictions.get()
        val skippedUpdates = mutableListOf<Pair<Manga, String?>>()
        val timeZone = TimeZone.currentSystemDefault()
        val now = Clock.System.now()
        val nowMs = now.toEpochMilliseconds()
        val fetchWindowUpperBound = fetchInterval.getWindow(
            now.toLocalDateTime(timeZone).date,
            timeZone,
        ).endInclusive

        val eligibleManga = listToUpdate
            .filter {
                when {
                    it.manga.updateStrategy == UpdateStrategy.ONLY_FETCH_ONCE && it.totalChapters > 0L -> {
                        skippedUpdates.add(
                            it.manga to context.stringResource(MR.strings.skipped_reason_not_always_update),
                        )
                        false
                    }

                    MANGA_NON_COMPLETED in restrictions && it.manga.status.toInt() == SManga.COMPLETED -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_completed))
                        false
                    }

                    MANGA_HAS_UNREAD in restrictions && it.unreadCount != 0L -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_not_caught_up))
                        false
                    }

                    MANGA_NON_READ in restrictions && it.totalChapters > 0L && !it.hasStarted -> {
                        skippedUpdates.add(it.manga to context.stringResource(MR.strings.skipped_reason_not_started))
                        false
                    }

                    MANGA_OUTSIDE_RELEASE_PERIOD in restrictions &&
                        it.manga.nextUpdate.let { next -> next != null && next > fetchWindowUpperBound } -> {
                        skippedUpdates.add(
                            it.manga to context.stringResource(MR.strings.skipped_reason_not_in_release_period),
                        )
                        false
                    }

                    else -> true
                }
            }

        val lastCheckedByMangaId = libraryPreferences.getLastCheckedTimestamps()
        val latestFeedUrlsBySource = fetchLatestFeedUrlsBySource(eligibleManga)

        mangaToUpdate = SmartLibraryUpdatePlanner.planUpdates(
            candidates = eligibleManga,
            lastCheckedByMangaId = lastCheckedByMangaId,
            latestFeedUrlsBySource = latestFeedUrlsBySource,
            nowMs = nowMs,
            fetchWindowUpperBound = fetchWindowUpperBound,
            isContinuous = isContinuous,
        )

        if (skippedUpdates.isNotEmpty()) {
            // TODO: surface skipped reasons to user?
            logcat {
                skippedUpdates
                    .groupBy { it.second }
                    .map { (reason, entries) -> "$reason: [${entries.map { it.first.title }.sorted().joinToString()}]" }
                    .joinToString()
            }
        }
    }

    private suspend fun fetchLatestFeedUrlsBySource(
        candidates: List<LibraryManga>,
    ): Map<Long, Set<String>?> = coroutineScope {
        val semaphore = Semaphore(5)
        candidates
            .map { it.manga.source }
            .distinct()
            .map { sourceId ->
                async {
                    val source = sourceManager.get(sourceId) as? CatalogueSource
                    if (source == null || !source.supportsLatest) {
                        return@async sourceId to null
                    }
                    semaphore.withPermit {
                        val urls = try {
                            source.getLatestUpdates(1).mangas
                                .mapTo(HashSet()) { SmartLibraryUpdatePlanner.normalizeMangaUrl(it.url) }
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            logcat(LogPriority.WARN, e) {
                                "Failed to fetch latest updates feed for ${source.name}, falling back to direct checks"
                            }
                            null
                        }
                        sourceId to urls
                    }
                }
            }
            .awaitAll()
            .toMap()
    }

    /**
     * Method that updates manga in [mangaToUpdate]. It's called in a background thread, so it's safe
     * to do heavy operations or network calls here.
     */
    private suspend fun updateChapterList() {
        val semaphore = Semaphore(5)
        val newUpdates = CopyOnWriteArrayList<Pair<Manga, Array<Chapter>>>()
        val failedUpdates = CopyOnWriteArrayList<Pair<Manga, String?>>()
        val checkedUpdates = CopyOnWriteArrayList<Pair<Long, Long>>()
        val hasDownloads = AtomicBoolean(false)
        val timeZone = TimeZone.currentSystemDefault()
        val fetchWindow = fetchInterval.getWindow(Clock.System.now().toLocalDateTime(timeZone).date, timeZone)

        coroutineScope {
            mangaToUpdate.groupBy { it.manga.source }.values
                .sortedByDescending { it.size }
                .map { mangaInSource ->
                    async {
                        semaphore.withPermit {
                            mangaInSource.forEach { libraryManga ->
                                val manga = libraryManga.manga
                                ensureActive()

                                // Don't continue to update if manga is not in library
                                if (getManga.await(manga.id)?.favorite != true) {
                                    _progressState.update { it.copy(completed = it.completed + 1) }
                                    return@forEach
                                }

                                _progressState.update { it.copy(currentTitle = manga.title) }
                                var addedChapters = 0
                                try {
                                    val newChapters = updateManga(manga, fetchWindow)
                                        .sortedByDescending { it.sourceOrder }
                                    checkedUpdates.add(manga.id to Clock.System.now().toEpochMilliseconds())

                                    if (newChapters.isNotEmpty()) {
                                        addedChapters = newChapters.size
                                        val chaptersToDownload = filterChaptersForDownload.await(manga, newChapters)

                                        if (chaptersToDownload.isNotEmpty()) {
                                            downloadChapters(manga, chaptersToDownload)
                                            hasDownloads.store(true)
                                        }

                                        // Sources update concurrently, and getAndSet is a separate read and write
                                        synchronized(libraryPreferences.newUpdatesCount) {
                                            libraryPreferences.newUpdatesCount.getAndSet { it + newChapters.size }
                                        }

                                        // Convert to the manga that contains new chapters
                                        newUpdates.add(manga to newChapters.toTypedArray())
                                    }
                                } catch (e: Throwable) {
                                    val errorMessage = when (e) {
                                        is NoChaptersException -> context.stringResource(
                                            MR.strings.no_chapters_error,
                                        )
                                        // failedUpdates will already have the source, don't need to copy it into the message
                                        is SourceNotInstalledException -> context.stringResource(
                                            MR.strings.loader_not_implemented_error,
                                        )
                                        else -> e.message
                                    }
                                    failedUpdates.add(manga to errorMessage)
                                } finally {
                                    _progressState.update {
                                        it.copy(
                                            completed = it.completed + 1,
                                            newChaptersCount = it.newChaptersCount + addedChapters,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                .awaitAll()
        }

        notifier.cancelProgressNotification()

        if (checkedUpdates.isNotEmpty()) {
            val validLibraryIds = getLibraryManga.await().mapTo(HashSet()) { it.id }
            libraryPreferences.markMangaChecked(
                updates = checkedUpdates.toMap(),
                retainedIds = validLibraryIds,
            )
        }

        if (newUpdates.isNotEmpty()) {
            notifier.showUpdateNotifications(newUpdates)
            if (hasDownloads.load()) {
                downloadManager.startDownloads()
            }
        }

        if (failedUpdates.isNotEmpty()) {
            val errorFile = writeErrorFile(failedUpdates)
            if (errorFile.path.isNotEmpty() && errorFile.exists()) {
                notifier.showUpdateErrorNotification(
                    failedUpdates.size,
                    errorFile.getUriCompat(context),
                )
            }
        }
    }

    private suspend fun downloadChapters(manga: Manga, chapters: List<Chapter>) {
        // We don't want to start downloading while the library is updating, because websites
        // may don't like it and they could ban the user.
        downloadManager.downloadChapters(manga, chapters, false)
    }

    /**
     * Updates the chapters for the given manga and adds them to the database.
     *
     * @param manga the manga to update.
     * @return a pair of the inserted and removed chapters.
     */
    private suspend fun updateManga(manga: Manga, fetchWindow: ClosedRange<Instant>): List<Chapter> {
        val source = sourceManager.getOrStub(manga.source)
        val fetchDetails = libraryPreferences.autoUpdateMetadata.get()

        val update = retryLibraryUpdateRequest {
            updateMangaFromRemote(
                source = source,
                manga = manga,
                fetchDetails = fetchDetails,
                fetchChapters = true,
                fetchWindow = fetchWindow,
            )
                .getOrThrow()
        }

        return if (update.manga.favorite) update.newChapters else emptyList()
    }

    /**
     * Writes basic file of update errors to cache dir.
     */
    private suspend fun writeErrorFile(errors: List<Pair<Manga, String?>>): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("niaromi_update_errors.txt")
                file.bufferedWriter().use { out ->
                    out.write(context.stringResource(MR.strings.library_errors_help, ERROR_LOG_HELP_URL) + "\n\n")
                    // Error file format:
                    // ! Error
                    //   # Source
                    //     - Manga
                    errors.groupBy({ it.second }, { it.first }).forEach { (error, mangas) ->
                        out.write("\n! ${error}\n")
                        mangas.groupBy { it.source }.forEach { (srcId, mangas) ->
                            val source = sourceManager.getOrStub(srcId)
                            out.write("  # $source\n")
                            mangas.forEach { manga ->
                                out.write("    - ${manga.title}\n")
                            }
                        }
                    }
                }
                return file
            }
        } catch (_: Exception) {}
        return File("")
    }

    data class ProgressState(
        val isRunning: Boolean = false,
        val isPreparing: Boolean = false,
        val completed: Int = 0,
        val total: Int = 0,
        val newChaptersCount: Int = 0,
        val currentTitle: String? = null,
    )

    companion object {
        internal const val TAG = "LibraryUpdate"
        private const val WORK_NAME_AUTO = "LibraryUpdate-auto"
        private const val WORK_NAME_MANUAL = "LibraryUpdate-manual"

        private val _progressState = MutableStateFlow(ProgressState())
        val progressState: StateFlow<ProgressState> = _progressState.asStateFlow()

        private const val ERROR_LOG_HELP_URL = "https://github.com/workwithshabd/niaromi"

        private const val MANGA_PER_SOURCE_QUEUE_WARNING_THRESHOLD = 60

        /**
         * Key for category to update.
         */
        private const val KEY_CATEGORY = "category"
        private const val KEY_IS_INTERNAL_AUTO = "is_internal_auto"
        private const val KEY_IS_CONTINUOUS = "is_continuous"

        internal fun updateConstraints(context: Context): Constraints {
            val restrictions = context.appGraph.libraryPreferences.autoUpdateDeviceRestrictions.get()
            val networkType = if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                NetworkType.UNMETERED
            } else {
                NetworkType.CONNECTED
            }
            val networkRequest = NetworkRequest.Builder().apply {
                removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                if (DEVICE_ONLY_ON_WIFI in restrictions) {
                    addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                }
                if (DEVICE_NETWORK_NOT_METERED in restrictions) {
                    addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                }
            }
                .build()
            return Constraints.Builder()
                // 'networkRequest' only applies to Android 9+, otherwise 'networkType' is used
                .setRequiredNetworkRequest(networkRequest, networkType)
                .setRequiresCharging(DEVICE_CHARGING in restrictions)
                .setRequiresBatteryNotLow(true)
                .build()
        }

        fun setupTask(
            context: Context,
            prefInterval: Int? = null,
        ) {
            val preferences = context.appGraph.libraryPreferences
            val interval = prefInterval ?: preferences.autoUpdateInterval.get()
            niaromi.ui.watch.EpisodeUpdateWorker.schedule(context, interval)
            if (interval > 0) {
                val constraints = updateConstraints(context)
                val request = PeriodicWorkRequestBuilder<LibraryUpdateWorker>(
                    interval.toLong(),
                    TimeUnit.HOURS,
                    10,
                    TimeUnit.MINUTES,
                )
                    .addTag(TAG)
                    .addTag(WORK_NAME_AUTO)
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                    .build()

                context.workManager.enqueueUniquePeriodicWork(
                    WORK_NAME_AUTO,
                    ExistingPeriodicWorkPolicy.UPDATE,
                    request,
                )
            } else {
                context.workManager.cancelUniqueWork(WORK_NAME_AUTO)
            }
        }

        suspend fun startNow(
            workManager: WorkManager,
            category: Category? = null,
            isInternalAuto: Boolean = false,
            isContinuous: Boolean = false,
        ): Boolean {
            if (workManager.isRunning(TAG)) {
                // Already running either as a scheduled or manual job
                return false
            }

            val inputData = workDataOf(
                KEY_CATEGORY to category?.id,
                KEY_IS_INTERNAL_AUTO to isInternalAuto,
                KEY_IS_CONTINUOUS to isContinuous,
            )
            val request = OneTimeWorkRequestBuilder<LibraryUpdateWorker>()
                .addTag(TAG)
                .addTag(WORK_NAME_MANUAL)
                .setInputData(inputData)
                .build()
            workManager.enqueueUniqueWork(WORK_NAME_MANUAL, ExistingWorkPolicy.REPLACE, request)

            return true
        }

        suspend fun stop(context: Context) {
            val workManager = context.workManager
            val workQuery = WorkQuery.Builder.fromTags(listOf(TAG))
                .addStates(listOf(WorkInfo.State.RUNNING))
                .build()
            workManager.getWorkInfosFlow(workQuery).first()
                // Should only return one work but just in case
                .forEach {
                    workManager.cancelWorkById(it.id)

                    // Re-enqueue cancelled scheduled work
                    if (it.tags.contains(WORK_NAME_AUTO)) {
                        setupTask(context)
                    }
                }
        }
    }
}

internal suspend fun <T> retryLibraryUpdateRequest(request: suspend () -> T): T {
    var retries = 0
    while (true) {
        currentCoroutineContext().ensureActive()
        try {
            return request()
        } catch (e: Exception) {
            val retryable = when (e) {
                is NoChaptersException, is SourceNotInstalledException -> false
                is IOException, is TimeoutException, is TimeoutCancellationException -> true
                is HttpException -> e.code in listOf(408, 416, 429) || e.code in 500..599
                else -> false
            }
            if (!retryable || retries == 3) {
                if (e is TimeoutCancellationException) throw IOException(e.message, e)
                throw e
            }
            currentCoroutineContext().ensureActive()
            delay((2L shl retries).seconds)
            retries++
        }
    }
}
