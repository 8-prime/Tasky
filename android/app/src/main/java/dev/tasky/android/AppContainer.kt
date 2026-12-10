package dev.tasky.android

import android.content.Context
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dev.tasky.android.api.ApiClient
import dev.tasky.android.api.VersionGate
import dev.tasky.android.cooking.CookingTimers
import dev.tasky.android.data.AccountRepository
import dev.tasky.android.data.KeystoreSecretBox
import dev.tasky.android.data.MealSharing
import dev.tasky.android.data.NetworkStatus
import dev.tasky.android.data.SessionStore
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LiveConnection
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.sync.SyncCoordinator
import dev.tasky.android.sync.SyncEngine
import dev.tasky.android.sync.SyncTarget
import dev.tasky.android.sync.SyncWorker
import dev.tasky.android.ui.UndoController
import dev.tasky.android.ui.expenses.ReceiptPhotos
import dev.tasky.android.ui.expenses.ReceiptScanDeps
import dev.tasky.api.LiveEventKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Manual dependency wiring; one per process. */
class AppContainer(private val context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val sessions = SessionStore(context, KeystoreSecretBox())
    val db: TaskyDatabase = TaskyDatabase.open(context)

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .pingInterval(45, TimeUnit.SECONDS)
        .build()

    val hlc = Hlc(sessions.nodeId, sessions.loadHlcState(), persist = sessions::saveHlcState)

    /** Whether the device is online; gates actions that need the server right away (receipt scanning). */
    val network = NetworkStatus(context)

    /** Receipt scanning for the expenses screen (photos go through app storage, see ReceiptPhotos). */
    val receiptScanning = ReceiptScanDeps(
        api = { sessionApi() },
        householdId = { sessions.current?.householdId },
        online = network.online,
        prepare = { uri -> ReceiptPhotos.prepare(context, uri) },
    )

    init {
        scope.launch { ReceiptPhotos.clearStale(context) }
    }

    /** Whether the signed-in server's API version fits this app; drives the "update" banner. */
    val versionGate = VersionGate()

    fun sessionApi(): ApiClient? = sessions.current?.let { s ->
        ApiClient(http, s.serverUrl, s.token, onUnauthorized = ::onUnauthorized, gate = versionGate)
    }

    val store = LocalStore(db) { sessions.current?.userId }

    val syncEngine = SyncEngine(
        store = store,
        hlc = hlc,
        target = { sessionApi()?.let { api -> SyncTarget(api, sessions.current!!.householdId) } },
    )

    val coordinator = SyncCoordinator(scope, syncEngine) { SyncWorker.enqueue(context) }

    val repository = TaskyRepository(store, hlc) { coordinator.onLocalEdit() }

    /** Kitchen timers of cooking mode (local only, never synced). */
    val timers = CookingTimers(context)

    /** Undo for destructive edits, shown as a snackbar by the main scaffold. */
    val undo = UndoController(repository)

    val account: AccountRepository = AccountRepository(http, sessions, db, ::sessionApi) {
        if (foreground) {
            live.start()
            coordinator.startForeground()
        } else {
            coordinator.request()
        }
    }

    val mealSharing: MealSharing = object : MealSharing {
        // Sync first: a meal created a moment ago (or offline) must be on the server to be shared.
        override suspend fun share(mealId: String) = coordinator.syncNow().let { account.shareMeal(mealId) }
        override suspend fun redeem(code: String) = account.redeemMealShare(code).also { coordinator.syncNow() }
        override suspend fun pdf(mealId: String, servings: Int) = coordinator.syncNow().let { account.mealPdf(mealId, servings) }
    }

    val live: LiveConnection = LiveConnection(
        http = http,
        scope = scope,
        session = { sessions.current },
        onEvent = { event ->
            when (event.kind) {
                LiveEventKind.Hello, LiveEventKind.Changed -> scope.launch {
                    if (event.cursor > syncEngine.cursor()) coordinator.request()
                }
                LiveEventKind.HouseholdChanged -> scope.launch { runCatching { account.refreshHousehold() } }
            }
            if (event.kind == LiveEventKind.Hello) scope.launch { runCatching { account.refreshHousehold() } }
        },
        onUnauthorized = ::onUnauthorized,
        gate = versionGate,
    )

    @Volatile
    private var foreground = false

    /** Foreground: live socket + periodic sync. Background: WorkManager flushes leftovers. */
    fun observeProcessLifecycle() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground = true
                if (sessions.current != null) {
                    live.start()
                    coordinator.startForeground()
                }
            }

            override fun onStop(owner: LifecycleOwner) {
                foreground = false
                live.stop()
                coordinator.stopForeground()
                scope.launch { if (db.outbox().count() > 0) SyncWorker.enqueue(context) }
            }
        })
    }

    private fun onUnauthorized() {
        scope.launch { signOutLocally() }
    }

    /** Logs out on the server (best effort) and wipes local data. */
    suspend fun logout() {
        account.logoutRemote()
        signOutLocally()
    }

    /** Deletes the account on the server (throws if that fails) and wipes local data. */
    suspend fun deleteAccount(password: String) {
        account.deleteAccount(password)
        signOutLocally()
    }

    private suspend fun signOutLocally() {
        if (sessions.current == null) return
        live.stop()
        coordinator.stopForeground()
        SyncWorker.cancel(context)
        sessions.clear()
        versionGate.reset()
        store.wipeAll()
    }
}
