package com.birddex.app.ui.detect

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.birddex.app.data.detect.Meter
import com.birddex.app.data.detect.Usage
import com.birddex.app.ui.theme.BirdDexTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DetectUsageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun showsAllowanceAndPauseNotice() {
        compose.setContent {
            BirdDexTheme {
                DetectContent(
                    state = DetectUiState(),
                    dex = DexProgress(),
                    usage = Usage(Meter(17, 30), Meter(21, 50), Meter(0, 524288000), true, false),
                    hasCamera = true,
                    onTakePhoto = {},
                    onChoosePhoto = {},
                    onChangePhoto = {},
                    onDetect = {},
                    onSelectMatch = {},
                    onSave = { _, _ -> },
                    onReport = {},
                    onOpenDex = {},
                    onDetectAnother = {},
                    onSendReport = {},
                    onCloseReport = {},
                )
            }
        }
        compose.onNodeWithText("13 of 30 identifications left · 29 uploads left").assertIsDisplayed()
        compose.onNodeWithText("Identification is paused. Try again later.").assertIsDisplayed()
    }
}
