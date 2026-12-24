package com.example.apps

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppLimitStoreTest {
    private lateinit var store: AppLimitStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences(AppLimitStore.PREFERENCES_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        store = AppLimitStore(context)
    }

    @Test
    fun limitCanBeSetReadAndCleared() {
        assertNull(store.getLimitMinutes("com.example.video"))

        store.setLimitMinutes("com.example.video", 30)
        assertEquals(30, store.getLimitMinutes("com.example.video"))
        assertEquals(mapOf("com.example.video" to 30), store.getAllLimits())

        store.setLimitMinutes("com.example.video", null)
        assertNull(store.getLimitMinutes("com.example.video"))
        assertTrue(store.getAllLimits().isEmpty())
    }

    @Test
    fun usageAccumulatesPerDayAndTriggersAtLimit() {
        store.setLimitMinutes("com.example.video", 1)

        store.addUsedSeconds("com.example.video", 59L, today = "2026-12-25")
        assertFalse(store.isLimitReached("com.example.video", today = "2026-12-25"))

        store.addUsedSeconds("com.example.video", 1L, today = "2026-12-25")
        assertEquals(60L, store.getUsedSecondsToday("com.example.video", today = "2026-12-25"))
        assertTrue(store.isLimitReached("com.example.video", today = "2026-12-25"))

        // A new day starts from zero.
        assertFalse(store.isLimitReached("com.example.video", today = "2026-12-26"))
    }

    @Test
    fun extraMinutesExtendTodayOnly() {
        store.setLimitMinutes("com.example.video", 1)
        store.addUsedSeconds("com.example.video", 60L, today = "2026-12-25")
        assertTrue(store.isLimitReached("com.example.video", today = "2026-12-25"))

        store.addExtraMinutesToday("com.example.video", 5, today = "2026-12-25")
        assertEquals(
            6,
            store.getEffectiveLimitMinutes("com.example.video", today = "2026-12-25")
        )
        assertFalse(store.isLimitReached("com.example.video", today = "2026-12-25"))

        // The standing limit is unchanged and tomorrow has no extension.
        assertEquals(1, store.getLimitMinutes("com.example.video"))
        assertEquals(
            1,
            store.getEffectiveLimitMinutes("com.example.video", today = "2026-12-26")
        )
    }

    @Test
    fun unlimitedAppNeverTriggers() {
        store.addUsedSeconds("com.example.free", 10_000L, today = "2026-12-25")
        assertFalse(store.isLimitReached("com.example.free", today = "2026-12-25"))
    }
}
