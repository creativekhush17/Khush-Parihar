package com.example.domain

import com.example.data.local.PlatformRuleEntity
import java.net.URI

enum class InstagramReelOrigin {
    NONE,
    DIRECT_MESSAGE,
    STORY
}

enum class InstagramContext {
    HOME,
    EXPLORE,
    DIRECT_MESSAGE,
    STORY,
    PROFILE,
    POST,
    REEL,
    OTHER
}

data class InstagramReelPermit(
    val origin: InstagramReelOrigin,
    val shortcode: String,
    val returnUrl: String
)

/**
 * Stateful per-session guard enforcing global Instagram Reels blocking while supporting
 * strict single-item, scroll-locked viewing for Reels explicitly shared in DMs or Stories.
 *
 * Thread-safe via synchronized access because WebView callbacks and @JavascriptInterface
 * bridge calls execute on different threads.
 */
class InstagramReelGuard {

    private var activeContext: InstagramContext = InstagramContext.HOME
    private var lastNonReelUrl: String = InstagramFilterEngine.DEFAULT_HOME_URL
    private var lastDirectUrl: String? = null
    private var lastStoryUrl: String? = null
    private var activePermit: InstagramReelPermit? = null

    @Synchronized
    fun currentPermit(): InstagramReelPermit? = activePermit

    @Synchronized
    fun currentContext(): InstagramContext = activeContext

    @Synchronized
    fun isViewingPermittedSingleReel(): Boolean = activePermit != null && activeContext == InstagramContext.REEL

    /**
     * Records a non-blocked navigation so return URLs for DM threads, Stories, and Explore
     * stay accurate across SPA route transitions.
     */
    @Synchronized
    fun onVisitedUrl(rawUrl: String) {
        val ctx = InstagramFilterEngine.classifyContext(rawUrl)
        activeContext = ctx
        when (ctx) {
            InstagramContext.DIRECT_MESSAGE -> {
                lastDirectUrl = rawUrl
                lastNonReelUrl = rawUrl
                activePermit = null
            }
            InstagramContext.STORY -> {
                lastStoryUrl = rawUrl
                lastNonReelUrl = rawUrl
                activePermit = null
            }
            InstagramContext.EXPLORE,
            InstagramContext.HOME,
            InstagramContext.PROFILE,
            InstagramContext.POST -> {
                lastNonReelUrl = rawUrl
                activePermit = null
            }
            InstagramContext.REEL -> {
                // Keep activePermit intact while viewing the single permitted Reel
            }
            InstagramContext.OTHER -> {
                // Preserve context across login/challenge redirects without minting permits
            }
        }
    }

    /**
     * Grants a strict one-item permit bound to a single Reel shortcode opened from DM or Story.
     * Never grants permits for general feeds, Explore, Home, Profile, or external deep links.
     */
    @Synchronized
    fun grantScopedPermit(
        origin: InstagramReelOrigin,
        shortcode: String,
        returnUrl: String?,
        rule: PlatformRuleEntity
    ): Boolean {
        if (origin == InstagramReelOrigin.NONE) return false
        if (rule.blockSecondary) return false
        val cleanCode = shortcode.trim()
        if (cleanCode.isEmpty()) return false

        val fallbackReturn = when (origin) {
            InstagramReelOrigin.DIRECT_MESSAGE -> lastDirectUrl ?: "https://www.instagram.com/direct/inbox/"
            InstagramReelOrigin.STORY -> lastStoryUrl ?: InstagramFilterEngine.DEFAULT_HOME_URL
            InstagramReelOrigin.NONE -> InstagramFilterEngine.DEFAULT_HOME_URL
        }
        val safeReturn = returnUrl?.takeIf {
            it.isNotBlank() && !InstagramFilterEngine.isAnyReelUrl(it)
        } ?: fallbackReturn

        activePermit = InstagramReelPermit(
            origin = origin,
            shortcode = cleanCode,
            returnUrl = safeReturn
        )
        return true
    }

    /**
     * Revokes any active single-item Reel permit and returns the original DM or Story URL
     * so closing/backing out restores the exact prior context.
     */
    @Synchronized
    fun revokePermitAndGetReturnUrl(): String? {
        val returnUrl = activePermit?.returnUrl
        activePermit = null
        return returnUrl
    }

    @Synchronized
    fun reset() {
        activeContext = InstagramContext.HOME
        lastNonReelUrl = InstagramFilterEngine.DEFAULT_HOME_URL
        lastDirectUrl = null
        lastStoryUrl = null
        activePermit = null
    }

    /**
     * Centralized navigation gate for all Instagram routes.
     */
    @Synchronized
    fun evaluateNavigation(rawUrl: String, rule: PlatformRuleEntity): UrlDecision {
        if (InstagramFilterEngine.isAuthOrSystemUrl(rawUrl)) {
            return UrlDecision.Allow
        }

        // Ordinary uploaded photo/video Stories are never blocked.
        if (InstagramFilterEngine.isNormalStoryUrl(rawUrl)) {
            return UrlDecision.Allow
        }

        // General Reels feeds, Profile Reels tabs, /clips/, and /tv/ are ALWAYS blocked when blockShortForm is ON.
        if (rule.blockShortForm && InstagramFilterEngine.isGeneralReelsUrl(rawUrl)) {
            val returnTarget = activePermit?.returnUrl
                ?: if (activeContext == InstagramContext.EXPLORE) lastNonReelUrl
                else InstagramFilterEngine.defaultHomeUrl(rule)
            activePermit = null
            return UrlDecision.BlockAndGoHome(
                homeUrl = returnTarget,
                toastMessage = "Reels blocked by FocusLite",
                blockType = "shortform"
            )
        }

        // Specific single Reel URL: /reel/{shortcode} or /reels/{shortcode}
        val shortcode = InstagramFilterEngine.extractReelShortcode(rawUrl)
        if (rule.blockShortForm && shortcode != null) {
            // Strict DM/Story Reels block overrides single-item exceptions.
            if (rule.blockSecondary) {
                val returnTarget = when (activeContext) {
                    InstagramContext.DIRECT_MESSAGE -> lastDirectUrl ?: "https://www.instagram.com/direct/inbox/"
                    InstagramContext.STORY -> lastStoryUrl ?: InstagramFilterEngine.defaultHomeUrl(rule)
                    InstagramContext.EXPLORE -> lastNonReelUrl
                    else -> InstagramFilterEngine.defaultHomeUrl(rule)
                }
                activePermit = null
                return UrlDecision.BlockAndGoHome(
                    homeUrl = returnTarget,
                    toastMessage = "Reels blocked by FocusLite",
                    blockType = "shortform"
                )
            }

            val permit = activePermit
            if (permit != null) {
                if (permit.shortcode.equals(shortcode, ignoreCase = true)) {
                    activeContext = InstagramContext.REEL
                    return UrlDecision.Allow
                }
                // User attempted to swipe/advance into a DIFFERENT Reel while in a single-Reel exception!
                val returnTarget = permit.returnUrl
                activePermit = null
                return UrlDecision.BlockAndGoHome(
                    homeUrl = returnTarget,
                    toastMessage = "Single shared Reel — scrolling locked",
                    blockType = "shortform"
                )
            }

            // Direct programmatic navigation from an active DM thread or Story (when JS hook hasn't fired yet)
            if (activeContext == InstagramContext.DIRECT_MESSAGE) {
                val returnTarget = lastDirectUrl ?: "https://www.instagram.com/direct/inbox/"
                activePermit = InstagramReelPermit(
                    origin = InstagramReelOrigin.DIRECT_MESSAGE,
                    shortcode = shortcode,
                    returnUrl = returnTarget
                )
                activeContext = InstagramContext.REEL
                return UrlDecision.Allow
            }
            if (activeContext == InstagramContext.STORY) {
                val returnTarget = lastStoryUrl ?: InstagramFilterEngine.defaultHomeUrl(rule)
                activePermit = InstagramReelPermit(
                    origin = InstagramReelOrigin.STORY,
                    shortcode = shortcode,
                    returnUrl = returnTarget
                )
                activeContext = InstagramContext.REEL
                return UrlDecision.Allow
            }

            // All other entry points (Home, Explore, Profile, Notifications, External deep links) -> BLOCK
            val returnTarget = if (activeContext == InstagramContext.EXPLORE) {
                lastNonReelUrl.ifBlank { "https://www.instagram.com/explore/" }
            } else {
                InstagramFilterEngine.defaultHomeUrl(rule)
            }
            return UrlDecision.BlockAndGoHome(
                homeUrl = returnTarget,
                toastMessage = "Reels blocked by FocusLite",
                blockType = "shortform"
            )
        }

        // Optional Explore blocking (only when user explicitly turns ON "Block Post Search")
        if (rule.blockExploreOrSearch && InstagramFilterEngine.isExploreTagOrLocationUrl(rawUrl)) {
            return UrlDecision.BlockAndGoHome(
                homeUrl = InstagramFilterEngine.defaultHomeUrl(rule),
                toastMessage = "Explore blocked by FocusLite",
                blockType = "shortform"
            )
        }

        return UrlDecision.Allow
    }
}

/**
 * Isolated Instagram URL policy, native ad-request filter, and context classifier.
 * Completely decoupled from YouTube, Snapchat, and X logic.
 */
object InstagramFilterEngine {

    const val DEFAULT_HOME_URL = "https://www.instagram.com/"
    const val FOLLOWING_HOME_URL = "https://www.instagram.com/?variant=following"

    private val REEL_SHORTCODE_REGEX = Regex(
        """/(?:reel|reels)/([A-Za-z0-9_-]{5,})(?:/|\?|#|$)""",
        RegexOption.IGNORE_CASE
    )
    private val PROFILE_REELS_TAB_REGEX = Regex(
        """^/[A-Za-z0-9._]+/reels(?:/|$)""",
        RegexOption.IGNORE_CASE
    )

    // Known third-party & Meta ad/telemetry hosts safe to block for Instagram subresources only
    private val AD_BLOCK_HOSTS = listOf(
        "an.facebook.com",
        "ads.instagram.com",
        "pixel.facebook.com",
        "tr.facebook.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.",
        "pagead2.googlesyndication.com"
    )

    // Instagram subresource path patterns dedicated strictly to ads, ad measurement, or telemetry
    private val AD_BLOCK_PATH_MARKERS = listOf(
        "/api/v1/ads/",
        "/ads/measurement/",
        "/ads/impression",
        "/logging_client_events",
        "/ajax/bz",
        "/btmanifest/",
        "/falco"
    )

    // Background Reels-feed prefetch endpoints (excludes /api/v1/clips/item/ and /api/v1/media/
    // so single permitted DM/Story Reels and normal video posts continue to load cleanly).
    private val REELS_FEED_PREFETCH_MARKERS = listOf(
        "/api/v1/clips/home/",
        "/api/v1/clips/discover/",
        "/api/v1/clips/trend/",
        "/api/v1/clips/suggested_template/"
    )

    fun defaultHomeUrl(rule: PlatformRuleEntity): String =
        if (rule.extraSettingEnabled) FOLLOWING_HOME_URL else DEFAULT_HOME_URL

    fun startUrlFor(rule: PlatformRuleEntity, customUrl: String? = null): String {
        if (!customUrl.isNullOrBlank()) {
            val normalized = PlatformFilterEngine.normalizeUrl(customUrl)
            // External deep links never receive a DM/Story single-Reel permit.
            return when (val decision = evaluateUrl(normalized, rule, guard = null)) {
                is UrlDecision.Allow -> normalized
                is UrlDecision.Redirect -> decision.targetUrl
                is UrlDecision.BlockAndGoHome -> decision.homeUrl
            }
        }
        return defaultHomeUrl(rule)
    }

    fun evaluateUrl(
        rawUrl: String,
        rule: PlatformRuleEntity,
        guard: InstagramReelGuard? = null
    ): UrlDecision {
        if (guard != null) {
            return guard.evaluateNavigation(rawUrl, rule)
        }
        if (isAuthOrSystemUrl(rawUrl) || isNormalStoryUrl(rawUrl)) {
            return UrlDecision.Allow
        }
        if (rule.blockShortForm && (isGeneralReelsUrl(rawUrl) || extractReelShortcode(rawUrl) != null)) {
            return UrlDecision.BlockAndGoHome(
                homeUrl = defaultHomeUrl(rule),
                toastMessage = "Reels blocked by FocusLite",
                blockType = "shortform"
            )
        }
        if (rule.blockExploreOrSearch && isExploreTagOrLocationUrl(rawUrl)) {
            return UrlDecision.BlockAndGoHome(
                homeUrl = defaultHomeUrl(rule),
                toastMessage = "Explore blocked by FocusLite",
                blockType = "shortform"
            )
        }
        return UrlDecision.Allow
    }

    /**
     * Pre-render native WebView network filter for Instagram subresources ONLY.
     * Never blocks main-frame documents, authentication endpoints, CDN post images/videos,
     * Direct Messages, or Stories.
     */
    fun shouldBlockNetworkRequest(
        rawUrl: String,
        isForMainFrame: Boolean,
        rule: PlatformRuleEntity
    ): Boolean {
        if (isForMainFrame) return false
        val lower = rawUrl.trim().lowercase()
        if (lower.isEmpty() || !lower.startsWith("http")) return false

        val host = extractHost(lower)
        val path = extractPath(lower)

        // Never interfere with login/session/CDN media delivery
        if (path.startsWith("/accounts/") ||
            path.startsWith("/oauth/") ||
            path.startsWith("/challenge/") ||
            path.startsWith("/api/v1/direct_v2/") ||
            path.startsWith("/api/v1/feed/reels_tray") ||
            host.contains("cdninstagram.com") ||
            host.contains("fbcdn.net")
        ) {
            return false
        }

        if (rule.blockAds) {
            if (AD_BLOCK_HOSTS.any { host == it || host.endsWith(".$it") || host.contains(it) }) {
                return true
            }
            if (AD_BLOCK_PATH_MARKERS.any { path.contains(it) }) {
                return true
            }
            if (lower.contains("ad_impression") || lower.contains("sponsored_ad")) {
                return true
            }
        }

        if (rule.blockShortForm) {
            if (REELS_FEED_PREFETCH_MARKERS.any { path.contains(it) }) {
                return true
            }
        }

        return false
    }

    fun extractReelShortcode(rawUrl: String): String? {
        val path = extractPath(rawUrl)
        val match = REEL_SHORTCODE_REGEX.find(path) ?: return null
        val code = match.groupValues.getOrNull(1) ?: return null
        // Exclude non-shortcode sub-routes like /reels/videos/ or /reels/audio/
        val reserved = setOf("videos", "audio", "recent", "trending", "discover", "create")
        return if (code.lowercase() in reserved) null else code
    }

    fun isProfileReelsTabUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return PROFILE_REELS_TAB_REGEX.containsMatchIn(path)
    }

    fun isGeneralReelsUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        if (isProfileReelsTabUrl(rawUrl)) return true
        if (path == "/reels" || path == "/reels/" ||
            path.startsWith("/reels/videos") ||
            path.startsWith("/reels/audio") ||
            path.startsWith("/clips/") ||
            path == "/clips" ||
            path.startsWith("/tv/")
        ) {
            return true
        }
        return false
    }

    fun isAnyReelUrl(rawUrl: String): Boolean =
        isGeneralReelsUrl(rawUrl) || extractReelShortcode(rawUrl) != null

    fun isNormalStoryUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return path.startsWith("/stories/") && !isAnyReelUrl(rawUrl)
    }

    fun isDirectMessageUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return path == "/direct" || path.startsWith("/direct/")
    }

    fun isExploreUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return path == "/explore" || path.startsWith("/explore/")
    }

    fun isExploreTagOrLocationUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return path.startsWith("/explore/tags/") || path.startsWith("/explore/locations/")
    }

    fun isAuthOrSystemUrl(rawUrl: String): Boolean {
        val path = extractPath(rawUrl).lowercase()
        return path.startsWith("/accounts/login") ||
            path.startsWith("/accounts/emailsignup") ||
            path.startsWith("/accounts/password") ||
            path.startsWith("/challenge") ||
            path.startsWith("/two_factor") ||
            path.startsWith("/oauth")
    }

    fun classifyContext(rawUrl: String): InstagramContext {
        val path = extractPath(rawUrl).lowercase()
        return when {
            isAuthOrSystemUrl(rawUrl) -> InstagramContext.OTHER
            isDirectMessageUrl(rawUrl) -> InstagramContext.DIRECT_MESSAGE
            isNormalStoryUrl(rawUrl) -> InstagramContext.STORY
            isAnyReelUrl(rawUrl) -> InstagramContext.REEL
            isExploreUrl(rawUrl) -> InstagramContext.EXPLORE
            path.startsWith("/p/") -> InstagramContext.POST
            path == "/" || path.isEmpty() -> InstagramContext.HOME
            else -> InstagramContext.PROFILE
        }
    }

    private fun extractHost(rawUrl: String): String {
        return try {
            URI(rawUrl).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractPath(rawUrl: String): String {
        return try {
            URI(rawUrl).path.orEmpty()
        } catch (_: Exception) {
            val idx = rawUrl.indexOf("://")
            val withoutScheme = if (idx >= 0) rawUrl.substring(idx + 3) else rawUrl
            val slashIdx = withoutScheme.indexOf('/')
            if (slashIdx >= 0) {
                withoutScheme.substring(slashIdx).substringBefore('?').substringBefore('#')
            } else {
                "/"
            }
        }
    }
}
