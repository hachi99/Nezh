package com.hachicorp.nezh.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

/**
 * Opens Android's image picker for a playlist's cover: the system photo picker where there is one,
 * else the document picker for images (no storage permission either way). A chosen image goes to
 * [onPicked]; cancelling does nothing.
 */
@Composable
internal fun rememberCoverPicker(onPicked: (Uri) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { image ->
        if (image != null) onPicked(image)
    }
    return { launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}
