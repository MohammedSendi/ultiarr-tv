package org.jellyfin.androidtv.ultiarr

import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.serializer.toUUIDOrNull
import java.util.UUID

/** A stretch of a season that is on Jellyfin; without [from] and [to] the whole season. */
internal data class Stretch(val season: BaseItemDto, val from: Int? = null, val to: Int? = null) {
	val whole get() = from == null && to == null
	fun holds(number: Int?) = whole || number != null && number >= (from ?: Int.MIN_VALUE) && number <= (to ?: Int.MAX_VALUE)
}

/** One entry above the episodes: a season, or a part of the series with a name of its own. */
internal sealed interface SeasonTab {
	val key: String
	val label: String

	class Here(override val key: String, override val label: String, val stretches: List<Stretch>) : SeasonTab {
		/** The season itself, when this is one season and nothing else. */
		val season get() = stretches.singleOrNull()?.takeIf { it.whole }?.season
		val special get() = stretches.all { it.season.indexNumber == 0 }
		val number get() = stretches.first().season.indexNumber
		private val whole get() = stretches.all { it.whole }
		val played get() = whole && stretches.all { it.season.userData?.played == true }
		/** Episodes not watched yet; 0 when that is not known without loading them. */
		val left get() = if (whole) stretches.sumOf { it.season.userData?.unplayedItemCount ?: 0 } else 0

		fun holds(episode: BaseItemDto) = stretches.any { s ->
			(episode.seasonId?.let { it == s.season.id } ?: (episode.parentIndexNumber == s.season.indexNumber)) && s.holds(episode.indexNumber)
		}
	}

	class Away(override val key: String, override val label: String, val show: MissingSeasons, val season: MissingSeason, val episodes: IntRange? = null) : SeasonTab {
		/** The name to use on the page that offers it; null for a plain season. */
		val name get() = label.takeIf { it != "Season ${season.season}" }
	}
}

/** A place in the row of episodes. */
internal sealed interface Slot {
	val key: String

	class Has(val episode: BaseItemDto) : Slot {
		override val key get() = episode.id.toString()
	}

	class Lacks(val season: Int, val episode: MissingEpisode) : Slot {
		override val key get() = "gap-$season-${episode.episode}"
	}

	/** More is missing than there is, so it takes one place instead of dozens. */
	class LacksMany(val gap: SeasonGap, val held: Int) : Slot {
		override val key get() = "gaps-${gap.season}-${gap.episodes.firstOrNull()?.episode}"
	}
}

/**
 * The seasons of a series in the order they are shown. With a [guide] they are its parts, in the [order] that was
 * chosen; whatever the guide does not know is still shown.
 */
internal fun layoutOf(seasons: List<BaseItemDto>, missing: MissingSeasons?, guide: SeriesGuide?, order: String): List<SeasonTab> {
	val away = missing?.seasons.orEmpty().distinctBy { it.season }.filter { missing?.hidden != true || it.listed || it.downloading || it.state == "upcoming" || it.state == "announced" }
	val present = seasons.filter { s -> !(s.childCount == 0 && missing?.seasons.orEmpty().any { it.season == s.indexNumber }) }
	fun plain(s: BaseItemDto) = SeasonTab.Here(s.id.toString(), s.name ?: "Season ${s.indexNumber ?: "?"}", listOf(Stretch(s)))
	fun gone(s: MissingSeason) = SeasonTab.Away("missing-${s.season}", "Season ${s.season}", missing!!, s)

	if (guide?.special != true) {
		val tabs = present.map { (it.indexNumber ?: Int.MAX_VALUE) to plain(it) } + away.map { it.season to gone(it) }
		// Specials come last: hardly anyone starts with them.
		return tabs.sortedBy { (number, _) -> if (number == 0) Int.MAX_VALUE - 1 else number }.map { it.second }
	}

	val used = HashSet<UUID>()
	val usedAway = HashSet<Int>()
	val parts = (guide.orders.firstOrNull { it.key == order } ?: guide.orders.firstOrNull())?.parts?.distinct() ?: guide.parts.indices.toList()
	val tabs = parts.mapNotNull { index ->
		val part = guide.parts.getOrNull(index) ?: return@mapNotNull null
		val here = part.pieces.mapNotNull { piece ->
			// A season that was not there when the guide was made is found by its number.
			val season = present.firstOrNull { it.id == piece.season?.toUUIDOrNull() } ?: present.firstOrNull { piece.number != null && it.indexNumber == piece.number && piece.season == null }
			season?.let { Stretch(it, piece.from, piece.to) }
		}
		if (here.isNotEmpty()) {
			used += here.map { it.season.id }
			SeasonTab.Here("part-$index", part.name, here)
		} else {
			val piece = part.pieces.firstOrNull() ?: return@mapNotNull null
			val season = away.firstOrNull { it.season == piece.number } ?: return@mapNotNull null
			usedAway += season.season
			SeasonTab.Away("part-$index", part.name, missing!!, season, if (piece.from != null && piece.to != null) piece.from..piece.to else null)
		}
	}
	return tabs + present.filter { it.id !in used }.map { plain(it) } + away.filter { it.season !in usedAway && present.none { s -> s.indexNumber == it.season } }.map { gone(it) }
}

/** The episodes of a tab with what is missing in between. */
internal fun slotsOf(tab: SeasonTab.Here, episodes: List<BaseItemDto>, missing: MissingSeasons?): List<Slot> {
	val has = episodes.map { Slot.Has(it) }
	if (missing == null || missing.hidden) return has
	val out = ArrayList<Slot>(has)
	for (stretch in tab.stretches) {
		val number = stretch.season.indexNumber ?: continue
		val gap = missing.gaps.firstOrNull { it.season == number } ?: continue
		val lacks = gap.episodes.distinctBy { it.episode }.filter { stretch.holds(it.episode) }
		if (lacks.isEmpty()) continue
		val mine = episodes.filter { it.seasonId == stretch.season.id || it.parentIndexNumber == number }
		val end = out.indexOfLast { it is Slot.Has && it.episode in mine } + 1
		if (lacks.count { it.state != "upcoming" } > mine.size) {
			out.add(end, Slot.LacksMany(gap.copy(episodes = lacks), mine.size))
			continue
		}
		for (episode in lacks) {
			val next = out.indexOfFirst { slot -> slot is Slot.Has && slot.episode in mine && (slot.episode.indexNumber ?: 0) > episode.episode }
			val last = out.indexOfLast { slot -> slot is Slot.Has && slot.episode in mine || slot is Slot.Lacks && slot.season == number } + 1
			out.add(if (next >= 0) next else last, Slot.Lacks(number, episode))
		}
	}
	return out
}

/**
 * What to watch next when the episodes are in an order of their own: the one left in the middle, else the first
 * unwatched one after the last that was watched.
 */
internal fun nextIn(episodes: List<BaseItemDto>): BaseItemDto? {
	val last = episodes.filter { it.userData?.lastPlayedDate != null }.maxByOrNull { it.userData!!.lastPlayedDate!! }
	if (last != null && (last.userData?.playbackPositionTicks ?: 0) > 0) return last
	val at = if (last != null) episodes.indexOf(last) else -1
	return episodes.drop(at + 1).firstOrNull { it.userData?.played != true }
		?: episodes.firstOrNull { it.userData?.played != true }
		?: episodes.firstOrNull()
}
