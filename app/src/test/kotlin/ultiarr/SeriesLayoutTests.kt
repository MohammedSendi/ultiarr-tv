package org.jellyfin.androidtv.ultiarr

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.jellyfin.sdk.model.api.BaseItemDto
import org.jellyfin.sdk.model.api.BaseItemKind
import org.jellyfin.sdk.model.api.MediaType
import org.jellyfin.sdk.model.api.UserItemDataDto
import java.time.LocalDateTime
import java.util.UUID

private fun season(number: Int) = BaseItemDto(id = UUID(1, number.toLong()), type = BaseItemKind.SEASON, mediaType = MediaType.UNKNOWN, indexNumber = number, name = "Season $number")
private fun episode(season: Int, number: Int, played: Boolean = false, at: Long = 0, day: Int? = null) = BaseItemDto(
	id = UUID(2, season * 1000L + number), type = BaseItemKind.EPISODE, mediaType = MediaType.VIDEO, indexNumber = number, parentIndexNumber = season, seasonId = UUID(1, season.toLong()),
	userData = UserItemDataDto(playbackPositionTicks = at, playCount = 0, isFavorite = false, played = played, lastPlayedDate = day?.let { LocalDateTime.of(2026, 1, it, 0, 0) }, key = "", itemId = UUID(0, 0)),
)
private fun List<Slot>.names() = map { slot -> when (slot) { is Slot.Has -> "${slot.episode.indexNumber}"; is Slot.Lacks -> "-${slot.episode.episode}"; is Slot.LacksMany -> "+${slot.gap.episodes.size}" } }

class SeriesLayoutTests : FunSpec({
	val guide = SeriesGuide(
		special = true,
		parts = listOf(
			GuidePart("Phantom Blood", listOf(GuidePiece(number = 1, from = 1, to = 9))),
			GuidePart("Battle Tendency", listOf(GuidePiece(number = 1, from = 10, to = 26))),
			GuidePart("Stardust", listOf(GuidePiece(season(2).id.toString(), 2), GuidePiece(season(3).id.toString(), 3))),
		),
		orders = listOf(GuideOrder("release", "Release order", listOf(0, 1, 2)), GuideOrder("story", "Story order", listOf(2, 0, 1))),
	)

	test("ordinary seasons go by number with specials last") {
		layoutOf(listOf(season(0), season(2)), MissingSeasons(ref = "x", seasons = listOf(MissingSeason(season = 1, state = "out"))), null, "release").map { it.label } shouldBe listOf("Season 1", "Season 2", "Season 0")
	}

	test("a season of two parts and a part of two seasons") {
		val tabs = layoutOf(listOf(season(1), season(2), season(3), season(4)), null, guide, "story")
		tabs.map { it.label } shouldBe listOf("Stardust", "Phantom Blood", "Battle Tendency", "Season 4")
		(tabs[1] as SeasonTab.Here).holds(episode(1, 9)) shouldBe true
		(tabs[2] as SeasonTab.Here).holds(episode(1, 9)) shouldBe false
		(tabs[0] as SeasonTab.Here).holds(episode(3, 1)) shouldBe true
	}

	test("parts that are not there are offered with their own episodes") {
		val missing = MissingSeasons(ref = "x", seasons = listOf(MissingSeason(season = 1, state = "out")))
		val tab = layoutOf(listOf(season(2), season(3)), missing, guide, "release").first() as SeasonTab.Away
		tab.name shouldBe "Phantom Blood"
		tab.episodes shouldBe 1..9
	}

	test("missing episodes stand where they belong") {
		val tab = SeasonTab.Here("a", "Season 1", listOf(Stretch(season(1))))
		fun missing(vararg n: Int, hidden: Boolean = false) = MissingSeasons(ref = "x", hidden = hidden, gaps = listOf(SeasonGap(1, 4, n.map { MissingEpisode(it) })))
		val here = listOf(1, 2, 4, 5).map { episode(1, it) }
		slotsOf(tab, here, missing(3, 6, 7)).names() shouldBe listOf("1", "2", "-3", "4", "5", "-6", "-7")
		slotsOf(tab, here, missing(3, 6, 7, 8, 9)).names() shouldBe listOf("1", "2", "4", "5", "+5")
		slotsOf(tab, here, missing(3, hidden = true)).names() shouldBe listOf("1", "2", "4", "5")
	}

	test("the next one follows the last one watched") {
		nextIn(listOf(episode(5, 1), episode(1, 1, played = true, day = 3), episode(1, 2)))!!.indexNumber shouldBe 2
		nextIn(listOf(episode(1, 1, played = true, day = 1), episode(1, 2, at = 50, day = 2), episode(1, 3)))!!.indexNumber shouldBe 2
		nextIn(listOf(episode(1, 1), episode(1, 2)))!!.indexNumber shouldBe 1
	}

	test("no two entries share a key, whatever the server sends") {
		val twice = guide.copy(orders = listOf(GuideOrder("release", "Release order", listOf(0, 1, 1, 2))))
		layoutOf(listOf(season(1), season(2)), MissingSeasons(seasons = listOf(MissingSeason(9), MissingSeason(9))), twice, "release").map { it.key }.let { it shouldBe it.distinct() }
		val split = SeasonTab.Here("a", "Part", listOf(Stretch(season(1), 1, 9), Stretch(season(1), 20, 29)))
		val gone = MissingSeasons(ref = "x", gaps = listOf(SeasonGap(1, 0, ((1..9) + (20..29) + listOf(3)).map { MissingEpisode(it) })))
		slotsOf(split, emptyList(), gone).map { it.key }.let { it.size shouldBe 2; it shouldBe it.distinct() }
	}
})
