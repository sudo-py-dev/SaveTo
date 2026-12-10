package com.save.to

import android.app.Activity
import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.SpannableString
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowActivity
import org.robolectric.shadows.ShadowContentResolver
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
@LooperMode(LooperMode.Mode.PAUSED)
class ShareActivityTest {
    @Test
    fun slowMetadataNeverBlocksMainOrOpensTheSourceBeforePicker() {
        val queried = CountDownLatch(1)
        val release = CountDownLatch(1)
        val ranOnMain = AtomicBoolean(false)
        ShadowContentResolver.registerProviderInternal("slow.share", object : ContentProvider() {
            override fun onCreate(): Boolean = true
            override fun getType(uri: Uri): String = "text/plain"
            override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
                ranOnMain.set(Looper.myLooper() == Looper.getMainLooper())
                queried.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf("notes.txt")) }
            }
            override fun openFile(uri: Uri, mode: String): android.os.ParcelFileDescriptor? =
                throw AssertionError("Source bytes opened before picker")
            override fun insert(uri: Uri, values: ContentValues?): Uri? = error("Unexpected insert")
            override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected delete")
            override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("Unexpected update")
        })
        val uri = Uri.parse("content://slow.share/file")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            clipData = ClipData.newRawUri("shared file", uri)
        }
        Robolectric.buildActivity(ShareActivity::class.java, intent).setup().use { controller ->
            val appActivity = controller.get()
            try {
                assertTrue(queried.await(5, TimeUnit.SECONDS))
                assertFalse(ranOnMain.get())
                assertNull(shadowOf(appActivity).peekNextStartedActivityForResult())
                val mainCallback = AtomicBoolean(false)
                Handler(Looper.getMainLooper()).post { mainCallback.set(true) }
                shadowOf(Looper.getMainLooper()).idle()
                assertTrue(mainCallback.get())
            } finally {
                release.countDown()
            }
            val picker = waitForPicker(appActivity)
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
            assertEquals("notes.txt", picker.intent.getStringExtra(Intent.EXTRA_TITLE))
        }
    }

    @Test
    fun recreatingWithPickerOpenDoesNotRelaunchAndSavesOriginalSpannedTextAsUtf8() {
        val firstText = "Résumé שלום 🙂\n"
        val remainingText = "Other share."
        val firstUri = Uri.parse("content://test.documents/first")
        val otherUri = Uri.parse("content://test.documents/other")
        val first = Robolectric.buildActivity(ShareActivity::class.java, textShare(firstText)).setup()
        val firstPicker = waitForPicker(first.get())
        first.recreate()
        val newActivity = first.get()
        val firstOutput = ByteArrayOutputStream()
        val otherOutput = ByteArrayOutputStream()
        shadowOf(newActivity.contentResolver).registerOutputStream(firstUri, firstOutput)
        shadowOf(newActivity.contentResolver).registerOutputStream(otherUri, otherOutput)
        assertNull(shadowOf(newActivity).peekNextStartedActivityForResult())
        Robolectric.buildActivity(ShareActivity::class.java, textShare(remainingText)).setup().use { other ->
            val otherPicker = waitForPicker(other.get())
            assertTrue(other.get().activityResultRegistry.dispatchResult(otherPicker.requestCode, Activity.RESULT_OK,
                Intent().setData(otherUri)))
            assertTrue(newActivity.activityResultRegistry.dispatchResult(firstPicker.requestCode, Activity.RESULT_OK,
                Intent().setData(firstUri)))
            pumpMainUntil { newActivity.isFinishing && other.get().isFinishing }
            assertArrayEquals(firstText.toByteArray(Charsets.UTF_8), firstOutput.toByteArray())
            assertArrayEquals(remainingText.toByteArray(Charsets.UTF_8), otherOutput.toByteArray())
        }
        first.close()
    }

    @Test
    fun pickerCancellationFinishesWithoutCreatingATextCacheFile() {
        Robolectric.buildActivity(ShareActivity::class.java, textShare("Discard this")).setup().use { controller ->
            val appActivity = controller.get()
            val filesBefore = appActivity.cacheDir.list()?.toSet()
            val picker = waitForPicker(appActivity)
            shadowOf(appActivity).receiveResult(picker.intent, Activity.RESULT_CANCELED, null)
            pumpMainUntil { appActivity.isFinishing }
            assertEquals(filesBefore, appActivity.cacheDir.list()?.toSet())
        }
    }

    @Test
    fun unsupportedUriShowsAnErrorInsteadOfOpeningAPicker() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, Uri.parse("https://example.invalid/photo"))
        Robolectric.buildActivity(ShareActivity::class.java, intent).setup().use { controller ->
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(shadowOf(controller.get()).peekNextStartedActivityForResult())
            assertTrue(ShadowAlertDialog.getLatestAlertDialog().isShowing)
        }
    }

    private fun textShare(text: String) = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, SpannableString(text))
    }

    private fun waitForPicker(activity: ShareActivity): ShadowActivity.IntentForResult {
        val shadow = shadowOf(activity)
        pumpMainUntil { shadow.peekNextStartedActivityForResult() != null }
        return shadow.nextStartedActivityForResult
    }

    private fun pumpMainUntil(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertTrue("Expected activity state was not reached", condition())
    }
}
