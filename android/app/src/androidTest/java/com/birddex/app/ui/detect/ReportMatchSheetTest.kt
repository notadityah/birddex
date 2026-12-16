package com.birddex.app.ui.detect

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.birddex.app.data.feedback.FeedbackSent
import com.birddex.app.ui.theme.BirdDexTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReportMatchSheetTest {

    @get:Rule val compose = createComposeRule()

    @Test fun doneButtonDismissesSentConfirmationImmediately() {
        var dismissed = false
        compose.setContent {
            BirdDexTheme {
                ReportMatchSheet(
                    photo = null,
                    details = "",
                    report = ReportUiState(sent = FeedbackSent(photoUploaded = true)),
                    onSend = {},
                    onDismiss = { dismissed = true },
                )
            }
        }

        compose.onNodeWithText("Thanks for the report!").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(true, dismissed)
    }

    @Test fun photoUploadFailureNoteIsShownWhenPhotoWasNotSent() {
        compose.setContent {
            BirdDexTheme {
                ReportMatchSheet(
                    photo = null,
                    details = "",
                    report = ReportUiState(sent = FeedbackSent(photoUploaded = false)),
                    onSend = {},
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithText("Your photo couldn't be sent, but the report was.").assertIsDisplayed()
    }
}
