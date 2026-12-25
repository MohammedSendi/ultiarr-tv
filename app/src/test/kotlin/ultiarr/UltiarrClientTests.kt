package org.jellyfin.androidtv.ultiarr

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A server that gives one answer to everything and remembers the first line of what it was asked. */
private class OneAnswer(private val body: String, private val status: String = "200 OK") : AutoCloseable {
	private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
	val asked = CopyOnWriteArrayList<String>()
	val url = "http://127.0.0.1:${socket.localPort}"

	init {
		thread(isDaemon = true) {
			runCatching {
				while (true) socket.accept().use { peer ->
					val reader = peer.getInputStream().bufferedReader()
					asked += reader.readLine()
					var length = 0
					while (true) {
						val line = reader.readLine()
						if (line.isNullOrEmpty()) break
						if (line.startsWith("content-length:", ignoreCase = true)) length = line.substringAfter(":").trim().toInt()
					}
					repeat(length) { reader.read() }
					peer.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
				}
			}
		}
	}

	override fun close() = socket.close()
}

private val PERSON = UUID.fromString("01234567-89AB-cdef-0123-456789abcdef")

class UltiarrClientTests : FunSpec({
	test("a bare address gets http and the usual port") {
		UltiarrClient.normalize("192.168.1.5") shouldBe "http://192.168.1.5:8787"
		UltiarrClient.normalize(" 192.168.1.5:9000/ ") shouldBe "http://192.168.1.5:9000"
		UltiarrClient.normalize("nas.local") shouldBe "http://nas.local:8787"
	}

	test("a full address is kept as typed") {
		UltiarrClient.normalize("https://ultiarr.example.com") shouldBe "https://ultiarr.example.com"
		UltiarrClient.normalize("http://10.0.0.2:8787/") shouldBe "http://10.0.0.2:8787"
	}

	test("nothing usable gives nothing") {
		UltiarrClient.normalize("   ") shouldBe null
		UltiarrClient.normalize("http://") shouldBe null
	}

	test("ultiarr is looked for on the machine Jellyfin runs on") {
		UltiarrClient.guessFromJellyfin("https://192.168.1.5:8920/jellyfin") shouldBe "http://192.168.1.5:8787"
		UltiarrClient.guessFromJellyfin(null) shouldBe null
	}

	test("suggestions are asked for the person signed in, by an id without dashes") {
		OneAnswer("""{"state":"ready","items":[{"id":"tt1"},{"id":"tt1"},{"id":"tt1","kind":"show"}]}""").use { server ->
			val client = UltiarrClient(server.url)
			client.recommendations(PERSON).items.map { it.key } shouldBe listOf("movie-tt1", "show-tt1")
			client.refreshRecommendations(PERSON)
			client.recommendations(null)
			server.asked.toList() shouldBe listOf(
				"GET /api/discover/recommendations?user=0123456789abcdef0123456789abcdef HTTP/1.1",
				"POST /api/discover/recommendations?user=0123456789abcdef0123456789abcdef HTTP/1.1",
				"GET /api/discover/recommendations HTTP/1.1",
			)
		}
	}

	test("an answer that is not ultiarr's is an ordinary error") {
		OneAnswer("<html>Sign in</html>").use { shouldThrow<UltiarrException> { UltiarrClient(it.url).discover(emptyMap()) } }
		OneAnswer("""{"error":"No"}""", "400 Bad Request").use { shouldThrow<UltiarrException> { UltiarrClient(it.url).discover(emptyMap()) }.message shouldBe "No" }
	}

	test("a call that is cancelled ends at once") {
		// Accepts the connection and never answers.
		ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { silent ->
			val call = async { UltiarrClient("http://127.0.0.1:${silent.localPort}").discover(emptyMap()) }
			delay(200)
			val before = System.currentTimeMillis()
			call.cancelAndJoin()
			(System.currentTimeMillis() - before) shouldBeLessThan 2000L
			shouldThrow<CancellationException> { call.await() }
		}
	}

	test("a download is only taken from the server itself, and only whole") {
		val file = kotlin.io.path.createTempFile().toFile()
		OneAnswer("12345").use { server ->
			val client = UltiarrClient(server.url)
			shouldThrow<UltiarrException> { client.download("@elsewhere/app.apk", file, 5) {} }
			shouldThrow<UltiarrException> { client.download("/app.apk", file, 9) {} }
			client.download("/app.apk", file, 5) {}
			file.readText() shouldBe "12345"
		}
		file.delete()
	}

	test("an update has to be this app and newer") {
		updateProblem("a.b", 5, "a.b", 4) shouldBe null
		(updateProblem("a.b", 4, "a.b", 4) != null) shouldBe true
		(updateProblem("a.c", 5, "a.b", 4) != null) shouldBe true
		(updateProblem(null, 0, "a.b", 4) != null) shouldBe true
	}
})
