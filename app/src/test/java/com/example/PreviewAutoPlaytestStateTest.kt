package com.example

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class PreviewAutoPlaytestStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun removingTheScreenPreservesTheBatchAndItsCompletedCheckpoint() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val progress = context.getSharedPreferences("preview_automatic_playtest_v1", Context.MODE_PRIVATE)
        val displayed = mutableStateOf(true)
        progress.edit().putString("seed", "2").putInt("completedTurn", 6).commit()
        try {
            compose.setContent {
                if (displayed.value) PreviewAutoPlaytest()
            }
            compose.onNodeWithText("Automatic playtest · Preview").performClick()
            waitForResults(6)
            compose.onNodeWithText("Continue to 12").performClick()
            waitForResults(12)
            assertEquals(12, progress.getInt("completedTurn", 0))

            compose.runOnIdle { displayed.value = false }
            compose.runOnIdle { displayed.value = true }
            compose.onNodeWithText("Automatic playtest · Preview").performClick()
            waitForResults(12)
            compose.onNodeWithText("Seed: 2").assertExists()
            compose.onNodeWithText("By turn 6:", substring = true).assertExists()
        } finally {
            progress.edit().clear().commit()
        }
    }

    private fun waitForResults(turn: Int) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("Runs at turn $turn").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
