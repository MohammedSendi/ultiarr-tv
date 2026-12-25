package org.jellyfin.androidtv.ultiarr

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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** A season of the open series: on Jellyfin, or one that exists but is not there. */
internal sealed interface SeasonTab {
	val number: Int
	val key: String

	class Here(val season: BaseItemDto) : SeasonTab {
		override val number get() = season.indexNumber ?: Int.MAX_VALUE
		override val key get() = season.id.toString()
	}

	class Away(val show: MissingSeasons, val season: MissingSeason) : SeasonTab {
		override val number get() = season.season
		override val key get() = "missing-${season.season}"
	}
}

/** Everything on the page of one title. It outlives the view, so coming back finds the page as it was left. */
internal class DetailState(
	private val id: UUID,
	private val scope: CoroutineScope,
	private val api: ApiClient,
	private val findClient: suspend () -> UltiarrClient?,
	private val onClassic: (UUID) -> Unit,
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
	var open by mutableStateOf<UUID?>(null)
		private set
	val episodes = mutableStateMapOf<UUID, List<BaseItemDto>>()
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
	private var missing: MissingSeasons? = null
	private var job: Job? = null
	private var switching: Job? = null
	private var wantedSeason: UUID? = null

	fun rowState(key: String, at: Int = 0) = rowStates.getOrPut(key) { LazyListState(at.coerceAtLeast(0)) }

	val isSeries get() = item?.type == BaseItemKind.SERIES
	private val seriesId get() = item?.let { if (it.type == BaseItemKind.SERIES) it.id else if (it.type == BaseItemKind.EPISODE) it.seriesId else null }

	fun load() {
		if (job?.isActive == true) return
		job = scope.launch {
			item?.takeIf { it.type == BaseItemKind.PERSON }?.let { person ->
				// Jellyfin may look a person up online before it answers, so what they are in does not wait for that.
				launch { runCatching { fetch(person.id) }.onSuccess { item = it } }
				runCatching { loadPerson(person) }.onFailure { Timber.w(it, "Could not load what the person is in") }
				ready = true
				return@launch
			}
			val again = item != null
			try {
				var loaded = fetch(item?.id ?: id)
				if (loaded.type == BaseItemKind.SEASON && loaded.seriesId != null) {
					wantedSeason = loaded.id
					loaded = fetch(loaded.seriesId!!)
				}
				if (loaded.type !in setOf(BaseItemKind.MOVIE, BaseItemKind.SERIES, BaseItemKind.EPISODE, BaseItemKind.PERSON)) return@launch onClassic(id)
				item = loaded
				version = version?.let { v -> runCatching { fetch(v.id) }.getOrNull() }
				failed = false
				when (loaded.type) {
					BaseItemKind.PERSON -> loadPerson(loaded)
					BaseItemKind.SERIES, BaseItemKind.EPISODE -> loadSeasons(loaded)
					else -> Unit
				}
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Timber.w(e, "Could not load the title")
				failed = item == null
			}
			ready = true
			val loaded = item ?: return@launch
			if (!again && loaded.type != BaseItemKind.PERSON) launch { loadRest(loaded) }
			// These can change while the page is open in the background: something was added from it.
			if (loaded.type != BaseItemKind.PERSON) launch { loadFromUltiarr(loaded) }
		}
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

	private suspend fun loadSeasons(page: BaseItemDto) = coroutineScope {
		val show = seriesId ?: return@coroutineScope
		val seasonsJob = async(Dispatchers.IO) { api.tvShowsApi.getSeasons(seriesId = show, fields = ItemRepository.browseFields).content.items }
		val nextJob = async(Dispatchers.IO) { runCatching { api.tvShowsApi.getNextUp(seriesId = show, limit = 1, fields = ItemRepository.browseFields).content.items.firstOrNull() }.getOrNull() }
		val seasons = seasonsJob.await()
		val following = nextJob.await()
		val regular = seasons.filter { (it.indexNumber ?: 0) > 0 }
		val start = open?.takeIf { o -> seasons.any { it.id == o } }
			?: wantedSeason
			?: page.seasonId?.takeIf { page.type == BaseItemKind.EPISODE }
			?: following?.seasonId
			?: regular.firstOrNull { it.userData?.played != true }?.id
			?: regular.firstOrNull()?.id
			?: seasons.firstOrNull()?.id
		start?.let { episodes[it] = fetchEpisodes(show, it) }
		if (page.type == BaseItemKind.SERIES) {
			next = following
				?: start?.let { s -> episodes[s]?.let { list -> list.firstOrNull { it.userData?.played != true } ?: list.firstOrNull() } }
		}
		tabs = merge(seasons)
		if (open == null) tabs.indexOfFirst { it.key == start?.toString() }.takeIf { it > 0 }?.let { tabList.scrollToItem((it - 1).coerceAtLeast(0)) }
		open = start
	}

	private fun merge(seasons: List<BaseItemDto>): List<SeasonTab> {
		val away = missing?.let { m -> m.seasons.map { SeasonTab.Away(m, it) } }.orEmpty()
		// Specials come last: hardly anyone starts with them.
		val here = seasons.map { SeasonTab.Here(it) }.filter { !(it.season.childCount == 0 && away.any { a -> a.number == it.number }) }
		return (here + away).sortedBy { if (it.number == 0) Int.MAX_VALUE - 1 else it.number }
	}

	private suspend fun fetchEpisodes(show: UUID, season: UUID) = withContext(Dispatchers.IO) {
		api.tvShowsApi.getEpisodes(seriesId = show, seasonId = season, isMissing = false, fields = ItemRepository.browseFields).content.items
	}

	/** The remote is on a season: its episodes are shown after a short rest, so passing over tabs loads nothing. */
	fun showSeason(season: UUID) {
		switching?.cancel()
		if (season == open) return
		val show = seriesId ?: return
		switching = scope.launch {
			delay(200)
			if (episodes[season] == null) try {
				episodes[season] = fetchEpisodes(show, season)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Exception) {
				Timber.w(e, "Could not load the episodes")
				return@launch
			}
			open = season
		}
	}

	private suspend fun loadRest(page: BaseItemDto) = coroutineScope {
		if (page.type != BaseItemKind.EPISODE) launch {
			similar = runCatching { withContext(Dispatchers.IO) { api.libraryApi.getSimilarItems(itemId = page.id, limit = 24, fields = ItemRepository.browseFields).content.items } }.getOrDefault(emptyList())
		}
		if ((page.specialFeatureCount ?: 0) > 0) launch {
			extras = runCatching { withContext(Dispatchers.IO) { api.userLibraryApi.getSpecialFeatures(page.id).content } }.getOrDefault(emptyList())
		}
	}

	private suspend fun loadFromUltiarr(page: BaseItemDto) = coroutineScope {
		val client = findClient() ?: return@coroutineScope
		seriesId?.let { show ->
			launch {
				runCatching { client.missingSeasons(show.toString()) }.onSuccess { m ->
					missing = m.takeIf { it.ref != null }
					tabs = merge(tabs.filterIsInstance<SeasonTab.Here>().map { it.season })
				}
			}
		}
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
				}.filter { it.parts.size > 1 }
				// Each set opens on this title, so what comes before and after it is in view.
				for (set in next) rowState("set-${set.name}", set.parts.indexOfFirst { it.item?.id == page.id } - 1)
				sets = next
			}.onFailure { Timber.w(it, "Could not load related titles") }
		}
	}

	fun choose(source: UUID) = scope.launch { runCatching { version = fetch(source) }.onFailure { Timber.w(it, "Could not load the version") } }
}
