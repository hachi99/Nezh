package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The image picker of a playlist's cover: what it asks Android for, and what a choice or a cancel does. */
@RunWith(AndroidJUnit4::class)
class CoverPickerTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** Answers every launch with [answer], as the system picker would; records what was asked. */
    private class FakePicker(private val answer: Uri?) : ActivityResultRegistry() {
        val asked = mutableListOf<Any?>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            asked += input
            dispatchResult(requestCode, answer)
        }
    }

    private fun pick(answer: Uri?): Pair<FakePicker, List<Uri>> {
        val registry = FakePicker(answer)
        val owner = object : ActivityResultRegistryOwner { override val activityResultRegistry = registry }
        val picked = mutableListOf<Uri>()
        lateinit var launch: () -> Unit
        compose.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                launch = rememberCoverPicker { picked += it }
            }
        }
        compose.runOnIdle { launch() }
        compose.waitForIdle()
        return registry to picked
    }

    @Test
    fun aChosenImageIsHandedOn() {
        val image = Uri.parse("content://media/picker/0/42")
        val (picker, picked) = pick(image)
        assertEquals(listOf(image), picked)
        // Images only, from Android's own picker: no storage permission involved.
        val request = picker.asked.single() as PickVisualMediaRequest
        assertEquals(ActivityResultContracts.PickVisualMedia.ImageOnly, request.mediaType)
    }

    @Test
    fun cancellingHandsOnNothing() {
        val (picker, picked) = pick(null)
        assertEquals(1, picker.asked.size)
        assertTrue(picked.isEmpty())
    }
}
