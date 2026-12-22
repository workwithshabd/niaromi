package niaromi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.preference.PreferenceManager
import androidx.work.WorkInfo
import coil3.ImageLoader
import coil3.SingletonImageLoader
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.createGraphFactory
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import niaromi.BuildConfig
import niaromi.app.di.AppGraph
import niaromi.app.di.injekt.MetroInjektRegistrar
import niaromi.core.common.i18n.stringResource
import niaromi.core.common.preference.Preference
import niaromi.core.common.preference.PreferenceStore
import niaromi.core.common.util.system.logcat
import niaromi.core.metro.AppCoroutineScope
import niaromi.core.metro.GraphProvider
import niaromi.core.migration.Migration
import niaromi.core.migration.Migrator
import niaromi.crash.CrashActivity
import niaromi.crash.GlobalExceptionHandler
import niaromi.data.cache.CoverCache
import niaromi.data.coil.createAppImageLoader
import niaromi.data.library.LibraryUpdateWorker
import niaromi.data.notification.Notifications
import niaromi.domain.base.BasePreferences
import niaromi.domain.library.service.LibraryPreferences
import niaromi.domain.source.service.SourceManager
import niaromi.domain.ui.UiPreferences
import niaromi.domain.ui.model.applyAppThemeMode
import niaromi.extension.ExtensionManager
import niaromi.presentation.widget.WidgetManager
import niaromi.ui.base.delegate.SecureActivityDelegate
import niaromi.util.system.WebViewUtil
import niaromi.util.system.cancelNotification
import niaromi.util.system.isDebugBuildType
import niaromi.util.system.notify
import niaromi.util.system.workManager
import org.conscrypt.Conscrypt
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import java.security.Security
import kotlin.concurrent.thread
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import niaromi.icons.materialsymbols.R as MaterialSymbolsR

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory, GraphProvider<AppGraph> {

    override val graph: AppGraph by lazy {
        createGraphFactory<AppGraph.Factory>().create(context = this, isDebugBuild = isDebugBuildType)
    }

    @Inject private lateinit var preferenceStore: PreferenceStore

    @Inject private lateinit var basePreferences: BasePreferences

    @Inject private lateinit var networkPreferences: NetworkPreferences

    @Inject private lateinit var libraryPreferences: LibraryPreferences

    @Inject private lateinit var uiPreferences: UiPreferences

    // Lazy: only the image loader uses these, and process starts without UI (workers, receivers) never build it
    @Inject private lateinit var coverCache: Lazy<CoverCache>

    @Inject private lateinit var networkHelper: Lazy<NetworkHelper>

    @Inject private lateinit var sourceManager: Lazy<SourceManager>

    @Inject private lateinit var extensionManager: Lazy<ExtensionManager>

    @Inject private lateinit var widgetManager: WidgetManager

    @Inject private lateinit var migrations: Set<Migration>

    @Inject @AppCoroutineScope
    private lateinit var scope: CoroutineScope

    private val disableIncognitoReceiver = DisableIncognitoReceiver()
    private var foregroundUpdateJob: Job? = null

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()

        // Must run before the graph is built, since injecting dependencies initializes WebView and the
        // suffix can't be set once a provider exists in the process. Secondary processes die otherwise.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val process = getProcessName()
            if (packageName != process) WebView.setDataDirectorySuffix(process)
        }

        // The graph and the code after it read the default preferences straight away. Loading them takes a disk
        // read, so start it on another thread while the graph is built; the first read then waits less or not at all
        thread(name = "PreferencesPreload") { PreferenceManager.getDefaultSharedPreferences(this) }
        // The first use of Dispatchers.Main finds its factory with a ServiceLoader, which reads the APK
        thread(name = "MainDispatcherPreload") { Dispatchers.Main }

        Injekt = InjektScope(MetroInjektRegistrar(application = this, graphProvider = this))
        graph.inject(this)

        GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        setupNotificationChannels()

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode.changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))
                        setSmallIcon(MaterialSymbolsR.drawable.rounded_eyeglasses_2)
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        applyAppThemeMode(this, uiPreferences.themeMode.get())

        // Updates widget update
        widgetManager.init(scope)

        merge(
            libraryPreferences.autoUpdateWhileOpen.changes().drop(1),
            libraryPreferences.autoUpdateInterval.changes().drop(1),
        )
            .onEach { restartForegroundUpdateLoop() }
            .launchIn(scope)

        if (!LogcatLogger.isInstalled) {
            val minLogPriority = when {
                networkPreferences.verboseLogging.get() -> LogPriority.VERBOSE
                BuildConfig.DEBUG -> LogPriority.DEBUG
                else -> LogPriority.INFO
            }
            LogcatLogger.install()
            LogcatLogger.loggers += AndroidLogcatLogger(minLogPriority)
        }

        initializeMigrator()
    }

    private fun initializeMigrator() {
        val preference = preferenceStore.getInt(Preference.appStateKey("last_version_code"), 0)
        logcat {
            "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE} with ${migrations.size} migration(s)"
        }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations.toList(),
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return createAppImageLoader(
            context = context,
            networkHelper = networkHelper,
            coverCache = coverCache,
            sourceManager = sourceManager,
            extensionManager = extensionManager,
            verboseLogging = networkPreferences.verboseLogging.get(),
        )
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart(this)
        if (niaromi.ui.watch.AnimeExtensions.snapshot == null) {
            scope.launch(Dispatchers.IO) {
                runCatching { niaromi.ui.watch.AnimeExtensions(this@App).installed() }
                    .onFailure { logcat(LogPriority.ERROR, it) }
            }
        }
        restartForegroundUpdateLoop()
    }

    private var checkedExtensions = false

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped(this)
        foregroundUpdateJob?.cancel()
        foregroundUpdateJob = null
        // Store refresh downloads and parses entire catalogs. Keep it out of the first foreground session.
        if (!checkedExtensions) {
            checkedExtensions = true
            scope.launch(Dispatchers.IO) {
                try {
                    extensionManager.value.checkForUpdates()
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                }
            }
        }
    }

    @Volatile
    private var cachedSpoofedPackageName: String? = null

    override fun getPackageName(): String {
        try {
            // Override the value passed as X-Requested-With in WebView requests
            val stackTrace = Thread.currentThread().stackTrace
            for (trace in stackTrace) {
                val cls = trace.className
                if (
                    (
                        cls.equals("org.chromium.base.BuildInfo", ignoreCase = true) ||
                            cls.equals("org.chromium.base.ApkInfo", ignoreCase = true)
                        ) &&
                    (
                        trace.methodName.equals("getAll", ignoreCase = true) ||
                            trace.methodName.equals("getPackageName", ignoreCase = true) ||
                            trace.methodName == "<init>"
                        )
                ) {
                    return cachedSpoofedPackageName
                        ?: WebViewUtil.spoofedPackageName(applicationContext).also { cachedSpoofedPackageName = it }
                }
            }
        } catch (_: Exception) {
        }

        return super.getPackageName()
    }

    private fun restartForegroundUpdateLoop() {
        foregroundUpdateJob?.cancel()
        if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            return
        }
        foregroundUpdateJob = scope.launch(Dispatchers.IO) {
            val wm = workManager
            niaromi.ui.watch.EpisodeUpdateWorker.schedule(this@App)
            var firstPass = true
            while (isActive) {
                val whileOpen = libraryPreferences.autoUpdateWhileOpen.get()
                val intervalHours = libraryPreferences.autoUpdateInterval.get()
                if (!whileOpen && intervalHours <= 0) break

                if (firstPass) {
                    firstPass = false
                    // Let startup finish before queueing an internal library refresh
                    delay(5.seconds)
                } else if (whileOpen) {
                    // Brief cooldown between continuous smart foreground checks
                    delay(5.minutes)
                }

                wm.getWorkInfosByTagFlow(LibraryUpdateWorker.TAG)
                    .first { infos ->
                        infos.none { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED }
                    }

                if (!whileOpen && intervalHours > 0) {
                    val lastUpdated = libraryPreferences.lastUpdatedTimestamp.get()
                    val intervalMs = intervalHours.hours.inWholeMilliseconds
                    val elapsed = (Clock.System.now().toEpochMilliseconds() - lastUpdated).coerceAtLeast(0L)
                    val remaining = (intervalMs - elapsed).coerceAtLeast(0L)
                    if (remaining > 0L) {
                        delay(remaining)
                    }
                }

                if (!isActive) break
                val continuousNow = libraryPreferences.autoUpdateWhileOpen.get()
                if (!continuousNow && libraryPreferences.autoUpdateInterval.get() <= 0) {
                    break
                }

                LibraryUpdateWorker.startNow(
                    workManager = wm,
                    isInternalAuto = true,
                    isContinuous = continuousNow,
                )
                delay(2.seconds)
            }
        }
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode.set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "niaromi.action.DISABLE_INCOGNITO_MODE"
