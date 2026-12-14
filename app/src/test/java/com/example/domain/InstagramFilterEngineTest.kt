package com.example.domain

import com.example.data.local.PlatformRuleEntity
import com.example.model.SocialPlatform
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstagramFilterEngineTest {

    private fun defaultIgRule(): PlatformRuleEntity =
        PlatformRuleEntity.defaultFor(SocialPlatform.INSTAGRAM)

    // =========================================================================
    // 1. INSTAGRAM NORMAL HOME PAGE
    // =========================================================================

    @Test
    fun `instagram opens standard Home page by default without forcing Following`() {
        val rule = defaultIgRule()
        assertFalse(rule.extraSettingEnabled)
        assertEquals(
            "https://www.instagram.com/",
            PlatformFilterEngine.startUrlFor(SocialPlatform.INSTAGRAM, rule)
        )
    }

    @Test
    fun `instagram allows optional Following feed only when user explicitly toggles it on`() {
        val rule = defaultIgRule().copy(extraSettingEnabled = true)
        assertEquals(
            "https://www.instagram.com/?variant=following",
            PlatformFilterEngine.startUrlFor(SocialPlatform.INSTAGRAM, rule)
        )
    }

    @Test
    fun `instagram login and session auth routes are always allowed`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()
        assertTrue(InstagramFilterEngine.evaluateUrl("https://www.instagram.com/accounts/login/", rule, guard) is UrlDecision.Allow)
        assertTrue(InstagramFilterEngine.evaluateUrl("https://www.instagram.com/challenge/action/123/", rule, guard) is UrlDecision.Allow)
        assertTrue(InstagramFilterEngine.evaluateUrl("https://www.instagram.com/two_factor/", rule, guard) is UrlDecision.Allow)
    }

    // =========================================================================
    // 2. INSTAGRAM EXPLORE — POSTS, CAROUSELS & ORDINARY VIDEOS ONLY
    // =========================================================================

    @Test
    fun `explore allows normal browse and post routes while blocking Reel navigation back to Explore`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()

        assertTrue(InstagramFilterEngine.evaluateUrl("https://www.instagram.com/explore/", rule, guard) is UrlDecision.Allow)
        guard.onVisitedUrl("https://www.instagram.com/explore/")

        // Standard photo, carousel, or ordinary video post (/p/<id>/) is allowed
        assertTrue(InstagramFilterEngine.evaluateUrl("https://www.instagram.com/p/C9abcDEF123/", rule, guard) is UrlDecision.Allow)

        // Tapping a Reel from Explore is blocked and keeps user on Explore
        val reelFromExplore = InstagramFilterEngine.evaluateUrl("https://www.instagram.com/reel/D1xyz98765/", rule, guard)
        assertTrue(reelFromExplore is UrlDecision.BlockAndGoHome)
        assertEquals("https://www.instagram.com/explore/", (reelFromExplore as UrlDecision.BlockAndGoHome).homeUrl)
    }

    @Test
    fun `explore classifier does not treat generic Video SVG icon as a Reel`() {
        val script = InstagramScriptBuilder.buildBootstrapScript(defaultIgRule())
        assertTrue(script.contains("""svg[aria-label="Clip"]"""))
        assertTrue(script.contains("""svg[aria-label="Reels"]"""))
        assertFalse(
            "Ordinary non-Reel videos must not be falsely flagged via svg[aria-label=\"Video\"]",
            script.contains("""svg[aria-label="Video"]""")
        )
    }

    // =========================================================================
    // 3. GLOBAL INSTAGRAM REELS BLOCKING (ALL ENTRY POINTS)
    // =========================================================================

    @Test
    fun `global Reels blocking intercepts every non-exception Instagram entry point`() {
        val rule = defaultIgRule()
        val blockedUrls = listOf(
            "https://www.instagram.com/reels/",
            "https://www.instagram.com/reels",
            "https://www.instagram.com/reels/videos/",
            "https://www.instagram.com/reel/Cx12345AbCd/",
            "https://www.instagram.com/reels/Cx12345AbCd/",
            "https://www.instagram.com/somecreator/reels/",
            "https://www.instagram.com/clips/abc123/",
            "https://www.instagram.com/tv/Cx12345AbCd/"
        )

        blockedUrls.forEach { url ->
            val decision = InstagramFilterEngine.evaluateUrl(url, rule, guard = InstagramReelGuard())
            assertTrue("Expected $url to be blocked", decision is UrlDecision.BlockAndGoHome)
        }
    }

    @Test
    fun `external shared Reel deep link is blocked before opening`() {
        val rule = defaultIgRule()
        val start = PlatformFilterEngine.startUrlFor(
            platform = SocialPlatform.INSTAGRAM,
            rule = rule,
            customUrl = "https://www.instagram.com/reel/ExtDeepLink123/"
        )
        assertEquals("https://www.instagram.com/", start)
    }

    @Test
    fun `external shared regular post deep link opens normally`() {
        val rule = defaultIgRule()
        val postUrl = "https://www.instagram.com/p/NormalPost123/"
        val start = PlatformFilterEngine.startUrlFor(
            platform = SocialPlatform.INSTAGRAM,
            rule = rule,
            customUrl = postUrl
        )
        assertEquals(postUrl, start)
    }

    // =========================================================================
    // 4. SPECIAL EXCEPTION: DM SHARED REEL (SINGLE-ITEM, SCROLL-LOCKED)
    // =========================================================================

    @Test
    fun `DM shared Reel opens single item, blocks scrolling to second Reel or Reels feed, and returns to DM`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()
        val dmThreadUrl = "https://www.instagram.com/direct/t/1784140012345/"

        guard.onVisitedUrl(dmThreadUrl)

        // User taps shared Reel A inside DM
        val granted = guard.grantScopedPermit(
            origin = InstagramReelOrigin.DIRECT_MESSAGE,
            shortcode = "SharedReelA1",
            returnUrl = dmThreadUrl,
            rule = rule
        )
        assertTrue(granted)

        // Exact permitted Reel A is allowed
        val openA = guard.evaluateNavigation("https://www.instagram.com/reel/SharedReelA1/", rule)
        assertTrue(openA is UrlDecision.Allow)
        assertTrue(guard.isViewingPermittedSingleReel())

        // Attempting to swipe/navigate to a DIFFERENT Reel B is blocked & returns to DM thread!
        val swipeToB = guard.evaluateNavigation("https://www.instagram.com/reel/NextReelB22/", rule)
        assertTrue(swipeToB is UrlDecision.BlockAndGoHome)
        assertEquals(dmThreadUrl, (swipeToB as UrlDecision.BlockAndGoHome).homeUrl)
        assertNull("Permit must be revoked after swipe attempt", guard.currentPermit())

        // General /reels/ feed is NEVER allowed even with an active DM permit
        guard.onVisitedUrl(dmThreadUrl)
        guard.grantScopedPermit(InstagramReelOrigin.DIRECT_MESSAGE, "SharedReelA1", dmThreadUrl, rule)
        val generalFeed = guard.evaluateNavigation("https://www.instagram.com/reels/", rule)
        assertTrue(generalFeed is UrlDecision.BlockAndGoHome)
        assertEquals(dmThreadUrl, (generalFeed as UrlDecision.BlockAndGoHome).homeUrl)
    }

    @Test
    fun `DM shared Reel returns cleanly to original DM conversation on close`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()
        val dmThreadUrl = "https://www.instagram.com/direct/t/99887766/"

        guard.onVisitedUrl(dmThreadUrl)
        // Even if JS hook didn't fire, direct programmatic navigation from DM mints single-item permit
        val openDecision = guard.evaluateNavigation("https://www.instagram.com/reel/DmClip999/", rule)
        assertTrue(openDecision is UrlDecision.Allow)
        assertNotNull(guard.currentPermit())

        val returnUrl = guard.revokePermitAndGetReturnUrl()
        assertEquals(dmThreadUrl, returnUrl)
        assertNull(guard.currentPermit())
    }

    @Test
    fun `strict DM toggle blocks DM Reels completely when enabled`() {
        val strictRule = defaultIgRule().copy(blockSecondary = true)
        val guard = InstagramReelGuard()
        val dmThreadUrl = "https://www.instagram.com/direct/t/554433/"

        guard.onVisitedUrl(dmThreadUrl)
        assertFalse(guard.grantScopedPermit(InstagramReelOrigin.DIRECT_MESSAGE, "DmClip123", dmThreadUrl, strictRule))

        val decision = guard.evaluateNavigation("https://www.instagram.com/reel/DmClip123/", strictRule)
        assertTrue(decision is UrlDecision.BlockAndGoHome)
        assertEquals(dmThreadUrl, (decision as UrlDecision.BlockAndGoHome).homeUrl)
    }

    // =========================================================================
    // 5. INSTAGRAM STORIES — CONTROLLED REEL ACCESS vs ORDINARY VIDEO STORIES
    // =========================================================================

    @Test
    fun `ordinary uploaded video Stories are never blocked`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()
        val storyUrl = "https://www.instagram.com/stories/friend_account/345678901234/"

        assertTrue(InstagramFilterEngine.isNormalStoryUrl(storyUrl))
        assertTrue(guard.evaluateNavigation(storyUrl, rule) is UrlDecision.Allow)

        // Even with strict DM/Story Reel toggle enabled, normal uploaded video Stories stay allowed!
        val strictRule = rule.copy(blockSecondary = true)
        assertTrue(guard.evaluateNavigation(storyUrl, strictRule) is UrlDecision.Allow)
    }

    @Test
    fun `Story embedded or linked Reel opens once scroll-locked and returns to original Story`() {
        val rule = defaultIgRule()
        val guard = InstagramReelGuard()
        val storyUrl = "https://www.instagram.com/stories/creator_name/987654321/"

        guard.onVisitedUrl(storyUrl)
        // Open linked/embedded Reel from Story
        val openStoryReel = guard.evaluateNavigation("https://www.instagram.com/reel/StoryReel01/", rule)
        assertTrue(openStoryReel is UrlDecision.Allow)
        assertEquals(InstagramReelOrigin.STORY, guard.currentPermit()?.origin)
        assertEquals(storyUrl, guard.currentPermit()?.returnUrl)

        // Attempting to advance to another Reel is blocked and returns to the original Story
        val nextReel = guard.evaluateNavigation("https://www.instagram.com/reel/StoryReel02/", rule)
        assertTrue(nextReel is UrlDecision.BlockAndGoHome)
        assertEquals(storyUrl, (nextReel as UrlDecision.BlockAndGoHome).homeUrl)

        // Global Reels blocking remains intact right after closing back to Home
        guard.onVisitedUrl("https://www.instagram.com/")
        val homeReel = guard.evaluateNavigation("https://www.instagram.com/reel/StoryReel01/", rule)
        assertTrue(homeReel is UrlDecision.BlockAndGoHome)
    }

    // =========================================================================
    // 6. ADVERTISEMENT BLOCKING & PERFORMANCE ARCHITECTURE
    // =========================================================================

    @Test
    fun `native pre-render network filter blocks ad endpoints while preserving legitimate Instagram resources`() {
        val rule = defaultIgRule()

        // Blocked ad/telemetry & Reels-feed prefetch subresources
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://an.facebook.com/v2/ad", false, rule))
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://ads.instagram.com/track", false, rule))
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://pixel.facebook.com/tr", false, rule))
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/api/v1/ads/inject/", false, rule))
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/logging_client_events", false, rule))
        assertTrue(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/api/v1/clips/home/", false, rule))

        // Main-frame documents are NEVER blocked by subresource ad filter
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/", true, rule))
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/ads/something", true, rule))

        // Legitimate posts, CDN media, Stories tray, DMs, login, and single permitted Reel item are NEVER blocked
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://scontent.cdninstagram.com/v/t51.2885-15/photo.jpg", false, rule))
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/api/v1/feed/reels_tray/", false, rule))
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/api/v1/direct_v2/inbox/", false, rule))
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/accounts/login/ajax/", false, rule))
        assertFalse(InstagramFilterEngine.shouldBlockNetworkRequest("https://www.instagram.com/api/v1/clips/item/?id=123", false, rule))
    }

    @Test
    fun `instagram bootstrap script eliminates 350ms setInterval polling and uses incremental observer`() {
        val script = InstagramScriptBuilder.buildBootstrapScript(defaultIgRule())
        assertFalse("Must NOT use continuous setInterval polling", script.contains("setInterval("))
        assertTrue("Must use incremental MutationObserver", script.contains("new MutationObserver"))
        assertTrue("Must coalesce DOM updates with requestAnimationFrame", script.contains("requestAnimationFrame"))
        assertTrue("Must intercept fetch pre-render for ads", script.contains("isAdObject"))
        assertTrue("Must lock single-Reel touch swiping", script.contains("fl-ctx-single-reel"))
        assertTrue("Must preserve Stories tray endpoint", script.contains("reels_tray"))
    }

    @Test
    fun `config update and permit sync scripts stay lightweight without full bootstrap`() {
        val rule = defaultIgRule()
        val cfgScript = InstagramScriptBuilder.buildConfigUpdateScript(rule)
        assertTrue(cfgScript.contains("__flIgUpdateConfig"))
        assertFalse(cfgScript.contains("new MutationObserver"))

        val permitScript = InstagramScriptBuilder.buildSyncPermitScript(
            InstagramReelPermit(
                origin = InstagramReelOrigin.STORY,
                shortcode = "ClipAbc123",
                returnUrl = "https://www.instagram.com/stories/user/111/"
            )
        )
        assertTrue(permitScript.contains("ClipAbc123"))
        assertTrue(permitScript.contains("fl-ctx-single-reel"))
    }
}
