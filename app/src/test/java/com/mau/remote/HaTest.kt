package com.mau.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HaTest {
    @Test fun tokenCheck() {
        assertTrue(Ha.authorized("Bearer abc", "abc"))
        assertFalse(Ha.authorized("Bearer abd", "abc"))
        assertFalse(Ha.authorized("abc", "abc"))
        assertFalse(Ha.authorized(null, "abc"))
    }

    private val m = Clips.parse("""{"version":3,"clips":{"greet_luna":{"es":"/local/jarvis/greetings/luna_es.flac","en":"/local/jarvis/greetings/luna_en.flac"},"offline":{"es":"offline_es.flac"}},
        "reactions":{"luna":{"pensando":"/local/jarvis/reactions/luna_pensando.mp4"}}}""")

    @Test fun manifestParses() {
        assertEquals("3", m.version)
        assertEquals(setOf("greet_luna", "offline"), m.clips.keys)
        assertEquals("/local/jarvis/reactions/luna_pensando.mp4", m.reactions["luna"]!!["pensando"])
        assertTrue(m.alpha.isEmpty())
        assertEquals("a.webp", Clips.parse("""{"version":2,"reactions_alpha":{"luna":{"working":"a.webp"}}}""").alpha["luna"]!!["working"])
    }

    @Test fun pickFallsBackToTheOtherLanguage() {
        assertEquals("en" to "/local/jarvis/greetings/luna_en.flac", Clips.pick(m, "greet_luna", "en"))
        assertEquals("es" to "offline_es.flac", Clips.pick(m, "offline", "en"))
        assertNull(Clips.pick(m, "nope", "es"))
    }

    @Test fun pathsResolveAgainstHa() {
        assertEquals("http://ha:8123/local/jarvis/greetings/luna_es.flac", Clips.resolve("http://ha:8123/", "/local/jarvis/greetings/luna_es.flac"))
        assertEquals("http://ha:8123/local/jarvis/clips/offline_es.flac", Clips.resolve("http://ha:8123", "offline_es.flac"))
    }

    @Test fun reactionStates() {
        Ha.react("thinking"); assertEquals("thinking", Ha.reactionState)
        assertTrue(runCatching { Ha.react("listening") }.isFailure)
        Ha.react("off")
    }

    @Test fun ringKeysOnly() {
        assertEquals(9, Ha.KEYS.size)
        listOf("home", "recents", "notifications", "next", "mute").forEach { assertTrue(it !in Ha.KEYS) }
    }
}

class ReactionTest {
    @Test fun statesPickTheReactionVideos() {
        assertEquals("pensando", Reaction.video("thinking"))
        assertEquals("working", Reaction.video("answering"))
        assertNull(Reaction.video("off"))
    }

    @Test fun pillTextFollowsTheLanguage() {
        assertEquals("Luna está pensando…", Reaction.text("thinking", true))
        assertEquals("Luna is answering…", Reaction.text("answering", false))
    }
}

class PairTest {
    @Test fun pairRequestShape() {
        val ok = org.json.JSONObject().put("nonce", "0123456789abcdef0123456789ABCDEF").put("code", "4831")
        assertNull(Ha.pairCheck(ok))
        assertNull(Ha.pairCheck(org.json.JSONObject().put("name", "Home Assistant"))) // art_player 0.2.0 sends neither
        assertNull(Ha.pairCheck(org.json.JSONObject().put("name", "Home Assistant"))) // art_player 0.2.0 sends neither
        assertEquals("nonce must be 32 hex", Ha.pairCheck(org.json.JSONObject(ok.toString()).put("nonce", "xyz")))
        assertEquals("code must be 4 digits", Ha.pairCheck(org.json.JSONObject(ok.toString()).put("code", "48a1")))
    }
}

class DiscoverTest {
    @Test fun hostAndPortWinElseInternalUrl() {
        assertEquals("http://10.0.0.5:8123", Ha.discovered("http://homeassistant.local:8123/", "10.0.0.5", 8123))
        assertEquals("http://homeassistant.local:8123", Ha.discovered("http://homeassistant.local:8123/", null, 8123))
        assertEquals("http://10.0.0.5:8123", Ha.discovered(null, "10.0.0.5", 8123))
        assertEquals("http://10.0.0.5:8123", Ha.discovered("garbage", "10.0.0.5", 0))
        assertNull(Ha.discovered(null, null, 8123))
    }
}

class KeyTest {
    @Test fun darkSkyGoesClearColoursStay() {
        assertEquals(0f, Reaction.keyedAlpha(20, 10, 40), 0f)     // the videos' dark sky
        assertEquals(1f, Reaction.keyedAlpha(230, 230, 240), 0f)  // the white name and action
        assertTrue(Reaction.keyedAlpha(180, 90, 220) > 0.9f)      // the purple ring
    }
}

class FitTest {
    @Test fun sixteenByNineFitsTheArea() {
        assertEquals(800 to 450, Reaction.fit(800, 600))  // wide enough: width limits
        assertEquals(320 to 180, Reaction.fit(900, 180))  // short area: height limits
    }
}
