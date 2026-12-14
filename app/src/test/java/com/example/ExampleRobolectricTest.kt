package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.DailyUsageEntity
import com.example.data.local.FocusDatabase
import com.example.data.local.PlatformRuleEntity
import com.example.model.SocialPlatform
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name string resource matches FocusLite`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("FocusLite", appName)
    }

    @Test
    fun `room MIGRATION_2_3 updates Instagram defaults without altering YouTube or usage history`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FocusDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val dao = db.focusDao()
            // Seed v2-style rules (Instagram previously had blockSuggested=true, blockSecondary=true, extraSettingEnabled=true)
            dao.upsertRule(
                PlatformRuleEntity(
                    platformId = SocialPlatform.INSTAGRAM.id,
                    isConnected = true,
                    dailyLimitMinutes = 25,
                    blockShortForm = true,
                    blockExploreOrSearch = false,
                    blockAds = true,
                    blockSuggested = true,
                    blockSecondary = true,
                    extraSettingEnabled = true
                )
            )
            val originalYoutubeRule = PlatformRuleEntity.defaultFor(SocialPlatform.YOUTUBE)
            dao.upsertRule(originalYoutubeRule)

            // Seed existing usage history that MUST survive migration
            dao.upsertUsage(
                DailyUsageEntity(
                    dateIso = "2026-12-14",
                    platformId = SocialPlatform.YOUTUBE.id,
                    secondsSpent = 620L,
                    adsBlocked = 7,
                    suggestedBlocked = 2,
                    shortFormBlocked = 5
                )
            )

            // Execute MIGRATION_2_3 directly against the underlying SQLite connection
            val sqliteDb: SupportSQLiteDatabase = db.openHelper.writableDatabase
            FocusDatabase.MIGRATION_2_3.migrate(sqliteDb)

            val igAfter = dao.getRule(SocialPlatform.INSTAGRAM.id)
            assertNotNull(igAfter)
            assertFalse("Instagram should open standard Home (extraSettingEnabled=false)", igAfter!!.extraSettingEnabled)
            assertFalse("Instagram Suggested posts should be toggleable/off by default", igAfter.blockSuggested)
            assertFalse("Instagram DM/Story single-Reel exception should be enabled by default", igAfter.blockSecondary)
            assertTrue("Instagram Reels blocking stays ON", igAfter.blockShortForm)
            assertTrue("Instagram Ad blocking stays ON", igAfter.blockAds)

            val ytAfter = dao.getRule(SocialPlatform.YOUTUBE.id)
            assertEquals("YouTube rule MUST remain 100% unchanged after MIGRATION_2_3", originalYoutubeRule, ytAfter)

            val usage = dao.getUsage("2026-12-14", SocialPlatform.YOUTUBE.id)
            assertNotNull(usage)
            assertEquals(620L, usage!!.secondsSpent)
            assertEquals(7, usage.adsBlocked)
        } finally {
            db.close()
        }
    }

    @Test
    fun `in-memory database seeds default Instagram and YouTube rules cleanly`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, FocusDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.focusDao()
            dao.insertRulesIfMissing(SocialPlatform.entries.map { PlatformRuleEntity.defaultFor(it) })
            val rules = dao.observeAllRules().first()
            assertEquals(SocialPlatform.entries.size, rules.size)

            val ig = rules.first { it.platformId == SocialPlatform.INSTAGRAM.id }
            assertFalse(ig.extraSettingEnabled)
            assertFalse(ig.blockSuggested)
            assertFalse(ig.blockSecondary)
            assertTrue(ig.blockShortForm)
            assertTrue(ig.blockAds)
        } finally {
            db.close()
        }
    }
}
