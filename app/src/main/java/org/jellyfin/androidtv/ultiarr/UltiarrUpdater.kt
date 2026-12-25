package org.jellyfin.androidtv.ultiarr

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.BuildConfig
import org.jellyfin.androidtv.ui.base.JellyfinTheme
import org.jellyfin.androidtv.ui.base.ProvideTextStyle
import org.jellyfin.androidtv.ui.base.Text
import org.jellyfin.androidtv.ui.base.button.Button
import org.jellyfin.androidtv.ui.base.dialog.DialogBase
import org.jellyfin.sdk.api.client.ApiClient
import org.koin.compose.koinInject
import java.io.File

private const val ACTION_INSTALL_STATUS = "org.jellyfin.androidtv.ultiarr.INSTALL_STATUS"

/** A version the person said "later" to is not offered again until the app is next started. */
private var skippedCode = 0

/**
 * Asks the ultiarr server whether it holds a newer build of this app, and offers to install it.
 * Android always shows its own confirmation before replacing an app that did not come from a store.
 */
@Composable
fun UltiarrUpdatePrompt() {
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	val scope = rememberCoroutineScope()
	var client by remember { mutableStateOf<UltiarrClient?>(null) }
	var offer by remember { mutableStateOf<TvVersion?>(null) }
	var progress by remember { mutableStateOf<Float?>(null) }
	var message by remember { mutableStateOf<String?>(null) }

	var updating by remember { mutableStateOf<Job?>(null) }

	LaunchedEffect(api.baseUrl) {
		// The server holds the release app, which is another app to Android than a debug build.
		if (BuildConfig.DEBUG || api.baseUrl.isNullOrBlank()) return@LaunchedEffect
		val found = UltiarrClient.find(context, api.baseUrl) ?: return@LaunchedEffect
		val latest = runCatching { found.tvVersion() }.getOrNull() ?: return@LaunchedEffect
		val code = latest.code ?: 0
		if (latest.available && latest.download != null && code > BuildConfig.VERSION_CODE && code != skippedCode) {
			client = found
			offer = latest
		}
	}

	val latest = offer ?: return
	val close = {
		skippedCode = latest.code ?: 0
		updating?.cancel()
		progress = null
		offer = null
	}
	val focus = remember { FocusRequester() }
	val cancel = remember { FocusRequester() }

	DialogBase(visible = true, onDismissRequest = close) {
		Box(
			Modifier
				.width(520.dp)
				.background(JellyfinTheme.colorScheme.surface, RoundedCornerShape(14.dp))
				.padding(22.dp)
		) {
			ProvideTextStyle(JellyfinTheme.typography.default.copy(color = JellyfinTheme.colorScheme.onBackground)) {
				Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
					Text("An update is ready", fontSize = 20.sp, fontWeight = FontWeight.Bold)
					Text(
						"Version ${latest.version} is on your ultiarr server. You have ${BuildConfig.VERSION_NAME}.",
						color = JellyfinTheme.colorScheme.listCaption,
					)
					val shown = progress
					if (shown != null) {
						Box(Modifier.fillMaxWidth().height(6.dp).background(JellyfinTheme.colorScheme.background, RoundedCornerShape(50))) {
							Box(Modifier.fillMaxWidth(shown.coerceIn(0.02f, 1f)).height(6.dp).background(Color.White, RoundedCornerShape(50)))
						}
						Text(if (shown >= 1f) "Starting the installer…" else "Downloading… ${(shown * 100).toInt()}%", fontSize = 13.sp)
					}
					message?.let { Text(it, fontSize = 13.sp, color = Color(0xFFF5C518)) }
					Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
						Button(
							enabled = progress == null,
							modifier = Modifier.focusRequester(focus),
							onClick = {
								val from = client ?: return@Button
								val path = latest.download ?: return@Button
								// Android asks once for permission to install from this app; send the person straight there.
								if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
									val opened = runCatching {
										context.startActivity(
											Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
												.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
										)
									}.isSuccess
									message = if (opened) "Switch on Ultiarr TV on the screen that opened, press Back, then choose Update again."
									else "Allow Ultiarr TV to install apps in the TV's settings (Apps, Security), then choose Update again."
									return@Button
								}
								message = null
								progress = 0f
								updating = scope.launch {
									try {
										val file = File(context.cacheDir, "update/ultiarr-tv.apk")
										from.download(path, file, latest.size) { progress = it }
										progress = 1f
										check(context, file)?.let { throw UltiarrException(it) }
										install(context, file) { problem ->
											message = problem
											progress = null
										}
									} catch (e: UltiarrException) {
										message = e.message
										progress = null
									}
								}
							},
						) { Text(if (message == null) "Update now" else "Update") }
						Button(onClick = close, modifier = Modifier.focusRequester(cancel)) { Text(if (progress == null) "Later" else "Cancel") }
					}
				}
			}
		}
		// Also after a failed try or a trip to the TV's settings, so the remote is never left without a button.
		LaunchedEffect(progress == null, message) {
			if (progress != null) {
				cancel.focusSoon()
				return@LaunchedEffect
			}
			repeat(30) {
				awaitFrame()
				if (runCatching { focus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
			}
		}
	}
}

/** What is wrong with the downloaded file, or null when it is a newer build of this very app. */
private suspend fun check(context: Context, apk: File): String? = withContext(Dispatchers.IO) {
	val found = context.packageManager.getPackageArchiveInfo(apk.path, 0)
	updateProblem(found?.packageName, found?.let { PackageInfoCompat.getLongVersionCode(it) } ?: 0, context.packageName, BuildConfig.VERSION_CODE.toLong())
}

/** Whether it was signed with the same key is checked by Android itself, which refuses it otherwise. */
internal fun updateProblem(foundName: String?, foundCode: Long, ownName: String, ownCode: Long): String? = when {
	foundName == null -> "The file from the server is not an app, or is damaged."
	foundName != ownName -> "The file from the server is another app ($foundName)."
	foundCode <= ownCode -> "The file from the server is not newer than this app."
	else -> null
}

/** Hands the downloaded file to Android's installer. [onProblem] is told when the install does not go through. */
private suspend fun install(context: Context, apk: File, onProblem: (String) -> Unit) {
	val app = context.applicationContext
	val installer = app.packageManager.packageInstaller
	val sessionId = try {
		withContext(Dispatchers.IO) {
			installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(app.packageName) })
		}
	} catch (e: CancellationException) {
		throw e
	} catch (e: Exception) {
		return onProblem("The TV's installer did not accept the update. There may not be enough room for it.")
	}
	// One of its own for each try, so an earlier one that was left open does not answer too.
	val action = "$ACTION_INSTALL_STATUS.$sessionId"

	// Android reports back through this: first to ask the person to confirm, then with the outcome.
	val receiver = object : BroadcastReceiver() {
		override fun onReceive(ctx: Context, intent: Intent) {
			when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
				PackageInstaller.STATUS_PENDING_USER_ACTION -> {
					@Suppress("DEPRECATION")
					val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
					if (confirm != null) runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
						.onFailure { onProblem("The TV's installer could not be opened.") }
				}

				PackageInstaller.STATUS_SUCCESS -> runCatching { app.unregisterReceiver(this) }

				else -> {
					runCatching { app.unregisterReceiver(this) }
					val reason = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
					val cancelled = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, 0) == PackageInstaller.STATUS_FAILURE_ABORTED
					onProblem(
						if (cancelled) "The update was cancelled."
						else "The update was not installed${if (reason.isNullOrBlank()) "." else " ($reason)."}"
					)
				}
			}
		}
	}
	ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)

	try {
		withContext(Dispatchers.IO) {
			installer.openSession(sessionId).use { session ->
				session.openWrite("ultiarr-tv", 0, apk.length()).use { output ->
					apk.inputStream().use { it.copyTo(output) }
					session.fsync(output)
				}
				val flags = PendingIntent.FLAG_UPDATE_CURRENT or
					(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
				val status = PendingIntent.getBroadcast(
					app, sessionId, Intent(action).setPackage(app.packageName), flags,
				)
				session.commit(status.intentSender)
			}
		}
	} catch (e: Exception) {
		runCatching { app.unregisterReceiver(receiver) }
		runCatching { installer.abandonSession(sessionId) }
		if (e is CancellationException) throw e
		onProblem("The update could not be handed to the TV's installer.")
	}
}
