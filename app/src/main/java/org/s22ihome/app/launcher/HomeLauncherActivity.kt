package org.s22ihome.app.launcher

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nettarion.hyperborea.MainActivity
import com.nettarion.hyperborea.ui.theme.HyperboreaTheme
import dagger.hilt.android.AndroidEntryPoint
import org.s22ihome.app.strava.StravaConnectActivity
import org.s22ihome.app.strava.StravaManager
import org.s22ihome.app.workouts.WorkoutController
import org.s22ihome.app.workouts.WorkoutLibrary
import javax.inject.Inject

/**
 * The console's home screen: one big "Ride" button, then entertainment and training apps.
 *
 * During a ride, Hyperborea's floating overlay (metrics + resistance/incline buttons) shows on
 * top of whatever app is opened from here, so you can watch Netflix and still steer the bike.
 * Set as HOME by tools/s22i/install.sh (`cmd package set-home-activity`).
 */
@AndroidEntryPoint
class HomeLauncherActivity : ComponentActivity() {

    @Inject lateinit var strava: StravaManager
    @Inject lateinit var workouts: WorkoutController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HyperboreaTheme {
                HomeScreen(strava, workouts)
            }
        }
    }
}

private enum class Panel { HOME, ALL_APPS, STRAVA, WORKOUTS }

@Composable
private fun HomeScreen(strava: StravaManager, workouts: WorkoutController) {
    val ctx = LocalContext.current
    var panel by remember { mutableStateOf(Panel.HOME) }
    var missing by remember { mutableStateOf<AppTile?>(null) }
    BackHandler(enabled = panel != Panel.HOME) { panel = Panel.HOME } // HOME has nowhere to go back to

    Box(Modifier.fillMaxSize().background(Color(0xFF0E1116)).padding(32.dp)) {
        when (panel) {
            Panel.HOME -> HomeGrid(
                onRide = { ctx.startSafely(Intent(ctx, MainActivity::class.java)) },
                onTile = { tile ->
                    val intent = AppCatalog.launchIntent(ctx, tile)
                    if (intent == null) missing = tile else ctx.startSafely(intent)
                },
                onAllApps = { panel = Panel.ALL_APPS },
                onStrava = { panel = Panel.STRAVA },
                onWorkouts = { panel = Panel.WORKOUTS },
                stravaLabel = strava.status.collectAsState().value.let {
                    if (it.connected) "Strava: ${it.athlete ?: "connected"}" else "Strava: not connected"
                },
            )
            Panel.ALL_APPS -> AllApps(onBack = { panel = Panel.HOME })
            Panel.STRAVA -> StravaPanel(strava, onBack = { panel = Panel.HOME })
            Panel.WORKOUTS -> WorkoutsPanel(workouts, onBack = { panel = Panel.HOME })
        }
    }

    missing?.let { tile ->
        AlertDialog(
            onDismissRequest = { missing = null },
            confirmButton = { TextButton(onClick = { missing = null }) { Text("OK") } },
            title = { Text("${tile.label} isn't installed") },
            text = { Text(tile.howToGet) },
        )
    }
}

@Composable
private fun HomeGrid(
    onRide: () -> Unit,
    onTile: (AppTile) -> Unit,
    onAllApps: () -> Unit,
    onStrava: () -> Unit,
    onWorkouts: () -> Unit,
    stravaLabel: String,
) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = onRide,
                modifier = Modifier.height(120.dp).width(420.dp),
                shape = RoundedCornerShape(20.dp),
            ) { Text("RIDE", fontSize = 44.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(24.dp))
            Column {
                Text("Start a ride, then open any app — the metrics bar follows you.", color = Color(0xFFB0B8C4))
                Spacer(Modifier.height(12.dp))
                Row {
                    Button(onClick = onWorkouts) { Text("Workouts") }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = onStrava) { Text(stravaLabel) }
                    Spacer(Modifier.width(12.dp))
                    OutlinedButton(onClick = onAllApps) { Text("All apps") }
                }
            }
        }
        Spacer(Modifier.height(28.dp))
        Section("Watch & listen")
        TileRow(AppCatalog.media, onTile)
        Spacer(Modifier.height(20.dp))
        Section("Train")
        TileRow(AppCatalog.training, onTile)
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
    Spacer(Modifier.height(10.dp))
}

@Composable
private fun TileRow(tiles: List<AppTile>, onTile: (AppTile) -> Unit) {
    val ctx = LocalContext.current
    LazyVerticalGrid(columns = GridCells.Adaptive(170.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth().height(160.dp)) {
        items(tiles, key = { it.key }) { tile ->
            val pkg = remember(tile.key) { AppCatalog.installedPackage(ctx, tile) }
            Column(
                Modifier
                    .height(140.dp)
                    .background(Color(0xFF1A2029), RoundedCornerShape(16.dp))
                    .clickable { onTile(tile) }
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                AppIcon(pkg, tile.emoji)
                Spacer(Modifier.height(10.dp))
                Text(tile.label, color = if (pkg != null) Color.White else Color(0xFF6B7380), fontSize = 18.sp)
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String?, fallback: String) {
    val ctx = LocalContext.current
    val bmp = remember(pkg) { pkg?.let { iconBitmap(ctx, it) } }
    if (bmp != null) {
        Image(bmp.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp))
    } else {
        Box(Modifier.size(64.dp).background(Color(0xFF2A323D), RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
            Text(fallback, fontSize = 28.sp, color = Color(0xFF8A94A3))
        }
    }
}

@Composable
private fun AllApps(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val apps = remember { AppCatalog.allApps(ctx, exclude = ctx.packageName) }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("← Home") }
            Spacer(Modifier.width(16.dp))
            OutlinedButton(onClick = { ctx.startSafely(Intent(Settings.ACTION_SETTINGS)) }) { Text("Android settings") }
        }
        Spacer(Modifier.height(20.dp))
        LazyVerticalGrid(columns = GridCells.Adaptive(150.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            items(apps, key = { it.first }) { (pkg, label) ->
                Column(
                    Modifier.clickable {
                        ctx.packageManager.getLaunchIntentForPackage(pkg)?.let { ctx.startSafely(it) }
                    }.padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    AppIcon(pkg, label.take(1))
                    Spacer(Modifier.height(6.dp))
                    Text(label, color = Color.White, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun StravaPanel(strava: StravaManager, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val status by strava.status.collectAsState()
    val creds = remember { strava.credentials() }
    var id by remember { mutableStateOf(creds.clientId) }
    var secret by remember { mutableStateOf(creds.clientSecret) }

    Column(Modifier.verticalScroll(rememberScrollState()).width(720.dp)) {
        OutlinedButton(onClick = onBack) { Text("← Home") }
        Spacer(Modifier.height(20.dp))
        Text("Strava", style = MaterialTheme.typography.headlineMedium, color = Color.White)
        Spacer(Modifier.height(8.dp))
        Text(
            if (status.connected) "Connected as ${status.athlete ?: "your athlete"}. Finished rides upload automatically."
            else "Not connected.",
            color = Color(0xFFB0B8C4),
        )
        Spacer(Modifier.height(20.dp))

        if (status.connected) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(checked = status.autoUpload, onCheckedChange = { strava.autoUpload = it })
                Spacer(Modifier.width(12.dp))
                Text("Upload every ride automatically", color = Color.White)
            }
            val version by strava.uploadsVersion.collectAsState()
            val failed = remember(version) { strava.failedUploads() }
            if (failed.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Text("${failed.size} ride(s) were refused by Strava. Latest: ${failed.first().message ?: "unknown error"}",
                    color = Color(0xFFFFB4A8))
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { strava.retryFailed() }) { Text("Retry failed uploads") }
            }
            Spacer(Modifier.height(20.dp))
            OutlinedButton(onClick = { strava.disconnect() }) { Text("Disconnect") }
        } else {
            Text(
                "1. On strava.com/settings/api create an app; set Authorization Callback Domain to: localhost\n" +
                    "2. Enter its Client ID and Client Secret here, then Connect.",
                color = Color(0xFFB0B8C4),
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(value = id, onValueChange = { id = it }, label = { Text("Client ID") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(value = secret, onValueChange = { secret = it }, label = { Text("Client Secret") }, singleLine = true)
            Spacer(Modifier.height(16.dp))
            Row {
                Button(onClick = {
                    strava.saveCredentials(id, secret)
                    ctx.startSafely(Intent(ctx, StravaConnectActivity::class.java))
                }, enabled = id.isNotBlank() && secret.isNotBlank()) { Text("Connect") }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = {
                    strava.saveCredentials(id, secret)
                    ctx.startSafely(
                        Intent(ctx, StravaConnectActivity::class.java).putExtra(StravaConnectActivity.EXTRA_USE_BROWSER, true),
                    )
                }, enabled = id.isNotBlank() && secret.isNotBlank()) { Text("Connect with browser (Google/Apple sign-in)") }
            }
        }
    }
}

@Composable
private fun WorkoutsPanel(controller: WorkoutController, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val entries = remember { WorkoutLibrary.load(ctx) }
    val running by controller.state.collectAsState()
    val ftp = remember { controller.ftpWatts() }
    val ftpSet = remember { controller.hasFtpSet() }

    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = onBack) { Text("← Home") }
            Spacer(Modifier.width(16.dp))
            Text("Workouts", style = MaterialTheme.typography.headlineMedium, color = Color.White)
            Spacer(Modifier.width(24.dp))
            Text(
                if (ftpSet) "Targets use your FTP: $ftp W" else "No FTP in your profile — using $ftp W. Set it in the Ride app's profile.",
                color = if (ftpSet) Color(0xFFB0B8C4) else Color(0xFFFFB4A8),
            )
        }
        running?.let { s ->
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Now: ${s.workoutName} (${s.status.name.lowercase()})", color = Color.White)
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { controller.stop() }) { Text("Stop workout") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Add your own: copy .zwo / .erg / .mrc files to ${WorkoutLibrary.folder(ctx).absolutePath}",
            color = Color(0xFF6B7380), fontSize = 14.sp,
        )
        Spacer(Modifier.height(16.dp))
        LazyVerticalGrid(columns = GridCells.Adaptive(360.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(entries) { entry ->
                Column(
                    Modifier
                        .background(Color(0xFF1A2029), RoundedCornerShape(16.dp))
                        .padding(16.dp),
                ) {
                    when (entry) {
                        is WorkoutLibrary.Entry.Ready -> {
                            val w = entry.workout
                            Text(w.name, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(
                                "${w.totalSeconds / 60} min · ~${w.estimatedTss} TSS · avg ${(w.averageFtp * ftp).toInt()} W" +
                                    if (entry.fromFile) " · imported" else "",
                                color = Color(0xFFB0B8C4),
                            )
                            if (w.description.isNotBlank()) Text(w.description, color = Color(0xFF8A94A3), maxLines = 2)
                            Spacer(Modifier.height(10.dp))
                            Button(onClick = {
                                controller.start(w)
                                // Go ride: the workout panel floats over whatever you open next.
                                ctx.startSafely(Intent(ctx, MainActivity::class.java))
                            }) { Text("Start") }
                        }
                        is WorkoutLibrary.Entry.Broken -> {
                            Text(entry.fileName, color = Color.White, fontSize = 20.sp)
                            Text("Couldn't read: ${entry.error}", color = Color(0xFFFFB4A8))
                        }
                    }
                }
            }
        }
    }
}

private fun Context.startSafely(intent: Intent) {
    try {
        startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "Can't open that here", Toast.LENGTH_SHORT).show()
    } catch (e: SecurityException) {
        Toast.makeText(this, "Can't open that here", Toast.LENGTH_SHORT).show()
    }
}

private fun iconBitmap(ctx: Context, pkg: String): Bitmap? = try {
    val d = ctx.packageManager.getApplicationIcon(pkg)
    val size = 128
    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also {
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(it))
    }
} catch (e: Exception) {
    null
}
