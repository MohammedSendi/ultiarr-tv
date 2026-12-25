package org.jellyfin.androidtv.ultiarr

import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.koin.compose.koinInject

/** Get, replace, choose or repair the subtitles of a film, an episode, a season or a whole series. */
@Composable
internal fun SubtitleDialog(item: BaseItemDto, onClose: () -> Unit, onChanged: () -> Unit) {
	val context = LocalContext.current
	val api = koinInject<ApiClient>()
	// Fetching goes on when the dialog is closed, and says how it ended.
	val scope = (LocalActivity.current as ComponentActivity).lifecycleScope
	val id = item.id.toString()
	var client by remember { mutableStateOf<UltiarrClient?>(null) }
	var state by remember { mutableStateOf<SubtitleState?>(null) }
	var trouble by remember { mutableStateOf<String?>(null) }
	var step by remember { mutableStateOf("main") }
	var lang by remember { mutableStateOf<SubtitleLanguage?>(null) }
	var choices by remember { mutableStateOf<SubtitleChoices?>(null) }
	var result by remember { mutableStateOf<String?>(null) }
	var working by remember { mutableStateOf<SubtitleJob?>(null) }
	val open = remember { booleanArrayOf(true) }
	DisposableEffect(Unit) { onDispose { open[0] = false } }

	fun watch(c: UltiarrClient) = scope.launch {
		var silent = 0
		while (true) {
			delay(1500)
			val now = runCatching { c.subtitles(id) }.getOrNull()
			val job = now?.job
			// No answer a few times over, or nothing known of the work: the server was stopped or started again.
			if (now == null && ++silent < 20) continue
			if (now == null || job == null) {
				working = null
				result = if (now == null) "ultiarr stopped answering." else "ultiarr is no longer working on it."
				break
			}
			silent = 0
			state = now
			if (job.running) {
				working = job
				continue
			}
			working = null
			result = job.message
			if (!open[0]) Toast.makeText(context, job.message, Toast.LENGTH_LONG).show()
			onChanged()
			break
		}
	}

	fun start(action: String, language: SubtitleLanguage? = null, n: Int? = null) {
		val c = client ?: return
		step = "main"
		result = null
		working = SubtitleJob(what = if (action == "fix") "Checking the timing" else "Looking for ${language?.name} subtitles", running = true)
		scope.launch {
			try {
				c.startSubtitles(id, action, language?.code, choices?.token, n)
				watch(c)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				working = null
				result = e.message
			}
		}
	}

	LaunchedEffect(Unit) {
		val found = UltiarrClient.find(context, api.baseUrl)
		client = found
		if (found == null) trouble = "ultiarr did not answer."
		else runCatching { found.subtitles(id) }.onSuccess {
			state = it
			if (it.job?.running == true) { working = it.job; watch(found) }
		}.onFailure { trouble = it.message }
	}
	LaunchedEffect(step, lang) {
		val language = lang
		if (step != "choices" || language == null) return@LaunchedEffect
		choices = null
		runCatching { client!!.subtitleChoices(id, language.code) }
			.onSuccess { choices = it }
			.onFailure { if (it is CancellationException) throw it; step = "main"; result = it.message }
	}

	val s = state
	val single = item.type != BaseItemKind.SEASON && item.type != BaseItemKind.SERIES
	val title = "Subtitles  ·  " + listOfNotNull(item.seriesName.takeIf { item.type == BaseItemKind.EPISODE || item.type == BaseItemKind.SEASON }, if (item.type == BaseItemKind.EPISODE) item.episodeCode() else item.name).joinToString(" ")
	val job = working
	val close = Option("close", "Close")

	// The list is rebuilt when what it offers changes, so the remote always stands on its first entry.
	key(step, job != null, s != null, trouble, result, choices != null) {
		when {
			trouble != null -> OptionDialog(title, listOf(close), emptySet(), { onClose() }, onClose, note = trouble, width = 480)

			job != null -> OptionDialog(
				title, listOf(Option("close", "Carry on in the background")), emptySet(), { onClose() }, onClose, width = 480,
				note = job.what + "…" + if (job.total > 1) " ${job.done} of ${job.total}" else " Each one is checked before it is used, which can take a minute.",
			)

			s == null -> OptionDialog(title, listOf(close), emptySet(), { onClose() }, onClose, note = "Looking at what is there…", width = 480)

			!s.known -> OptionDialog(title, listOf(close), emptySet(), { onClose() }, onClose, note = "ultiarr does not know this file, so it cannot get subtitles for it.", width = 480)

			step == "languages" -> OptionDialog(
				"Which language?", s.others.map { Option(it.code, it.name) }, emptySet(),
				onPick = { code -> s.others.firstOrNull { it.code == code }?.let { start("get", it) } },
				onClose = { step = "main" },
			)

			step == "choose" -> OptionDialog(
				"Choose from which list?", s.languages.map { Option(it.code, it.name) }, emptySet(),
				onPick = { code -> lang = s.languages.firstOrNull { it.code == code }; step = "choices" },
				onClose = { step = "main" },
			)

			step == "choices" -> {
				val list = choices
				if (list == null) OptionDialog("${lang?.name} subtitles", listOf(Option("back", "Back")), emptySet(), { step = "main" }, { step = "main" }, note = "Looking through Sub-Scene and the other sources…", width = 480)
				else OptionDialog(
					"${lang?.name} subtitles, best first",
					list.items.map { c -> Option("${c.n}", listOfNotNull(c.from, "made for this file".takeIf { c.exact }, "used now".takeIf { c.current }, "tried before".takeIf { c.tried && !c.current }).joinToString("  ·  ") + "\n" + c.name) }.ifEmpty { listOf(Option("back", "Back")) },
					emptySet(),
					onPick = { pick -> if (pick == "back") step = "main" else start("pick", lang, pick.toInt()) },
					onClose = { step = "main" },
					note = if (list.items.isEmpty()) "Nothing was found." else null,
					width = 640,
				)
			}

			else -> OptionDialog(
				title,
				s.languages.flatMap { l ->
					if (single) listOf(if (l.have > 0) Option("replace:${l.code}", "Get another ${l.name} one") else Option("get:${l.code}", "Get ${l.name}"))
					else listOfNotNull(
						if (l.have < s.files) Option("get:${l.code}", "Get ${l.name} for ${s.files - l.have} without") else null,
						if (l.have > 0) Option("replace:${l.code}", "Replace all ${l.name} ones") else null,
					)
				} + listOfNotNull(
					if (single) Option("choose", "Choose from a list…") else null,
					Option("fix", "Check the timing and fix it"),
					Option("languages", "Another language…"),
				),
				emptySet(),
				onPick = { pick ->
					val (action, code) = pick.split(":").let { it[0] to it.getOrNull(1) }
					val language = s.languages.firstOrNull { it.code == code }
					when (action) {
						"choose" -> if (s.languages.size == 1) { lang = s.languages.first(); step = "choices" } else step = "choose"
						"languages" -> step = "languages"
						else -> start(action, language)
					}
				},
				onClose = onClose,
				note = listOfNotNull(result, s.languages.joinToString("\n") { "${it.name}: ${it.note}" }).joinToString("\n\n"),
				width = 480,
			)
		}
	}
}
