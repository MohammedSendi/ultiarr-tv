package org.jellyfin.androidtv.ultiarr

import android.content.SharedPreferences
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.libraryApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.api.client.extensions.userLibraryApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.ItemSortBy
import org.jellyfin.sdk.model.api.SortOrder
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID

/** A part of a set: on Jellyfin ([item]) or still to be had. */
internal class Part(val title: RelatedTitle, val item: BaseItemDto?, index: Int) {
	val key = "$index-${title.id ?: title.imdb ?: title.title}"
	val chip: String
		get() = when {
			title.state == "downloading" -> "Downloading"
			title.state == "listed" -> "On your list"
			title.upcoming -> title.released?.let { shortDate(it) } ?: "Coming"
			else -> "+  Get it"
		}
	val caption: String
		get() = when {
			title.upcoming -> title.released?.let { "Comes out ${shortDate(it)}" } ?: "Not out yet"
			else -> listOfNotNull(title.year?.toString(), if (title.kind == "show") "Series" else "Film").joinToString("  ·  ")
		}
}

internal class PartSet(val name: String, val parts: List<Part>) {
	val missing = parts.count { it.item == null }
}

/** Everything on the page of one title. It outlives the view, so coming back finds the page as it was left. */
internal class DetailState(
	private val id: UUID,
	private val scope: CoroutineScope,
	private val api: ApiClient,
	private val findClient: suspend () -> UltiarrClient?,
	private val onClassic: (UUID) -> Unit,
	private val prefs: SharedPreferences,
	/** What the previous page already knew, to show at once. */
	known: BaseItemDto? = null,
) {
	var item by mutableStateOf(known)
		private set
	/** The version that is played, when there are several files of one film. */
	var version by mutableStateOf<BaseItemDto?>(null)
		private set
	var failed by mutableStateOf(false)
		private set
	/** For a series: the episode the play button starts. */
	var next by mutableStateOf<BaseItemDto?>(null)
		private set
	var tabs by mutableStateOf<List<SeasonTab>>(emptyList())
		private set
	var open by mutableStateOf<String?>(null)
		private set
	val episodes = mutableStateMapOf<String, List<BaseItemDto>>()
	/** The parts and orders of a series whose season numbers do not say how it is divided. */
	var guide by mutableStateOf<SeriesGuide?>(null)
		private set
	var order by mutableStateOf("release")
		private set
	/** What is not in the library, for a series ultiarr knows. */
	var missing by mutableStateOf<MissingSeasons?>(null)
		private set
	/** Goes up when the remote has to follow the page to another episode. */
	var moved by mutableStateOf(0)
		private set
	var sets by mutableStateOf<List<PartSet>>(emptyList())
		private set
	var similar by mutableStateOf<List<BaseItemDto>>(emptyList())
		private set
	var extras by mutableStateOf<List<BaseItemDto>>(emptyList())
		private set
	/** For a person: what they are in. */
	var films by mutableStateOf<List<BaseItemDto>>(emptyList())
		private set
	var series by mutableStateOf<List<BaseItemDto>>(emptyList())
		private set
	/** The first round of loading is over, so the page knows where to put the remote. */
	var ready by mutableStateOf(false)
		private set

	/** The card the remote is on; null while it is on the buttons. */
	var focus by mutableStateOf<Pair<String, String>?>(null)
	val list = LazyListState()
	val tabList = LazyListState()
	private val rowStates = HashMap<String, LazyListState>()
	private var job: Job? = null
	private var switching: Job? = null
	private var rest: Job? = null
	private var fromUltiarr: Job? = null
	private var guiding: Job? = null
	/** Set when the page has to be loaded once more; true when the remote should follow. */
	private var reload: Boolean? = null
	private var wantedSeason: UUID? = null
	/** The episode the page was opened for. It stays the one to play until it has been watched. */
	private var wanted: BaseItemDto? = null
	private var seasons: List<BaseItemDto> = emptyList()

	fun rowState(key: String, at: Int = 0) = rowStates.getOrPut(key) { LazyListState(at.coerceAtLeast(0)) }

	/** The page was opened for one episode or season, so the remote starts there. */
	val opensOnEpisode get() = wanted != null
	val isSeries get() = item?.type == BaseItemKind.SERIES
	private val seriesId get() = item?.takeIf { isSeries }?.id
	val openTab get() = tabs.firstOrNull { it.key == open } as? SeasonTab.Here
	/** The season the next episode belongs to. */
	val nextTab get() = next?.let { n -> tabs.firstOrNull { it is SeasonTab.Here && it.holds(n) } as? SeasonTab.Here }

	/** With [follow] the remote goes to the next episode when that has changed, as after watching one. */
	fun load(follow: Boolean = false) {
		if (job?.isActive == true) {
			// What is being loaded may be from before the change this was called for.
			reload = follow || reload == true
			return
		}
		job = scope.launch {
			var following: Boolean? = follow
			while (following != null) {
				reload = null
				loadPage(following)
				following = reload
			}
		}
	}

	private suspend fun loadPage(follow: Boolean) {
		item?.takeIf { it.type == BaseItemKind.PERSON }?.let { person ->
			// Jellyfin may look a person up online before it answers, so what they are in does not wait for that.
			scope.launch { runCatching { fetch(person.id) }.onSuccess { item = it } }
			runCatching { loadPerson(person) }.onFailure { Timber.w(it, "Could not load what the person is in") }
			ready = true
			return
		}
		val again = item != null
		val before = next?.id
		try {
			var loaded = fetch(item?.id ?: id)
			if (loaded.type == BaseItemKind.SEASON && loaded.seriesId != null) {
				wantedSeason = loaded.id
				loaded = fetch(loaded.seriesId!!)
			} else if (loaded.type == BaseItemKind.EPISODE && loaded.seriesId != null) {
				// An episode is a place on the page of its series.
				wanted = loaded
				loaded = fetch(loaded.seriesId!!)
			}
			if (loaded.type !in setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE, BaseItemKind.PERSON)) return onClassic(id)
			item = loaded
			version = version?.let { v -> runCatching { fetch(v.id) }.getOrNull() }
			failed = false
			when (loaded.type) {
				BaseItemKind.PERSON -> loadPerson(loaded)
				BaseItemKind.SERIES -> loadSeasons(loaded, follow)
				else -> Unit
			}
		} catch (e: CancellationException) {
			throw e
		} catch (e: Exception) {
			Timber.w(e, "Could not load the title")
			failed = item == null
		}
		if (again && follow && isSeries && next != null && next?.id != before && focus?.first.let { it == null || it == "episodes" }) {
			focus = "episodes" to next!!.id.toString()
			moved++
		}
		ready = true
		val loaded = item ?: return
		if (loaded.type == BaseItemKind.PERSON) return
		// Not part of this job: these can take minutes, and the page has to be able to load again in the meantime.
		if (rest == null) rest = scope.launch { loadRest(loaded) }
		// These can change while the page is open in the background: something was added from it.
		fromUltiarr?.cancel()
		fromUltiarr = scope.launch { loadFromUltiarr(loaded) }
		if (isSeries && guide == null && guiding?.isActive != true) guiding = scope.launch { waitForGuide(loaded.id) }
	}

	private suspend fun fetch(id: UUID) = withContext(Dispatchers.IO) { api.userLibraryApi.getItem(id).content }

	private suspend fun loadPerson(person: BaseItemDto) {
		val found = withContext(Dispatchers.IO) {
			api.itemsApi.getItems(
				personIds = setOf(person.id), recursive = true, includeItemTypes = setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES), fields = ItemRepository.browseFields,
				sortBy = setOf(ItemSortBy.PREMIERE_DATE), sortOrder = setOf(SortOrder.DESCENDING),
			).content.items
		}
		films = found.filter { it.type == BaseItemKind.MOVIE }
		series = found.filter { it.type == BaseItemKind.SERIES }
	}

	private suspend fun loadSeasons(page: BaseItemDto, follow: Boolean) = coroutineScope {
		val show = page.id
		val seasonsJob = async(Dispatchers.IO) { api.tvShowsApi.getSeasons(seriesId = show, fields = ItemRepository.browseFields).content.items }
		val nextJob = async(Dispatchers.IO) { runCatching { api.tvShowsApi.getNextUp(seriesId = show, limit = 1, enableResumable = true, fields = ItemRepository.browseFields).content.items.firstOrNull() }.getOrNull() }
		// Usually known already and there at once; when it has to be worked out the page does not wait for it.
		if (guide == null) {
			order = prefs.getString("series-order-$show", null) ?: "release"
			withTimeoutOrNull(1500) { runCatching { findClient()?.guide(show.toString()) }.getOrNull() }?.takeIf { it.state == "ready" }?.let { guide = it }
		}
		seasons = seasonsJob.await()
		wanted = wanted?.let { old ->
			val now = runCatching { fetch(old.id) }.getOrNull() ?: return@let null
			// Watched to the end since the page was opened: from here on it is the next one's turn.
			val watched = now.userData?.lastPlayedDate != old.userData?.lastPlayedDate && (now.userData?.playbackPositionTicks ?: 0) == 0L
			if (watched || now.userData?.played != old.userData?.played) null else now
		}
		val before = next?.id
		arrange(nextJob.await(), fresh = true, follow = { follow && it != before })
	}

	/** Puts the tabs in place and opens the one with the next episode, or keeps the one that is open. */
	private suspend fun arrange(following: BaseItemDto?, fresh: Boolean, follow: (UUID?) -> Boolean) {
		val show = seriesId ?: return
		val laidOut = layoutOf(seasons, missing, guide, order)
		val here = laidOut.filterIsInstance<SeasonTab.Here>()
		val regular = here.filter { !it.special }
		val loaded = HashMap<String, List<BaseItemDto>>()
		suspend fun episodesOf(tab: SeasonTab.Here) = loaded.getOrPut(tab.key) { (if (fresh) null else episodes[tab.key]) ?: fetchEpisodes(show, tab) }

		val upNext = wanted ?: if (guide?.special == true) nextIn(coroutineScope { regular.map { tab -> async { episodesOf(tab) } }.awaitAll() }.flatten()) else following
		val home = upNext?.let { n -> here.firstOrNull { it.holds(n) } }
		val start = here.firstOrNull { it.key == open && !follow(upNext?.id) }
			?: here.firstOrNull { t -> wanted == null && wantedSeason != null && t.stretches.any { it.season.id == wantedSeason } }
			?: home
			?: regular.firstOrNull { !it.played }
			?: regular.firstOrNull()
			?: here.firstOrNull()
		val list = start?.let { episodesOf(it) }.orEmpty()
		episodes.keys.retainAll(loaded.keys)
		episodes.putAll(loaded)
		next = upNext ?: list.firstOrNull { it.userData?.played != true } ?: list.firstOrNull()
		tabs = laidOut
		val switched = open != start?.key
		open = start?.key
		// Not waited for: the row may not be on the screen yet.
		if (switched) laidOut.indexOfFirst { it.key == start?.key }.takeIf { it >= 0 }?.let { at -> scope.launch { tabList.scrollToItem((at - 1).coerceAtLeast(0)) } }
	}

	private suspend fun fetchEpisodes(show: UUID, tab: SeasonTab.Here): List<BaseItemDto> = withContext(Dispatchers.IO) {
		tab.stretches.groupBy { it.season.id }.map { (season, stretches) ->
			async { api.tvShowsApi.getEpisodes(seriesId = show, seasonId = season, isMissing = false, fields = ItemRepository.browseFields).content.items.filter { e -> stretches.any { it.holds(e.indexNumber) } } }
		}.awaitAll().flatten().distinctBy { it.id }
	}

	/** The remote is on a season: its episodes are shown after a short rest, so passing over tabs loads nothing. */
	fun showSeason(key: String) {
		switching?.cancel()
		if (key == open) return
		val show = seriesId ?: return
		val tab = tabs.firstOrNull { it.key == key } as? SeasonTab.Here ?: return
		switching = scope.launch {
			delay(200)
			if (episodes[key] == null) try {
				episodes[key] = fetchEpisodes(show, tab)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Timber.w(e, "Could not load the episodes")
				return@launch
			}
			open = key
		}
	}

	/** Release order or story order. The TV remembers it for this series. */
	fun changeOrder(key: String) {
		order = key
		prefs.edit().putString("series-order-$seriesId", key).apply()
		scope.launch { relayout() }
	}

	private suspend fun relayout() {
		val before = open
		open = null
		focus = null
		runCatching { arrange(next.takeIf { guide?.special != true }, fresh = false, follow = { true }) }.onFailure { 
			if (it is CancellationException) throw it
			Timber.w(it, "Could not arrange the seasons")
			// The tabs are still the old ones, so the one that was open stays open.
			if (open == null) open = before
		}
	}

	/** Everything from [episode] on in the order of the page, for a series that has one of its own. Null for others. */
	fun fromHere(episode: BaseItemDto): List<UUID>? {
		if (guide?.special != true) return null
		val all = tabs.filterIsInstance<SeasonTab.Here>().filter { !it.special || it.holds(episode) }.flatMap { episodes[it.key].orEmpty() }.map { it.id }.distinct()
		return all.drop(all.indexOf(episode.id).coerceAtLeast(0)).takeIf { it.firstOrNull() == episode.id }
	}

	/** Asks ultiarr again what is missing, after something was added or hidden. */
	suspend fun refreshMissing() {
		val show = seriesId ?: return
		val client = findClient() ?: return
		runCatching { client.missingSeasons(show.toString()) }.onSuccess { m ->
			missing = m.takeIf { it.ref != null }
			tabs = layoutOf(seasons, missing, guide, order)
		}
	}

	suspend fun hideMissing(hide: Boolean) {
		val client = findClient() ?: throw UltiarrException("ultiarr did not answer.")
		client.hideMissing(seriesId.toString(), hide)
		refreshMissing()
	}

	/** Has ultiarr get these episodes and nothing else. Gives what it said. */
	suspend fun getEpisodes(season: Int, numbers: List<Int>): String {
		val client = findClient() ?: throw UltiarrException("ultiarr did not answer.")
		val result = client.request(missing?.ref ?: throw UltiarrException("ultiarr does not know this series."), series = true, season = season, episodes = numbers)
		refreshMissing()
		return result.message.ifBlank { if (result.ok) "Added." else "The request was not accepted." }
	}

	private suspend fun loadRest(page: BaseItemDto) = coroutineScope {
		if (page.type != BaseItemKind.EPISODE) launch {
			similar = runCatching { withContext(Dispatchers.IO) { api.libraryApi.getSimilarItems(itemId = page.id, limit = 24, fields = ItemRepository.browseFields).content.items } }.getOrDefault(emptyList())
		}
		if ((page.specialFeatureCount ?: 0) > 0) launch {
			extras = runCatching { withContext(Dispatchers.IO) { api.userLibraryApi.getSpecialFeatures(page.id).content } }.getOrDefault(emptyList())
		}
	}

	private suspend fun waitForGuide(show: UUID) {
		val client = findClient() ?: return
		repeat(40) {
			val g = runCatching { client.guide(show.toString()) }.getOrNull() ?: return
			if (g.state == "ready") {
				guide = g
				// Only a series that is divided differently changes under the eyes of who is looking.
				if (g.special) {
					relayout()
					moved++
				}
				return
			}
			delay(5000)
		}
	}

	private suspend fun loadFromUltiarr(page: BaseItemDto) = coroutineScope {
		val client = findClient() ?: return@coroutineScope
		if (isSeries) launch { refreshMissing() }
		if (page.type != BaseItemKind.EPISODE) launch {
			runCatching {
				val groups = client.related(page.id.toString()).groups
				val ids = groups.flatMap { g -> g.items.mapNotNull { it.id?.toUUIDOrNull() } }.distinct()
				if (ids.isEmpty()) return@runCatching
				val found = withContext(Dispatchers.IO) {
					ids.chunked(60).flatMap { api.itemsApi.getItems(ids = it, fields = ItemRepository.browseFields).content.items }
				}.associateBy { it.id }
				val next = groups.map { group ->
					PartSet(group.name, group.items.mapIndexedNotNull { index, part ->
						val home = part.id?.toUUIDOrNull()
						if (home != null) found[home]?.let { Part(part, it, index) } else Part(part, null, index)
					})
				}.filter { it.parts.size > 1 }.distinctBy { it.name }
				// Each set opens on this title, so what comes before and after it is in view.
				for (set in next) rowState("set-${set.name}", set.parts.indexOfFirst { it.item?.id == page.id } - 1)
				sets = next
			}.onFailure { Timber.w(it, "Could not load related titles") }
		}
	}

	fun choose(source: UUID) = scope.launch { runCatching { version = fetch(source) }.onFailure { Timber.w(it, "Could not load the version") } }
}
