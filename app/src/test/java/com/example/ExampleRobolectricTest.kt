package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun `read app name string from context`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val appName = context.getString(R.string.app_name)
        assertEquals("Arrow Solver", appName)
    }

    @Test
    fun `navigate across Engine Lab and Tuning tabs`() {
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Automated Arrow Puzzle Solver").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_tab_lab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("practice_puzzle_canvas").assertIsDisplayed()

        composeRule.onNodeWithTag("lab_mode_analyzer_tab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("analyze_sample_button").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("nav_tab_tuning").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("reset_defaults_button").assertIsDisplayed()
    }
}
