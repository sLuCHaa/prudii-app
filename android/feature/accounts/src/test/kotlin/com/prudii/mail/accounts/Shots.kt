package com.prudii.mail.accounts

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onRoot
import java.io.File

/** The folder for the pictures; tests only draw them if this variable is set. */
private val folder: String? = System.getenv("PRUDII_SHOTS")

internal val shotsWanted: Boolean get() = folder != null

internal fun ComposeTestRule.saveShot(task: String, name: String) {
    val file = File(File(folder ?: return, task).apply { mkdirs() }, "$name.png")
    file.outputStream().use { onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
}
