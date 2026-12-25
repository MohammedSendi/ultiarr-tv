package org.jellyfin.androidtv.ultiarr

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import kotlin.coroutines.resumeWithException
import timber.log.Timber

/** One title on a Discover list, as the ultiarr server sends it. */
@Serializable
data class DiscoverItem(
	val id: String = "",
	val imdb: String = "",
	val kind: String = "movie",
	val title: String = "",
	val year: Int? = null,
	val runtime: Int? = null,
	val format: String? = null,
	val episodes: Int? = null,
	val original: String? = null,
	val poster: String? = null,
	val rating: Double? = null,
	val votes: Double? = null,
	val genres: List<String> = emptyList(),
	val inLibrary: Int? = null,
	val because: String? = null,
	val why: String? = null,
	val overview: String? = null,
) {
	/** Tells titles in one list apart. */
	val key get() = "$kind-$id"
}

@Serializable
data class DiscoverReply(
	val genres: List<String> = emptyList(),
	val items: List<DiscoverItem> = emptyList(),
	val total: Double? = null,
	val hasMore: Boolean = false,
	/** What was searched for instead, when nothing had the name that was typed. */
	val meant: String? = null,
)

@Serializable
data class Recommendations(
	val state: String = "unavailable",
	val items: List<DiscoverItem> = emptyList(),
	val note: String? = null,
	val watched: Int = 0,
)

@Serializable
data class Picked(
	val ref: String = "",
	val kind: String = "movie",
	val title: String = "",
	val year: Int? = null,
	val overview: String? = null,
	val inLibrary: Int? = null,
	val libraryState: String? = null,
)

/** A quality choice from the ultiarr settings. */
@Serializable
data class Preset(val id: String = "", val name: String = "", val summary: String = "")

@Serializable
data class Presets(val default: String = "", val items: List<Preset> = emptyList())

@Serializable
data class RequestResult(
	val title: String = "",
	val ok: Boolean = false,
	val mediaId: Int? = null,
	val message: String = "",
)

/** The newest app build the server holds. */
@Serializable
data class TvVersion(
	val available: Boolean = false,
	val version: String? = null,
	val code: Int? = null,
	val size: Long? = null,
	val download: String? = null,
)

/** Everything about one title, for its page in Discover. */
@Serializable
data class DiscoverDetail(
	val title: String = "",
	val original: String? = null,
	val year: Int? = null,
	val endYear: Int? = null,
	val overview: String? = null,
	val genres: List<String> = emptyList(),
	val runtime: Int? = null,
	val rating: Double? = null,
	val votes: Double? = null,
	val poster: String? = null,
	val backdrop: String? = null,
	val cast: List<String> = emptyList(),
	val directors: List<String> = emptyList(),
	val writers: List<String> = emptyList(),
	val studios: List<String> = emptyList(),
	val awards: String? = null,
	val status: String? = null,
	val seasons: Int? = null,
	val episodes: Int? = null,
	val released: String? = null,
	val trailer: String? = null,
	val inLibrary: Int? = null,
	/** available, partial, downloading, listed, idle; null when ultiarr does not know the title. */
	val libraryState: String? = null,
)

/** A part of a set. It has an [id] when it is on Jellyfin; otherwise it can be added. */
@Serializable
data class RelatedTitle(
	val id: String? = null,
	val imdb: String? = null,
	val title: String = "",
	val year: Int? = null,
	val kind: String = "movie",
	val poster: String? = null,
	val released: String? = null,
	val upcoming: Boolean = false,
	val state: String = "none",
)

@Serializable
data class RelatedGroup(val name: String = "", val items: List<RelatedTitle> = emptyList())

/** Every set a title belongs to, in watch order, the most specific one first. */
@Serializable
data class Related(val groups: List<RelatedGroup> = emptyList())

@Serializable
data class MissingSeason(
	val season: Int = 0,
	val episodes: Int = 0,
	val date: String? = null,
	/** out, airing, upcoming or announced. */
	val state: String = "out",
	val listed: Boolean = false,
	val downloading: Boolean = false,
)

/** Seasons of a series that are not on Jellyfin. */
@Serializable
data class MissingSeasons(
	val ref: String? = null,
	val imdb: String? = null,
	val title: String? = null,
	val poster: String? = null,
	val seasons: List<MissingSeason> = emptyList(),
	val gaps: List<SeasonGap> = emptyList(),
	/** The household only wants part of this series: what is missing is not mentioned. */
	val hidden: Boolean = false,
	val followed: Boolean = false,
)

@Serializable
data class MissingEpisode(
	val episode: Int = 0,
	val title: String? = null,
	val date: String? = null,
	/** missing, listed, downloading or upcoming. */
	val state: String = "missing",
)

/** Episodes that are not there in a season that is. */
@Serializable
data class SeasonGap(val season: Int = 0, val held: Int = 0, val episodes: List<MissingEpisode> = emptyList())

/** A stretch of a season; without [from] and [to] the whole of it. [season] is its Jellyfin id when it is there. */
@Serializable
data class GuidePiece(val season: String? = null, val number: Int? = null, val from: Int? = null, val to: Int? = null)

@Serializable
data class GuidePart(val name: String = "", val pieces: List<GuidePiece> = emptyList(), val `when`: String? = null)

@Serializable
data class GuideOrder(val key: String = "", val name: String = "", val parts: List<Int> = emptyList())

/** How a series is divided when its season numbers do not say it. */
@Serializable
data class SeriesGuide(
	val state: String = "ready",
	val special: Boolean = false,
	val parts: List<GuidePart> = emptyList(),
	val orders: List<GuideOrder> = emptyList(),
	/** The right title, when Jellyfin has taken the files for another series. */
	val really: String? = null,
)

@Serializable
data class SubtitleLanguage(val code: String = "", val name: String = "", val have: Int = 0, val note: String = "")

@Serializable
data class SubtitleJob(
	val what: String = "",
	val done: Int = 0,
	val total: Int = 0,
	val good: Int = 0,
	val running: Boolean = false,
	val message: String = "",
	val failed: Boolean = false,
)

@Serializable
data class SubtitleState(
	val known: Boolean = false,
	val files: Int = 0,
	val languages: List<SubtitleLanguage> = emptyList(),
	val others: List<SubtitleLanguage> = emptyList(),
	val job: SubtitleJob? = null,
)

@Serializable
data class SubtitleChoice(
	val n: Int = 0,
	val name: String = "",
	val from: String = "",
	val exact: Boolean = false,
	val hearing: Boolean = false,
	val current: Boolean = false,
	val tried: Boolean = false,
)

@Serializable
data class SubtitleChoices(val token: String = "", val items: List<SubtitleChoice> = emptyList(), val problems: List<String> = emptyList())

@Serializable
data class CalendarEntry(
	val date: String = "",
	val mediaId: Int = 0,
	val title: String = "",
	val kind: String = "show",
	val poster: String? = null,
	val imdb: String? = null,
	val season: Int = 0,
	val episode: Int = 0,
	val episodeTitle: String? = null,
	val tracked: Boolean = false,
	val state: String = "unaired",
)

@Serializable
private data class CalendarReply(val items: List<CalendarEntry> = emptyList())

@Serializable
data class DownloadEntry(
	val id: Int = 0,
	val mediaTitle: String = "",
	val name: String = "",
	val covers: String = "",
	val state: String = "",
	val progress: Double = 0.0,
	val size: Double = 0.0,
	val speed: Double = 0.0,
	val eta: Double? = null,
	val message: String? = null,
)

@Serializable
private data class DownloadsReply(val downloads: List<DownloadEntry> = emptyList())

@Serializable
data class JobEntry(val id: Int = 0, val title: String = "", val scope: String = "", val state: String = "", val message: String = "")

@Serializable
private data class JobsReply(val jobs: List<JobEntry> = emptyList())

@Serializable
private data class RequestReply(val results: List<RequestResult> = emptyList())

class UltiarrException(message: String) : Exception(message)

/** Talks to the ultiarr server. Everything the Discover screen shows comes through here. */
class UltiarrClient(val baseUrl: String) {
	private val json = Json {
		ignoreUnknownKeys = true
		coerceInputValues = true
		isLenient = true
	}

	suspend fun healthy(): Boolean = try {
		call("GET", "/api/health", timeoutMs = 4000).contains("\"ok\"")
	} catch (_: UltiarrException) {
		false
	}

	suspend fun discover(params: Map<String, String>): DiscoverReply {
		val query = params.filterValues { it.isNotBlank() }.entries.joinToString("&") { (k, v) ->
			"$k=${URLEncoder.encode(v, "UTF-8")}"
		}
		val reply = ask<DiscoverReply>("GET", "/api/discover?$query", timeoutMs = 60000)
		return reply.copy(items = reply.items.distinctBy { it.key })
	}

	/** Picks for [user], the person signed in to Jellyfin; without one for the whole household. */
	suspend fun recommendations(user: UUID?): Recommendations {
		val reply = ask<Recommendations>("GET", recommendationsPath(user))
		return reply.copy(items = reply.items.distinctBy { it.key })
	}

	suspend fun refreshRecommendations(user: UUID?) {
		call("POST", recommendationsPath(user), body = "{}")
	}

	/** Turns a list entry into something the server can add. */
	suspend fun pick(item: DiscoverItem): Picked {
		val body = buildJsonObject {
			put("kind", item.kind)
			if (item.imdb.isNotBlank()) put("imdb", item.imdb)
			put("title", item.title)
			item.original?.let { put("original", it) }
			item.format?.let { put("format", it) }
		}
		return ask("POST", "/api/discover/pick", body = body.toString(), timeoutMs = 60000)
	}

	/** Adds a title. The server finds a copy and downloads it without asking again, as nobody can pick one on a TV. */
	suspend fun request(ref: String, series: Boolean, season: Int? = null, preset: String? = null, episodes: List<Int> = emptyList()): RequestResult {
		val body = buildJsonObject {
			put("items", buildJsonArray {
				add(buildJsonObject {
					put("ref", ref)
					// A film that is not out yet is waited for without being told to.
					// Picked episodes are all that is wanted, so the series is not followed for them.
					if (series && episodes.isEmpty()) put("track", JsonPrimitive(true))
					if (season != null) put("seasons", buildJsonArray { add(JsonPrimitive(season)) })
					if (episodes.isNotEmpty()) put("episodes", buildJsonArray { for (e in episodes) add(JsonPrimitive(e)) })
					if (preset != null) put("preset", preset)
					put("auto", JsonPrimitive(true))
				})
			})
		}
		val reply = ask<RequestReply>("POST", "/api/request", body = body.toString(), timeoutMs = 100000)
		return reply.results.firstOrNull() ?: throw UltiarrException("The server did not answer the request.")
	}

	suspend fun detail(item: DiscoverItem): DiscoverDetail {
		val query = if (item.kind == "anime") "kind=anime&mal=${item.id.removePrefix("mal:")}" else "kind=${item.kind}&imdb=${item.imdb}"
		return ask("GET", "/api/discover/detail?$query", timeoutMs = 30000)
	}

	suspend fun related(jellyfinId: String): Related =
		ask("GET", "/api/jellyfin/related/${jellyfinId.replace("-", "")}", timeoutMs = 15000)

	suspend fun missingSeasons(jellyfinId: String): MissingSeasons =
		ask("GET", "/api/jellyfin/seasons/${jellyfinId.replace("-", "")}", timeoutMs = 45000)

	/** Whether the missing episodes of this series are mentioned. */
	suspend fun hideMissing(jellyfinId: String, hide: Boolean) {
		call("POST", "/api/jellyfin/seasons/${jellyfinId.replace("-", "")}", body = "{\"hide\":$hide}", timeoutMs = 45000)
	}

	suspend fun guide(jellyfinId: String): SeriesGuide =
		ask("GET", "/api/jellyfin/guide/${jellyfinId.replace("-", "")}", timeoutMs = 8000)

	suspend fun subtitles(jellyfinId: String): SubtitleState =
		ask("GET", "/api/jellyfin/subtitles/${jellyfinId.replace("-", "")}", timeoutMs = 45000)

	/** Everything there is for one video in one language. Looking through all sources takes a while. */
	suspend fun subtitleChoices(jellyfinId: String, lang: String): SubtitleChoices =
		ask("GET", "/api/jellyfin/subtitles/${jellyfinId.replace("-", "")}/choices?lang=$lang", timeoutMs = 170000)

	/** [action] is get, replace, fix or pick. */
	suspend fun startSubtitles(jellyfinId: String, action: String, lang: String? = null, token: String? = null, n: Int? = null) {
		val body = buildJsonObject {
			put("action", action)
			if (lang != null) put("lang", lang)
			if (token != null) put("token", token)
			if (n != null) put("n", JsonPrimitive(n))
		}
		call("POST", "/api/jellyfin/subtitles/${jellyfinId.replace("-", "")}", body = body.toString(), timeoutMs = 45000)
	}

	suspend fun presets(): Presets = ask("GET", "/api/presets", timeoutMs = 8000)

	suspend fun calendar(days: Int): List<CalendarEntry> =
		ask<CalendarReply>("GET", "/api/calendar?days=$days").items

	suspend fun downloads(): List<DownloadEntry> =
		ask<DownloadsReply>("GET", "/api/downloads").downloads

	suspend fun jobs(): List<JobEntry> = ask<JobsReply>("GET", "/api/jobs").jobs

	suspend fun tvVersion(): TvVersion = ask("GET", "/api/tv/version", timeoutMs = 8000)

	/** Downloads a file of [size] bytes from the server, reporting how far it is (0 to 1). */
	suspend fun download(path: String, target: java.io.File, size: Long?, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
		// Only a path on this server: "@elsewhere/app.apk" behind the address would name another machine.
		if (!path.startsWith("/")) throw UltiarrException("The server gave a wrong address for the update.")
		val connection = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
		try {
			connection.connectTimeout = 8000
			connection.readTimeout = 30000
			if (connection.responseCode >= 400) throw UltiarrException("The update could not be downloaded (${connection.responseCode}).")
			val total = size?.takeIf { it > 0 } ?: connection.contentLengthLong
			var done = 0L
			target.parentFile?.mkdirs()
			connection.inputStream.use { input ->
				target.outputStream().use { output ->
					val buffer = ByteArray(64 * 1024)
					while (true) {
						ensureActive()
						val read = input.read(buffer)
						if (read < 0) break
						output.write(buffer, 0, read)
						done += read
						if (total > 0) onProgress(done.toFloat() / total)
					}
				}
			}
			if (total > 0 && done != total) throw UltiarrException("The update did not arrive in one piece. Try again.")
		} catch (e: UltiarrException) {
			throw e
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			throw UltiarrException("The update could not be downloaded.")
		} finally {
			connection.disconnect()
		}
	}

	private suspend inline fun <reified T> ask(method: String, path: String, body: String? = null, timeoutMs: Int = 20000): T {
		val text = call(method, path, body, timeoutMs)
		return withContext(Dispatchers.Default) {
			try {
				json.decodeFromString<T>(text)
			} catch (e: IllegalArgumentException) {
				// A sign-in page of a proxy, for one.
				throw UltiarrException("The ultiarr server sent an answer this app does not understand.")
			}
		}
	}

	/** Returns at once when it is cancelled, and hangs up, so an answer nobody waits for cannot come in later. */
	private suspend fun call(method: String, path: String, body: String? = null, timeoutMs: Int = 20000): String =
		suspendCancellableCoroutine { waiting ->
			val connection = try {
				URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
			} catch (e: Exception) {
				waiting.resumeWithException(UltiarrException("The ultiarr address is not valid."))
				return@suspendCancellableCoroutine
			}
			waiting.invokeOnCancellation { io.execute { runCatching { connection.disconnect() } } }
			io.execute { if (waiting.isActive) waiting.resumeWith(runCatching { exchange(connection, method, body, timeoutMs) }) }
		}

	private fun exchange(connection: HttpURLConnection, method: String, body: String?, timeoutMs: Int): String =
		try {
			connection.requestMethod = method
			connection.connectTimeout = minOf(timeoutMs, 8000)
			connection.readTimeout = timeoutMs
			connection.setRequestProperty("accept", "application/json")
			if (body != null) {
				connection.doOutput = true
				connection.setRequestProperty("content-type", "application/json")
				connection.outputStream.use { it.write(body.toByteArray()) }
			}
			val code = connection.responseCode
			val stream = if (code >= 400) connection.errorStream else connection.inputStream
			val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
			if (code >= 400) {
				val message = runCatching {
					(json.parseToJsonElement(text) as JsonObject)["error"]?.jsonPrimitive?.content
				}.getOrNull()
				throw UltiarrException(message ?: "The ultiarr server answered with an error ($code).")
			}
			text
		} catch (e: UltiarrException) {
			throw e
		} catch (e: Exception) {
			Timber.w(e, "ultiarr could not be reached for ${connection.url.path}")
			throw UltiarrException("The ultiarr server could not be reached.")
		} finally {
			connection.disconnect()
		}

	companion object {
		private const val PREFS = "ultiarr"
		private const val KEY_URL = "url"
		const val DEFAULT_PORT = 8787
		private val io = Dispatchers.IO.asExecutor()

		internal fun recommendationsPath(user: UUID?) =
			"/api/discover/recommendations" + user?.let { "?user=${it.toString().replace("-", "")}" }.orEmpty()

		fun savedUrl(context: Context): String? =
			context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_URL, null)

		fun saveUrl(context: Context, url: String) {
			context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, url).apply()
		}

		/** The server this TV uses: the saved address, or the machine Jellyfin runs on. Null when none answers. */
		suspend fun find(context: Context, jellyfinUrl: String?): UltiarrClient? {
			for (url in listOfNotNull(savedUrl(context), guessFromJellyfin(jellyfinUrl)).distinct()) {
				val candidate = UltiarrClient(url)
				if (candidate.healthy()) {
					saveUrl(context, url)
					return candidate
				}
			}
			return null
		}

		/** "192.168.1.5", "192.168.1.5:8787" and full addresses are all accepted. */
		fun normalize(input: String): String? {
			val text = input.trim().trimEnd('/')
			if (text.isEmpty()) return null
			val hasScheme = input.contains("://")
			val withScheme = if (hasScheme) text else "http://$text"
			return runCatching {
				val uri = URI(withScheme)
				val host = uri.host ?: return null
				val port = if (uri.port > 0) uri.port else if (hasScheme) -1 else DEFAULT_PORT
				val shownHost = if (host.contains(":")) "[$host]" else host
				"${uri.scheme}://$shownHost${if (port > 0) ":$port" else ""}${uri.path.orEmpty()}"
			}.getOrNull()
		}

		/** ultiarr usually runs on the same machine as Jellyfin, so that address is tried first. */
		fun guessFromJellyfin(jellyfinUrl: String?): String? = runCatching {
			val host = URI(jellyfinUrl ?: return null).host ?: return null
			"http://${if (host.contains(":")) "[$host]" else host}:$DEFAULT_PORT"
		}.getOrNull()
	}
}

/**
 * Hands every answer of [ask] to [show] and asks again while the server is still choosing, which takes minutes the first
 * time for a person. Only the first question may fail; a short hiccup later on does not end the waiting.
 */
internal suspend fun followRecommendations(
	ask: suspend () -> Recommendations,
	pause: suspend (Long) -> Unit = { delay(it) },
	show: (Recommendations) -> Unit,
) {
	var reply = ask()
	show(reply)
	var tries = 0
	// Every five seconds at first, later twice a minute, for about half an hour.
	while (reply.state == "working" && tries < 60) {
		tries++
		pause((5000L * tries).coerceAtMost(30_000L))
		try {
			reply = ask()
			show(reply)
		} catch (_: UltiarrException) {
			// The next try may do better.
		}
	}
}
