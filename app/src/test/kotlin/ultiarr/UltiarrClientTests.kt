package org.jellyfin.androidtv.ultiarr

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class UltiarrClientTests : FunSpec({
	test("a bare address gets http and the usual port") {
		UltiarrClient.normalize("192.168.1.20") shouldBe "http://192.168.1.20:8787"
		UltiarrClient.normalize(" 192.168.1.20:9000/ ") shouldBe "http://192.168.1.20:9000"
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
})
