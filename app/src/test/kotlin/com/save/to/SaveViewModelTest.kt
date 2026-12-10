package com.save.to

import android.app.Application
import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import io.mockk.*
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class SaveViewModelTest {

    private val application: Application = mockk(relaxed = true)
    private val contentResolver: ContentResolver = mockk(relaxed = true)
    private lateinit var viewModel: SaveViewModel

    @Before
    fun setUp() {
        MockKAnnotations.init(this)
        every { application.contentResolver } returns contentResolver
        // Use spyk to mock the internal open helper methods of SaveViewModel
        viewModel = spyk(SaveViewModel(application))
    }

    @After
    fun tearDown() {
        clearAllMocks()
    }

    private suspend fun awaitCompletion(viewModel: SaveViewModel): SaveViewModel.State.Complete {
        return withTimeout(10_000) { viewModel.state.filterIsInstance<SaveViewModel.State.Complete>().first() }
    }

    @Test
    fun getFileInfo_success() {
        val uri = Uri.parse("content://authority/path")
        val cursor = mockk<Cursor>(relaxed = true)
        every { contentResolver.getType(uri) } returns "image/png"
        every { contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null) } returns cursor
        every { cursor.moveToFirst() } returns true
        every { cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME) } returns 0
        every { cursor.getString(0) } returns "test_image.png"

        val fileInfo = viewModel.getFileInfo(uri)

        assertEquals("test_image.png", fileInfo.first)
        assertEquals("image/png", fileInfo.second)
    }

    @Test
    fun getFileInfo_securityException_fallsBack() {
        val uri = Uri.parse("content://authority/path")
        every { contentResolver.getType(uri) } returns "image/png"
        every { contentResolver.query(uri, any(), any(), any(), any()) } throws SecurityException("Permission Denied")

        val fileInfo = viewModel.getFileInfo(uri)

        assertEquals("shared_file", fileInfo.first)
        assertEquals("image/png", fileInfo.second)
    }

    @Test
    fun saveSingleFile_success() = runBlocking {
        val sourceUri = Uri.parse("content://source")
        val destUri = Uri.parse("content://dest")
        val testData = "Hello SaveTo".toByteArray()

        val inputStream = ByteArrayInputStream(testData)
        val outputStream = ByteArrayOutputStream()

        every { contentResolver.openInputStream(sourceUri) } returns inputStream
        every { contentResolver.openOutputStream(destUri, "w") } returns outputStream

        viewModel.saveSingleFile(sourceUri, destUri)

        val completeState = awaitCompletion(viewModel)

        assertEquals(1, completeState.copiedCount)
        assertEquals(1, completeState.totalCount)
        assertTrue(completeState.errors.isEmpty())
        assertArrayEquals(testData, outputStream.toByteArray())
    }

    @Test
    fun saveSingleFile_ioException_handlesGracefullyAndDeletesDest() = runBlocking {
        val sourceUri = Uri.parse("content://source")
        val destUri = Uri.parse("content://dest")

        every { contentResolver.openInputStream(sourceUri) } throws IOException("Disk Full")
        
        // Mock ViewModel's own deleteDocument method
        every { viewModel.deleteDocument(contentResolver, destUri) } returns true

        viewModel.saveSingleFile(sourceUri, destUri)

        val completeState = awaitCompletion(viewModel)

        assertEquals(0, completeState.copiedCount)
        assertEquals(1, completeState.totalCount)
        assertEquals(1, completeState.errors.size)
        assertEquals("Disk Full", completeState.errors.first())

        verify { viewModel.deleteDocument(contentResolver, destUri) }
    }

    @Test
    fun failedCopyFlagsIncompleteOutputWhenProviderDeclinesDeletion() = runBlocking {
        val source = Uri.parse("content://source/document/one")
        val destination = Uri.parse("content://target/document/two")
        every { contentResolver.openInputStream(source) } returns ByteArrayInputStream(byteArrayOf(1))
        every { contentResolver.openOutputStream(destination, "w") } returns object : OutputStream() {
            override fun write(value: Int) = throw IOException("Destination full")
        }
        every { viewModel.deleteDocument(contentResolver, destination) } returns false

        viewModel.saveSingleFile(source, destination)

        val result = awaitCompletion(viewModel)
        assertEquals(0, result.copiedCount)
        assertEquals(listOf("Destination full"), result.errors)
        assertTrue(result.incompleteOutput)
        verify(exactly = 1) { viewModel.deleteDocument(contentResolver, destination) }
    }

    @Test
    fun identicalSourceAndDestinationDoesNotOpenOrDeleteTheSource() = runBlocking {
        val document = Uri.parse("content://test.documents/document/source")

        viewModel.saveSingleFile(document, document)

        val result = awaitCompletion(viewModel)
        assertEquals(0, result.copiedCount)
        assertEquals(1, result.errors.size)
        assertFalse(result.incompleteOutput)
        verify(exactly = 0) { contentResolver.openOutputStream(any(), any()) }
        verify(exactly = 0) { viewModel.deleteDocument(contentResolver, any()) }
    }

    @Test
    fun saveMultipleFiles_partialFailure() = runBlocking {
        val sourceUri1 = Uri.parse("content://source1")
        val sourceUri2 = Uri.parse("content://source2")
        val treeUri = Uri.parse("content://authority/tree/treeId")
        val testData = "Multi File Data".toByteArray()

        val inputStream1 = ByteArrayInputStream(testData)
        val outputStream1 = ByteArrayOutputStream()

        val destUri1 = Uri.parse("content://authority/tree/treeId/document/file1")

        // Stub static methods through our ViewModel's open helpers
        every { viewModel.getTreeDocumentId(treeUri) } returns "treeId"
        every { viewModel.buildDocumentUriUsingTree(treeUri, "treeId") } returns Uri.parse("content://treeDocUri")
        every { viewModel.createDocument(contentResolver, any(), "text/plain", "file1.txt") } returns destUri1
        every { viewModel.createDocument(contentResolver, any(), "text/plain", "file2.txt") } returns null

        // Mock ContentResolver queries for metadata
        val cursor1 = mockk<Cursor>(relaxed = true)
        every { contentResolver.query(sourceUri1, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null) } returns cursor1
        every { cursor1.moveToFirst() } returns true
        every { cursor1.getColumnIndex(OpenableColumns.DISPLAY_NAME) } returns 0
        every { cursor1.getString(0) } returns "file1.txt"
        every { contentResolver.getType(sourceUri1) } returns "text/plain"

        val cursor2 = mockk<Cursor>(relaxed = true)
        every { contentResolver.query(sourceUri2, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null) } returns cursor2
        every { cursor2.moveToFirst() } returns true
        every { cursor2.getColumnIndex(OpenableColumns.DISPLAY_NAME) } returns 0
        every { cursor2.getString(0) } returns "file2.txt"
        every { contentResolver.getType(sourceUri2) } returns "text/plain"

        // Mock Streams
        every { contentResolver.openInputStream(sourceUri1) } returns inputStream1
        every { contentResolver.openOutputStream(destUri1, "w") } returns outputStream1

        // Run multiple save
        viewModel.saveMultipleFiles(listOf(sourceUri1, sourceUri2), treeUri)

        val completeState = awaitCompletion(viewModel)

        assertEquals(1, completeState.copiedCount)
        assertEquals(2, completeState.totalCount)
        assertEquals(1, completeState.errors.size)
        assertTrue(completeState.errors.first().contains("Could not create file"))
        assertArrayEquals(testData, outputStream1.toByteArray())
    }

    @Test
    fun outputOpenFailureClosesInputAndDeletesCreatedDocument() = runBlocking {
        val source = Uri.parse("content://share/source")
        val destination = Uri.parse("content://documents/created")
        val closes = AtomicInteger()
        every { contentResolver.openInputStream(source) } returns object : ByteArrayInputStream(byteArrayOf(1)) {
            override fun close() { closes.incrementAndGet() }
        }
        every { contentResolver.openOutputStream(destination, "w") } returns null
        every { viewModel.deleteDocument(contentResolver, destination) } returns true

        viewModel.saveSingleFile(source, destination)

        assertEquals(0, awaitCompletion(viewModel).copiedCount)
        assertEquals(1, closes.get())
        verify(exactly = 1) { viewModel.deleteDocument(contentResolver, destination) }
    }

    @Test
    fun fullDestinationAndCloseFailureAreNotCountedAndBatchContinues() = runBlocking {
        val tree = Uri.parse("content://documents/tree/folder")
        val destinations = (0..2).map { Uri.parse("content://documents/document/$it") }
        val sources = (0..2).map { Uri.parse("content://share/$it") }
        val data = ByteArray(96 * 1024) { it.toByte() }
        val last = ByteArrayOutputStream()
        val writeCalls = AtomicInteger()
        val outputs = listOf(object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (writeCalls.incrementAndGet() == 2) throw IOException("No space left on device")
            }
        }, object : ByteArrayOutputStream() {
            override fun close() { throw IOException("Provider commit failed") }
        }, last)
        destinations.forEachIndexed { i, dest ->
            every { viewModel.createDocument(contentResolver, any(), any(), "file$i") } returns dest
            every { contentResolver.openOutputStream(dest, "w") } returns outputs[i]
            every { contentResolver.openInputStream(sources[i]) } returns ByteArrayInputStream(data)
            every { contentResolver.getType(sources[i]) } returns "application/octet-stream"
            stubName(sources[i], "file$i")
        }
        every { viewModel.deleteDocument(contentResolver, any()) } returns true

        viewModel.saveMultipleFiles(sources, tree)

        val result = awaitCompletion(viewModel)
        assertEquals(1, result.copiedCount)
        assertEquals(3, result.totalCount)
        assertEquals(listOf("file0: No space left on device", "file1: Provider commit failed"), result.errors)
        assertArrayEquals(data, last.toByteArray())
        verify(exactly = 1) { viewModel.deleteDocument(contentResolver, destinations[0]) }
        verify(exactly = 1) { viewModel.deleteDocument(contentResolver, destinations[1]) }
        verify(exactly = 0) { viewModel.deleteDocument(contentResolver, destinations[2]) }
    }

    @Test
    fun streaming128MiBUsesBoundedReadsAndPreservesDigest() = runBlocking {
        val source = Uri.parse("content://share/large")
        val destination = Uri.parse("content://documents/large")
        val size = 128 * 1024 * 1024
        val sample = ByteArray(1024) { (it xor (it shr 3)).toByte() }
        val expected = MessageDigest.getInstance("SHA-256")
        repeat(size / sample.size) { expected.update(sample) }
        val actual = MessageDigest.getInstance("SHA-256")
        var read = 0
        var written = 0
        every { contentResolver.openInputStream(source) } returns object : InputStream() {
            override fun read(): Int = error("Unexpected single byte read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (read == size) return -1
                check(len <= 64 * 1024)
                val count = minOf(len, size - read, sample.size)
                sample.copyInto(b, off, 0, count)
                read += count
                return count
            }
        }
        every { contentResolver.openOutputStream(destination, "w") } returns object : OutputStream() {
            override fun write(b: Int) = error("Unexpected single byte write")
            override fun write(b: ByteArray, off: Int, len: Int) {
                actual.update(b, off, len)
                written += len
            }
        }

        viewModel.saveSingleFile(source, destination)

        assertEquals(1, awaitCompletion(viewModel).copiedCount)
        assertEquals(size, written)
        assertArrayEquals(expected.digest(), actual.digest())
    }

    @Test
    fun rapidRepeatedResultsCopyOnlyOnce() = runBlocking {
        val source = Uri.parse("content://share/source")
        val destination = Uri.parse("content://documents/destination")
        val output = ByteArrayOutputStream()
        every { contentResolver.openInputStream(source) } returns ByteArrayInputStream(byteArrayOf(42))
        every { contentResolver.openOutputStream(destination, "w") } returns output
        repeat(250) { viewModel.saveSingleFile(source, destination) }
        assertEquals(1, awaitCompletion(viewModel).copiedCount)
        verify(exactly = 1) { contentResolver.openInputStream(source) }
        assertArrayEquals(byteArrayOf(42), output.toByteArray())
    }

    @Test
    fun cancellationAfterAReadClosesStreamsAndRemovesTheInFlightFile() {
        val source = Uri.parse("content://share/source")
        val destination = Uri.parse("content://documents/destination")
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val deleted = CountDownLatch(1)
        val closes = AtomicInteger()
        val output = object : ByteArrayOutputStream() {
            override fun close() { closes.incrementAndGet() }
        }
        every { contentResolver.openOutputStream(destination, "w") } returns output
        every { contentResolver.openInputStream(source) } returns object : InputStream() {
            override fun read(): Int = error("Unexpected read")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                entered.countDown()
                check(proceed.await(5, TimeUnit.SECONDS))
                return 1
            }
            override fun close() { closes.incrementAndGet() }
        }
        every { viewModel.deleteDocument(contentResolver, destination) } answers {
            deleted.countDown()
            true
        }
        viewModel.saveSingleFile(source, destination)
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            viewModel.cancelSave()
        } finally {
            proceed.countDown()
        }
        assertTrue(deleted.await(5, TimeUnit.SECONDS))
        assertEquals(2, closes.get())
        assertEquals(0, output.size())
        assertFalse(viewModel.state.value is SaveViewModel.State.Complete)
    }

    @Test
    fun manyFilesIncludingEmptyFilesAndBadUrisContinueIndependently() = runBlocking {
        val tree = Uri.parse("content://documents/tree/folder")
        val source = Uri.parse("content://share/empty")
        val invalid = Uri.parse("https://example.invalid/not-a-stream")
        val dest = Uri.parse("content://documents/document/empty")
        every { contentResolver.getType(source) } returns "*/*"
        stubName(source, "  naïve? שם\u0000.TXT  ")
        every { viewModel.createDocument(contentResolver, any(), "text/plain", "naïve_ שם_.TXT") } returns dest
        every { contentResolver.openInputStream(source) } answers { ByteArrayInputStream(byteArrayOf()) }
        every { contentResolver.openOutputStream(dest, "w") } answers { ByteArrayOutputStream() }

        viewModel.saveMultipleFiles(List(250) { if (it % 25 == 0) invalid else source }, tree)

        val result = awaitCompletion(viewModel)
        assertEquals(240, result.copiedCount)
        assertEquals(250, result.totalCount)
        assertEquals(10, result.errors.size)
        verify(exactly = 0) { contentResolver.openInputStream(invalid) }
        verify(exactly = 240) { contentResolver.query(source, any(), any(), any(), any()) }
    }

    private fun stubName(uri: Uri, name: String) {
        every { contentResolver.query(uri, any(), any(), any(), any()) } answers {
            android.database.MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf(name)) }
        }
    }

}
