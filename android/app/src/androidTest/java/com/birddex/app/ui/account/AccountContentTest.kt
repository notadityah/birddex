package com.birddex.app.ui.account

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.birddex.app.data.auth.SessionState
import com.birddex.app.ui.theme.BirdDexTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountContentTest {

    @get:Rule val compose = createComposeRule()

    @Test fun offlineStateOffersRetryAndSignOut() {
        var retried = false
        var signedOut = false
        compose.setContent {
            BirdDexTheme {
                AccountContent(
                    session = SessionState.Unknown,
                    offline = true,
                    signingOut = false,
                    anonymity = AnonymitySetting(),
                    stats = AccountStats(),
                    resetting = false,
                    onRefresh = { retried = true },
                    onToggleAnonymous = {},
                    onRetrySettings = {},
                    onShowWelcome = {},
                    onOpenFeedback = {},
                    onResetCollection = {},
                    onSignOut = { signedOut = true },
                )
            }
        }

        compose.onNodeWithText("Retry").assertIsDisplayed().performClick()
        compose.onNodeWithText("Sign out").assertIsDisplayed().performClick()

        assertEquals(true, retried)
        assertEquals(true, signedOut)
    }
}
