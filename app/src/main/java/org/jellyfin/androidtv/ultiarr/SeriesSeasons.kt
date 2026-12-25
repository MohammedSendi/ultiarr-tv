package org.jellyfin.androidtv.ultiarr

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.leanback.app.RowsSupportFragment
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.Row
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jellyfin.androidtv.data.repository.ItemRepository
import org.jellyfin.androidtv.ui.itemhandling.BaseItemDtoBaseRowItem
import org.jellyfin.androidtv.ui.itemhandling.ItemRowAdapter
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.presentation.CardPresenter
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.androidtv.ui.browsing.BrowsingUtils
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.itemsApi
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import timber.log.Timber
import java.util.UUID
import java.util.WeakHashMap

/** One season on the row of season tabs. */
class SeasonTab(val season: BaseItemDto) {
	var open = false
	val label: String
		get() {
			val unwatched = season.userData?.unplayedItemCount ?: 0
			val name = season.name ?: "Season ${season.indexNumber ?: ""}"
			return if (season.userData?.played == true) "$name  ✓" else if (unwatched > 0) "$name  ·  $unwatched" else name
		}
}

/** The two rows of seasons and episodes, told apart from the other rows of a page. */
private class SeasonsRow(title: String, adapter: MutableObjectAdapter<*>) : ListRow(HeaderItem(title), adapter)

/** Season tabs: the open season is filled in, the one under the remote is white. */
class SeasonTabPresenter : Presenter() {
	private val bound = WeakHashMap<TextView, SeasonTab>()

	override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
		val density = parent.resources.displayMetrics.density
		val view = TextView(parent.context).apply {
			layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, (38 * density).toInt())
			setPadding((18 * density).toInt(), 0, (18 * density).toInt(), 0)
			gravity = Gravity.CENTER
			textSize = 15f
			typeface = Typeface.DEFAULT_BOLD
			isFocusable = true
			isFocusableInTouchMode = true
		}
		// The row wraps this view and hands its wrapper to the listener, so the tab itself is used here.
		view.setOnFocusChangeListener { _, _ -> style(view) }
		return ViewHolder(view)
	}

	override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
		val view = viewHolder.view as TextView
		val tab = item as? SeasonTab ?: return
		bound[view] = tab
		view.text = tab.label
		style(view)
	}

	override fun onUnbindViewHolder(viewHolder: ViewHolder) {
		bound.remove(viewHolder.view as TextView)
	}

	fun refresh() = bound.keys.toList().forEach { view ->
		view.text = bound[view]?.label
		style(view)
	}

	private fun style(view: TextView) {
		val open = bound[view]?.open == true
		val density = view.resources.displayMetrics.density
		view.background = GradientDrawable().apply {
			cornerRadius = 19 * density
			setColor(if (view.isFocused) Color.WHITE else if (open) 0xFF6A5AE0.toInt() else 0x33FFFFFF)
		}
		view.setTextColor(if (view.isFocused) Color.BLACK else Color.WHITE)
	}
}

/** An episode card that reads "3. Title" with its length under it, as the series name is already on the page. */
class EpisodeRowItem(item: BaseItemDto, private val mark: String? = null) : BaseItemDtoBaseRowItem(item, false, true) {
	override fun getCardName(context: Context): String? {
		val item = baseItem ?: return null
		val number = item.indexNumber?.let { n -> item.indexNumberEnd?.takeIf { it != n }?.let { "$n-$it" } ?: "$n" }
		return listOfNotNull(number?.let { "$it." }, item.name).joinToString(" ")
	}

	override fun getSubText(context: Context): String? {
		val item = baseItem ?: return null
		val minutes = item.runTimeTicks?.let { it / 600_000_000 }?.takeIf { it > 0 }
		val aired = item.premiereDate?.toLocalDate()?.toString()
		return listOfNotNull(mark, minutes?.let { "$it min" }, aired).joinToString("  ·  ")
	}
}

/**
 * The seasons and episodes of a series, on its own page and on the page of each of its episodes: a row of
 * season tabs and, right under it, the episodes of the season the remote is on. Nothing has to be opened to
 * move between seasons. A series opens with the remote on the next episode to play.
 */
class SeriesSeasons(
	private val fragment: Fragment,
	private val api: ApiClient,
	/** The series or episode the page is about. */
	private val page: BaseItemDto,
	private val rows: MutableObjectAdapter<Row>,
	private val rowsFragment: RowsSupportFragment,
	private val navigation: NavigationRepository,
) {
	private val current = page.takeIf { it.type == BaseItemKind.EPISODE }
	private val seriesId: UUID = page.seriesId?.takeIf { current != null } ?: page.id
	private var nextId: UUID? = null
	private val tabPresenter = SeasonTabPresenter()
	private val tabs = MutableObjectAdapter<SeasonTab>(tabPresenter)
	private val episodes = MutableObjectAdapter<EpisodeRowItem>(CardPresenter(true, 130))
	private val tabsRow = SeasonsRow("Seasons", tabs)
	private var episodesRow = SeasonsRow("Episodes", episodes)
	private val loaded = HashMap<UUID, List<BaseItemDto>>()
	private var open: SeasonTab? = null
	private var pending: Job? = null

	/** Adds the rows where the page is being built, and fills them once the server has answered. */
	fun attach() {
		rows.add(tabsRow)
		rows.add(episodesRow)
		fragment.lifecycleScope.launch {
			try {
				val seasons = withContext(Dispatchers.IO) {
					api.tvShowsApi.getSeasons(seriesId = seriesId, fields = ItemRepository.itemFields).content.items
				}
				val next = withContext(Dispatchers.IO) {
					runCatching { api.tvShowsApi.getNextUp(seriesId = seriesId, limit = 1).content.items.firstOrNull() }.getOrNull()
				}
				nextId = next?.id
				if (seasons.isEmpty()) {
					rows.remove(tabsRow)
					rows.remove(episodesRow)
					return@launch
				}
				val list = seasons.map { SeasonTab(it) }
				list.forEach { tabs.add(it) }
				if (list.size < 2) rows.remove(tabsRow)
				// Start on the season being watched; otherwise the first one that is not the specials.
				val back = takePlace(page.id)?.takeIf { b -> current != null || next == null || b.season != next.seasonId || !fetch(b.season).any { it.id == b.episode && it.userData?.played == true } }
				val start = list.firstOrNull { it.season.id == back?.season }
					?: list.firstOrNull { it.season.id == (current?.seasonId ?: next?.seasonId) }
					?: list.firstOrNull { (it.season.indexNumber ?: 0) > 0 && it.season.userData?.played != true }
					?: list.firstOrNull { (it.season.indexNumber ?: 0) > 0 }
					?: list.first()
				// On a series the remote goes straight to the next episode, unless it was already moved elsewhere. On an
				// episode it stays on Play, with the list standing on the episode after this one.
				val enter = back != null || (current == null && start.season.userData?.played != true && rowsFragment.selectedPosition <= 0)
				val following = current?.let { c -> fetch(start.season.id).also { loaded[start.season.id] = it }.let { l -> l.getOrNull(l.indexOfFirst { it.id == c.id } + 1) ?: c }.id }
				show(start, focusEpisode = back?.episode ?: following ?: next?.id, enter = enter)
				if (list.size >= 2) selectIn(tabsRow, list.indexOf(start))
			} catch (e: Exception) {
				Timber.w(e, "Could not load the seasons")
				rows.remove(tabsRow)
				rows.remove(episodesRow)
			}
		}
	}

	/** Called when the remote lands on anything on the page. */
	fun onSelected(item: Any?) {
		val tab = item as? SeasonTab ?: return
		if (tab === open) return
		pending?.cancel()
		pending = fragment.lifecycleScope.launch {
			delay(220)
			show(tab, focusEpisode = null)
		}
	}

	/** True when the press was on one of these rows and has been dealt with. */
	fun onClicked(item: Any?): Boolean = when (item) {
		is SeasonTab -> {
			// OK on a season goes down into its episodes.
			val index = rows.indexOf(episodesRow)
			if (index >= 0) rowsFragment.setSelectedPosition(index, true)
			true
		}

		is EpisodeRowItem -> {
			item.baseItem?.id?.let { id ->
				if (id == current?.id) return true
				open?.let { places[page.id] = Place(it.season.id, id) }
				navigation.navigate(Destinations.itemDetails(id))
			}
			true
		}

		else -> false
	}

	/** After coming back from an episode: what was watched has changed. */
	fun refresh() {
		val tab = open ?: return
		fragment.lifecycleScope.launch {
			runCatching {
				val fresh = withContext(Dispatchers.IO) {
					api.tvShowsApi.getSeasons(seriesId = seriesId, fields = ItemRepository.itemFields).content.items
				}
				// The tabs keep their order; only their counts are refreshed.
				val current = tabs.toList()
				if (fresh.map { it.id } == current.map { it.season.id }) {
					val replaced = fresh.map { s -> SeasonTab(s).also { it.open = s.id == tab.season.id } }
					tabs.replaceAll(replaced, { a, b -> a.season.id == b.season.id }, { a, b -> a.label == b.label && a.open == b.open })
					open = replaced.firstOrNull { it.open } ?: open
					tabPresenter.refresh()
				}
				val list = fetch(tab.season.id)
				loaded[tab.season.id] = list
				episodes.replaceAll(list.map(::card), { a, b -> a.baseItem?.id == b.baseItem?.id }, { a, b -> a.baseItem?.userData == b.baseItem?.userData })
			}
		}
	}

	private fun card(item: BaseItemDto) = EpisodeRowItem(item, when (item.id) {
		current?.id -> "This episode"
		nextId -> "Next to play"
		else -> null
	})

	private suspend fun fetch(seasonId: UUID): List<BaseItemDto> = withContext(Dispatchers.IO) {
		api.tvShowsApi.getEpisodes(seriesId = seriesId, seasonId = seasonId, fields = ItemRepository.itemFields).content.items
	}

	private suspend fun show(tab: SeasonTab, focusEpisode: UUID?, enter: Boolean = false) {
		val list = try {
			loaded[tab.season.id] ?: fetch(tab.season.id).also { loaded[tab.season.id] = it }
		} catch (e: Exception) {
			Timber.w(e, "Could not load the episodes")
			return
		}
		open?.open = false
		tab.open = true
		open = tab
		tabPresenter.refresh()

		episodes.replaceAll(list.map(::card), { _, _ -> false })
		val index = rows.indexOf(episodesRow)
		val count = "${list.size} episode${if (list.size == 1) "" else "s"}"
		val title = if (tabs.size() >= 2) "${tab.season.name ?: "Episodes"}  ·  $count" else count
		episodesRow = SeasonsRow(title, episodes)
		if (index >= 0) rows.set(index, episodesRow)

		// Open the row at the next episode to watch, or the first one not seen yet.
		val target = list.indexOfFirst { it.id == focusEpisode }.takeIf { it >= 0 }
			?: list.indexOfFirst { it.userData?.played != true }.takeIf { it > 0 }
			?: 0
		selectIn(episodesRow, target, enter)
	}

	/**
	 * Moves a row to one of its cards; with [enter] the remote goes there too. The row is drawn a moment after it
	 * is added or replaced and starts at its first card then, so this waits until exactly this row is on screen.
	 */
	private fun selectIn(row: ListRow, position: Int, enter: Boolean = false) {
		if (position < 0) return
		fragment.lifecycleScope.launch {
			repeat(20) {
				delay(100)
				val index = rows.indexOf(row)
				if (index < 0) return@launch
				if (enter && rowsFragment.selectedPosition != index) rowsFragment.setSelectedPosition(index, false)
				val holder = rowsFragment.getRowViewHolder(index) as? ListRowPresenter.ViewHolder
				if (holder != null && holder.row === row && (holder.gridView.adapter?.itemCount ?: 0) > position) {
					holder.gridView.selectedPosition = position
					if (enter) holder.gridView.requestFocus()
					return@launch
				}
			}
		}
	}

	/** The episode that was opened from a page, so that Back returns to it. */
	private class Place(val season: UUID, val episode: UUID, val at: Long = System.currentTimeMillis())

	companion object {
		private val places = HashMap<UUID, Place>()

		/** Only for a while: opening the series again another day starts at the next episode. */
		private fun takePlace(page: UUID): Place? = places.remove(page)?.takeIf { System.currentTimeMillis() - it.at < 3 * 3600_000L }

		/**
		 * Films and series that belong with this one (a franchise, a story split over several entries), in the
		 * order to watch them. ultiarr works the sets out; without it the row simply does not appear.
		 */
		@JvmStatic
		fun attachRelated(fragment: Fragment, api: ApiClient, item: BaseItemDto, rows: MutableObjectAdapter<Row>) {
			if (item.type != BaseItemKind.MOVIE && item.type != BaseItemKind.SERIES) return
			fragment.lifecycleScope.launch {
				runCatching {
					val context = fragment.requireContext()
					val client = UltiarrClient.find(context, api.baseUrl) ?: return@launch
					val related = client.related(item.id.toString())
					val ids = related.items.mapNotNull { it.id.toUUIDOrNull() }
					if (related.name == null || ids.size < 2) return@launch
					val found = withContext(Dispatchers.IO) {
						api.itemsApi.getItems(ids = ids, fields = ItemRepository.itemFields).content.items
					}.associateBy { it.id }
					val ordered = ids.mapNotNull { found[it] }
					if (ordered.size < 2 || !fragment.isAdded) return@launch
					val adapter = ItemRowAdapter(context, ordered, CardPresenter(), rows, true)
					val row = ListRow(HeaderItem("${related.name}  ·  in watch order"), adapter)
					// Under the seasons and episodes of a series, straight under the details of a film.
					val after = (0 until rows.size()).lastOrNull { rows.get(it) is SeasonsRow }
					rows.add(minOf(rows.size(), (after ?: 0) + 1), row)
					adapter.setRow(row)
					adapter.Retrieve()
					// Stand on the title being looked at, so what comes before and after is in view.
					val position = ordered.indexOfFirst { it.id == item.id }
					if (position > 0 && fragment is RelatedHost) fragment.selectInRow(row, position)
				}.onFailure { Timber.w(it, "Could not load related titles") }
			}
		}
	}
}

/** A page that can move one of its rows to a given card. */
interface RelatedHost {
	fun selectInRow(row: Row, position: Int)
}
