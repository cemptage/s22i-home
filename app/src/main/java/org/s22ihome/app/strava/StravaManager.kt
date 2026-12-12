package org.s22ihome.app.strava

import android.content.Context
import com.nettarion.hyperborea.BuildConfig
import com.nettarion.hyperborea.core.AppLogger
import com.nettarion.hyperborea.core.orchestration.Orchestrator
import com.nettarion.hyperborea.core.profile.ProfileRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.s22ihome.strava.FileTokenStore
import org.s22ihome.strava.FileUploadLedger
import org.s22ihome.strava.LedgerEntry
import org.s22ihome.strava.RideUploadFactory
import org.s22ihome.strava.StravaAuth
import org.s22ihome.strava.StravaCredentials
import org.s22ihome.strava.StravaSync
import org.s22ihome.strava.StravaUploader
import org.s22ihome.strava.UrlConnectionTransport
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android side of Strava: credentials, connection state, and auto-upload of every saved ride.
 *
 * Started once from HyperboreaService. Every ride the recorder saves is queued; the queue is
 * drained right away and then every [DRAIN_INTERVAL_MS], so rides recorded offline go up when
 * Wi-Fi returns. State lives in app-private files (`filesDir/strava/`).
 */
@Singleton
class StravaManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val orchestrator: Orchestrator,
    private val profiles: ProfileRepository,
    private val scope: CoroutineScope,
    private val logger: AppLogger,
) {
    private val prefs = context.getSharedPreferences("strava", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "strava")
    private val http = UrlConnectionTransport()

    val auth = StravaAuth(::credentials, FileTokenStore(File(dir, "tokens.json")), http)
    private val uploader = StravaUploader(auth, http)
    private val ledger = FileUploadLedger(File(dir, "uploads.json"))
    private val sync = StravaSync(uploader, ledger, ::buildUpload, { auth.isConnected })

    data class Status(val connected: Boolean, val athlete: String?, val configured: Boolean, val autoUpload: Boolean)

    private val _status = MutableStateFlow(currentStatus())
    val status: StateFlow<Status> = _status.asStateFlow()

    /** Bumped whenever an upload changes state, so ride screens can refresh their badge. */
    private val _uploads = MutableStateFlow(0)
    val uploadsVersion: StateFlow<Int> = _uploads.asStateFlow()

    var autoUpload: Boolean
        get() = prefs.getBoolean(KEY_AUTO, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO, value).apply()
            refreshStatus()
            if (value) drainSoon()
        }

    private var job: Job? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            launch {
                orchestrator.lastSavedRideId.filterNotNull().collect { rideId ->
                    if (!autoUpload) return@collect // manual uploads still go through uploadRide()
                    logger.i(TAG, "Ride $rideId saved — queueing for Strava")
                    withContext(Dispatchers.IO) { sync.enqueue(rideId) }
                    drainNow()
                }
            }
            while (isActive) {
                delay(DRAIN_INTERVAL_MS)
                drainNow()
            }
        }
    }

    fun credentials(): StravaCredentials = StravaCredentials(
        clientId = prefs.getString(KEY_ID, null)?.takeIf { it.isNotBlank() } ?: BuildConfig.STRAVA_CLIENT_ID,
        clientSecret = prefs.getString(KEY_SECRET, null)?.takeIf { it.isNotBlank() } ?: BuildConfig.STRAVA_CLIENT_SECRET,
    )

    fun saveCredentials(clientId: String, clientSecret: String) {
        prefs.edit().putString(KEY_ID, clientId.trim()).putString(KEY_SECRET, clientSecret.trim()).apply()
        refreshStatus()
    }

    /** Called by [StravaConnectActivity] with the `code` from Strava's redirect. */
    suspend fun completeAuthorization(code: String, scope: String?) = withContext(Dispatchers.IO) {
        auth.completeAuthorization(code, scope)
        refreshStatus()
        logger.i(TAG, "Connected to Strava as ${auth.athleteName}")
        drainNow()
    }

    fun disconnect() {
        scope.launch(Dispatchers.IO) {
            auth.disconnect()
            refreshStatus()
        }
    }

    fun uploadStatus(rideId: Long): LedgerEntry? = sync.status(rideId)

    /** One line for a ride's detail screen, plus whether an Upload button makes sense. */
    data class RideStatus(val text: String, val canUpload: Boolean, val activityUrl: String? = null)

    fun rideStatus(rideId: Long): RideStatus {
        if (!auth.isConnected) return RideStatus("Strava: not connected (Home → Strava)", canUpload = false)
        val e = sync.status(rideId) ?: return RideStatus("Not on Strava yet", canUpload = true)
        return when (e.state) {
            LedgerEntry.State.DONE -> RideStatus(
                "On Strava ✓" + (e.message?.let { " ($it)" } ?: ""),
                canUpload = false,
                activityUrl = e.activityId?.let { StravaSync.activityUrl(it) },
            )
            LedgerEntry.State.PROCESSING -> RideStatus("Uploading — Strava is processing it", canUpload = false)
            LedgerEntry.State.PENDING -> RideStatus(
                "Waiting to upload" + (e.message?.let { " — $it" } ?: ""), canUpload = true,
            )
            LedgerEntry.State.FAILED -> RideStatus("Strava refused it: ${e.message ?: "unknown error"}", canUpload = true)
        }
    }

    /** Manual "Upload to Strava" from a ride's detail screen (also retries a failed one). */
    fun uploadRide(rideId: Long) {
        scope.launch(Dispatchers.IO) {
            sync.enqueue(rideId)
            drainNow()
        }
    }

    /** Rides Strava refused, newest first, for the Strava screen. */
    fun failedUploads(): List<LedgerEntry> =
        ledger.all().filter { it.state == LedgerEntry.State.FAILED }.sortedByDescending { it.rideId }

    fun retryFailed() {
        scope.launch(Dispatchers.IO) {
            failedUploads().forEach { sync.enqueue(it.rideId) }
            drainNow()
        }
    }

    fun drainSoon() {
        scope.launch { drainNow() }
    }

    private suspend fun drainNow() = withContext(Dispatchers.IO) {
        try {
            val changed = sync.drain()
            changed.forEach { logger.i(TAG, "Ride ${it.rideId}: ${it.state} ${it.activityId ?: ""} ${it.message ?: ""}") }
            if (changed.isNotEmpty()) _uploads.value++
        } catch (e: Exception) {
            logger.e(TAG, "Strava sync failed", e)
        }
        refreshStatus()
    }

    /** Runs on the sync thread (Dispatchers.IO), so blocking on the Room flows here is fine. */
    private fun buildUpload(rideId: Long) = runBlocking {
        val summary = profiles.getRideSummary(rideId).first() ?: return@runBlocking null
        val samples = profiles.getWorkoutSamples(rideId).first()
        val profile = profiles.profiles.first().firstOrNull { it.id == summary.profileId }
        RideUploadFactory.create(summary, samples, profile)
    }

    private fun currentStatus() = Status(
        connected = auth.isConnected,
        athlete = auth.athleteName,
        configured = credentials().isConfigured,
        autoUpload = autoUpload,
    )

    private fun refreshStatus() {
        _status.value = currentStatus()
    }

    private companion object {
        const val TAG = "Hyperborea.Strava"
        const val KEY_ID = "client_id"
        const val KEY_SECRET = "client_secret"
        const val KEY_AUTO = "auto_upload"
        const val DRAIN_INTERVAL_MS = 15 * 60_000L
    }
}
