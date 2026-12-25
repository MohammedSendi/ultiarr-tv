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
import org.jellyfin.androidtv.ui.navigation.Destinations
import org.jellyfin.androidtv.ui.navigation.NavigationRepository
import org.jellyfin.androidtv.ui.presentation.CardPresenter
import org.jellyfin.androidtv.ui.presentation.MutableObjectAdapter
import org.jellyfin.sdk.api.client.ApiClient
import org.jellyfin.sdk.api.client.extensions.tvShowsApi
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import timber.log.Timber
import java.util.UUID
import java.util.WeakHashMap

/** A tab on the row of seasons. */
sealed interface AnyTab {
	val label: String
	val open: Boolean
}

/** A season that is not on Jellyfin: opens a page to add it. */
class MissingTab(val show: MissingSeasons, val season: MissingSeason) : AnyTab {
	override val open = false
	override val label: String
		get() = "Season ${season.season}  ·  " + when {
			season.downloading -> "Downloading"
			season.listed -> "On your list"
			season.state == "announced" -> "Announced"
			season.state == "upcoming" -> season.date?.let { shortDate(it) } ?: "Coming"
			else -> "+ Get it"
		}
}

/** One season on the row of season tabs. */
class SeasonTab(val season: BaseItemDto) : AnyTab {
	override var open = false
	override val label: String
		get() {
			val unwatched = season.userData?.unplayedItemCount ?: 0
			val name = season.name ?: "Season ${season.indexNumber ?: ""}"
			return if (season.userData?.played == true) "$name  ✓" else if (unwatched > 0) "$name  ·  $unwatched" else name
		}
}

/** The two rows of seasons and episodes, told apart from the other rows of a page. */
internal class SeasonsRow(title: String, adapter: MutableObjectAdapter<*>) : ListRow(HeaderItem(title), adapter)

/** Season tabs: the open season is filled in, the one under the remote is white. */
class SeasonTabPresenter : Presenter() {
	private val bound = WeakHashMap<TextView, AnyTab>()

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
		val tab = item as? AnyTab ?: return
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
			setColor(if (view.isFocused) Color.WHITE else if (open) 0xFF6A5AE0.toInt() else if (bound[view] is MissingTab) 0x14FFFFFF else 0x33FFFFFF)
		}
		view.setTextColor(if (view.isFocused) Color.BLACK else if (bound[view] is MissingTab) 0xB3FFFFFF.toInt() else Color.WHITE)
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
	private val tabs = MutableObjectAdapter<AnyTab>(tabPresenter)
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
				val enter = !RelatedRows.returningTo(page.id) && (back != null || (current == null && start.season.userData?.played != true && rowsFragment.selectedPosition <= 0))
				val following = current?.let { c -> fetch(start.season.id).also { loaded[start.season.id] = it }.let { l -> l.getOrNull(l.indexOfFirst { it.id == c.id } + 1) ?: c }.id }
				show(start, focusEpisode = back?.episode ?: following ?: next?.id, enter = enter)
				if (list.size >= 2) selectIn(tabsRow, list.indexOf(start))
				addMissing()
			} catch (e: Exception) {
				Timber.w(e, "Could not load the seasons")
				rows.remove(tabsRow)
				rows.remove(episodesRow)
			}
		}
	}

	/** Seasons that exist or are coming but are not here, in their place between the others. */
	private suspend fun addMissing() = runCatching {
		val client = UltiarrClient.find(fragment.requireContext(), api.baseUrl) ?: return@runCatching
		val show = client.missingSeasons(seriesId.toString())
		if (show.ref == null || show.seasons.isEmpty() || !fragment.isAdded) return@runCatching
		(tabs.toList().indices.reversed()).forEach { if (tabs.get(it) is MissingTab) tabs.removeAt(it, 1) }
		for (season in show.seasons) {
			val before = tabs.toList().indexOfLast { tab ->
				when (tab) {
					is SeasonTab -> (tab.season.indexNumber ?: 0) < season.season
					is MissingTab -> tab.season.season < season.season
				}
			}
			tabs.add(before + 1, MissingTab(show, season))
		}
		// A series with one season has no tabs until there is a second one to show.
		if (rows.indexOf(tabsRow) < 0) rows.indexOf(episodesRow).takeIf { it >= 0 }?.let { rows.add(it, tabsRow) }
	}.onFailure { Timber.w(it, "Could not look for missing seasons") }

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
		is MissingTab -> {
			navigation.navigate(TitleFragment.of(item.show, item.season))
			true
		}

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
				val current = tabs.toList().filterIsInstance<SeasonTab>()
				if (fresh.map { it.id } == current.map { it.season.id }) {
					val replaced = fresh.map { s -> SeasonTab(s).also { it.open = s.id == tab.season.id } }
					tabs.replaceAll(replaced, { a, b -> a is SeasonTab && b is SeasonTab && a.season.id == b.season.id }, { a, b -> a.label == b.label && a.open == b.open })
					open = replaced.firstOrNull { it.open } ?: open
					tabPresenter.refresh()
					addMissing()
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
	}
}
