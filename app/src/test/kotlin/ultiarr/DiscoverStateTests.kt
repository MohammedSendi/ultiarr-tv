package org.jellyfin.androidtv.ultiarr

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.UUID

private fun titles(vararg ids: Int) = ids.map { DiscoverItem(id = "tt$it", title = "Title $it") }
private fun DiscoverState.ids() = items.map { it.id.removePrefix("tt").toInt() }

/** Everything runs as far as it can straight away, so the tests see each step. */
private fun stateOf(client: UltiarrClient) = DiscoverState(CoroutineScope(Dispatchers.Unconfined), client)

class DiscoverStateTests : FunSpec({
	test("pages follow each other and a title is shown once") {
		val client = mockk<UltiarrClient>()
		coEvery { client.discover(match { it["page"] == "1" }) } returns DiscoverReply(items = titles(1, 2), total = 5.0, hasMore = true)
		coEvery { client.discover(match { it["page"] == "2" }) } returns DiscoverReply(items = titles(2, 3), total = 5.0, hasMore = false)
		val state = stateOf(client)
		state.open(DiscoverTab.Movies)
		state.loadMore()
		state.ids() shouldContainExactly listOf(1, 2, 3)
		state.loadMore()
		coVerify(exactly = 2) { client.discover(any()) }
	}

	test("a page without anything new is not the end of the list") {
		val client = mockk<UltiarrClient>()
		coEvery { client.discover(any()) } answers { DiscoverReply(hasMore = true) }
		coEvery { client.discover(match { it["page"] == "3" }) } returns DiscoverReply(items = titles(7), hasMore = true)
		val state = stateOf(client)
		state.open(DiscoverTab.Anime)
		state.ids() shouldContainExactly listOf(7)
		state.hasMore shouldBe true
		// Nothing for many pages on end is.
		state.loadMore()
		state.hasMore shouldBe false
		state.loading shouldBe false
	}

	test("changing a filter during a load leaves nothing of the old list behind") {
		val slow = CompletableDeferred<Unit>()
		val new = CompletableDeferred<DiscoverReply>()
		val client = mockk<UltiarrClient>()
		// The old request goes on after it was cancelled and then fails, as a network call may.
		coEvery { client.discover(match { it["sort"] == "trending" }) } coAnswers {
			withContext(NonCancellable) { slow.await() }
			throw UltiarrException("too late")
		}
		coEvery { client.discover(match { it["sort"] == "rating" }) } coAnswers { new.await() }
		val state = stateOf(client)
		state.open(DiscoverTab.Movies)
		state.change(state.filters.copy(sort = "rating"))
		slow.complete(Unit)
		state.loading shouldBe true
		state.error shouldBe null
		new.complete(DiscoverReply(items = titles(4), hasMore = true))
		state.loading shouldBe false
		state.ids() shouldContainExactly listOf(4)
		state.hasMore shouldBe true
	}

	test("after an error the same page is asked for again") {
		val client = mockk<UltiarrClient>()
		var down = true
		coEvery { client.discover(match { it["page"] == "1" }) } returns DiscoverReply(items = titles(1), hasMore = true)
		coEvery { client.discover(match { it["page"] == "2" }) } answers { if (down) throw UltiarrException("down") else DiscoverReply(items = titles(2)) }
		val state = stateOf(client)
		state.open(DiscoverTab.Tv)
		state.loadMore()
		state.error shouldBe "down"
		state.loadMore()
		down = false
		state.retry()
		state.error shouldBe null
		state.ids() shouldContainExactly listOf(1, 2)
	}

	test("suggestions belong to the person who is signed in") {
		val (one, two) = UUID(0, 1) to UUID(0, 2)
		val client = mockk<UltiarrClient>()
		coEvery { client.recommendations(one) } returns Recommendations("ready", titles(1))
		coEvery { client.recommendations(two) } returns Recommendations("working")
		val state = stateOf(client)
		state.start(one)
		state.start(one)
		state.ids() shouldContainExactly listOf(1)
		coVerify(exactly = 1) { client.recommendations(one) }
		state.start(two)
		state.ids() shouldBe emptyList()
		state.thinking shouldBe true
		state.loading shouldBe false
		state.open(DiscoverTab.ForYou)
	}

	test("suggestions that take a while are picked up, also after a hiccup") {
		val answers = ArrayDeque(listOf<Recommendations?>(Recommendations("working"), null, Recommendations("working", titles(1)), Recommendations("ready", titles(2))))
		val seen = mutableListOf<String>()
		val pauses = mutableListOf<Long>()
		followRecommendations({ answers.removeFirst() ?: throw UltiarrException("down") }, { pauses += it }) { seen += "${it.state} ${it.items.size}" }
		seen shouldContainExactly listOf("working 0", "working 1", "ready 1")
		pauses shouldContainExactly listOf(5000L, 10000L, 15000L)
	}

	test("the line under the filters says what is there") {
		countLine(60, 43210, true) shouldBe "Showing 60 of 43,210. More load as you go down."
		countLine(60, null, true) shouldBe "Showing 60 so far. More load as you go down."
		countLine(98, 100, false) shouldBe "98 titles"
	}
})
