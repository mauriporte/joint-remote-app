package com.mau.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerTest {
    @Test fun noAnswerIsOffline() {
        val r = Player.row("x", "Laptop", "desktop", null)
        assertEquals("offline", r["state"]); assertEquals(0, r["projectm"]); assertNull(r["vis_locked"])
    }

    @Test fun projectmRunningCarriesLockAndPreset() {
        val j = JSONObject().put("state", "paused").put("title", "T").put("art", "data:image/jpeg;base64,QUJD")
            .put("projectm", JSONObject().put("locked", true).put("follow", true).put("preset", "Flexi"))
        val r = Player.row("x", "Desktop", "desktop", j)
        assertEquals("paused", r["state"]); assertEquals("QUJD", r["art"])
        assertEquals(1, r["projectm"]); assertEquals(1, r["vis_locked"]); assertEquals("Flexi", r["vis_preset"])
        assertEquals(0, r["has_flux_music"]); assertEquals(1, r["vis_follow"])
    }

    @Test fun appsInstalledBecomeColumns() {
        val r = Player.row("x", "Phone", "phone", JSONObject().put("apps", JSONObject().put("flux_music", true).put("projectm", false)))
        assertEquals(1, r["has_flux_music"]); assertEquals(0, r["has_projectm"]); assertNull(r["app_label"])
    }

    @Test fun appLabelComesThrough() {
        assertEquals("SmartTube", Player.row("x", "TV", "tv", JSONObject().put("app", "com.teamsmart.videomanager.tv.beta").put("appLabel", "SmartTube"))["app_label"])
    }

    @Test fun projectmFalseAndNoStateMeansNone() {
        val r = Player.row("x", "Phone", "phone", JSONObject().put("projectm", false))
        assertEquals("none", r["state"]); assertEquals(0, r["projectm"]); assertNull(r["vis_preset"]); assertNull(r["vis_follow"])
    }

    @Test fun desktopTopLevelFollowCounts() {
        assertEquals(1, Player.row("x", "Desktop", "desktop", JSONObject().put("projectm", false).put("follow", true))["vis_follow"])
    }

    @Test fun rememberedFollowShowsWhenProjectmIsClosed() {
        val r = Player.row("x", "Tablet", "tablet", JSONObject().put("projectm", false).put("projectmFollow", true))
        assertEquals(0, r["projectm"]); assertEquals(1, r["vis_follow"])
    }
}
