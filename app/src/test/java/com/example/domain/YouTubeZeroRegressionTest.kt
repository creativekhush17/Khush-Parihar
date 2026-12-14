package com.example.domain

import com.example.data.local.PlatformRuleEntity
import com.example.model.SocialPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mandatory zero-regression test suite proving YouTube configuration, routing,
 * Shorts conversion/blocking, ad blocking, comments blocking, and script output
 * remain 100% unchanged after the Instagram & performance updates.
 */
class YouTubeZeroRegressionTest {

    @Test
    fun `youtube platform metadata and default rules remain completely unchanged`() {
        assertEquals("youtube", SocialPlatform.YOUTUBE.id)
        assertEquals("https://m.youtube.com/", SocialPlatform.YOUTUBE.baseUrl)
        assertFalse(SocialPlatform.YOUTUBE.requiresDesktopUserAgent)

        val defaults = PlatformRuleEntity.defaultFor(SocialPlatform.YOUTUBE)
        assertEquals(45, defaults.dailyLimitMinutes)
        assertTrue(defaults.blockShortForm)
        assertFalse(defaults.blockExploreOrSearch)
        assertTrue(defaults.blockAds)
        assertTrue(defaults.blockSuggested)
        assertFalse(defaults.blockSecondary)
        assertTrue(defaults.extraSettingEnabled)
    }

    @Test
    fun `youtube homepage and normal video playback routes remain untouched`() {
        val rule = PlatformRuleEntity.defaultFor(SocialPlatform.YOUTUBE)

        assertEquals(
            "https://m.youtube.com/",
            PlatformFilterEngine.startUrlFor(SocialPlatform.YOUTUBE, rule)
        )
        assertTrue(
            PlatformFilterEngine.evaluateUrl(
                SocialPlatform.YOUTUBE,
                "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
                rule
            ) is UrlDecision.Allow
        )
        assertTrue(
            PlatformFilterEngine.evaluateUrl(
                SocialPlatform.YOUTUBE,
                "https://m.youtube.com/results?search_query=kotlin+compose",
                rule
            ) is UrlDecision.Allow
        )
        assertTrue(
            PlatformFilterEngine.evaluateUrl(
                SocialPlatform.YOUTUBE,
                "https://m.youtube.com/feed/subscriptions",
                rule
            ) is UrlDecision.Allow
        )
    }

    @Test
    fun `youtube Shorts redirect to standard player when extra setting is ON and block when OFF`() {
        val defaultRule = PlatformRuleEntity.defaultFor(SocialPlatform.YOUTUBE)
        val redirected = PlatformFilterEngine.evaluateUrl(
            SocialPlatform.YOUTUBE,
            "https://m.youtube.com/shorts/dQw4w9WgXcQ",
            defaultRule
        )
        assertTrue(redirected is UrlDecision.Redirect)
        assertEquals(
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            (redirected as UrlDecision.Redirect).targetUrl
        )

        val strictBlockRule = defaultRule.copy(extraSettingEnabled = false)
        val blocked = PlatformFilterEngine.evaluateUrl(
            SocialPlatform.YOUTUBE,
            "https://m.youtube.com/shorts/dQw4w9WgXcQ",
            strictBlockRule
        )
        assertTrue(blocked is UrlDecision.BlockAndGoHome)
        assertEquals("https://m.youtube.com/", (blocked as UrlDecision.BlockAndGoHome).homeUrl)
    }

    @Test
    fun `youtube injection script preserves all existing Shorts, Ads, and Comments selectors intact`() {
        val rule = PlatformRuleEntity.defaultFor(SocialPlatform.YOUTUBE).copy(blockSecondary = true)
        val script = PlatformFilterEngine.buildInjectionScript(SocialPlatform.YOUTUBE, rule)

        // Must NOT route through Instagram's isolated script builder
        assertFalse(script.contains("__flIgEngineInstalled"))

        // Existing YouTube selectors and SPA guards must be preserved verbatim
        assertTrue(script.contains("ytm-reel-shelf-renderer"))
        assertTrue(script.contains("ytm-shorts-lockup-view-model"))
        assertTrue(script.contains("ytm-promoted-sparkles-web-renderer"))
        assertTrue(script.contains("ytm-ad-slot-renderer"))
        assertTrue(script.contains("ytm-comments-entry-point-header-renderer"))
        assertTrue(script.contains("Opened Short as normal video"))
    }
}
