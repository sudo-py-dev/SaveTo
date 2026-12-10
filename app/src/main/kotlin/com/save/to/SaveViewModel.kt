package com.save.to

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.io.OutputStream

open class SaveViewModel(application: Application) : AndroidViewModel(application) {

    sealed interface State {
        data object Idle : State
        data object Saving : State
        data class Complete(
            val copiedCount: Int,
            val totalCount: Int,
            val errors: List<String>
        ) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private var saveJob: Job? = null

    private val resolver: ContentResolver
        get() = getApplication<Application>().contentResolver

    fun saveSingleFile(sourceUri: Uri, destUri: Uri) = saveOne(destUri) {
        copyFile(sourceUri, destUri)
    }

    fun saveText(text: String, destUri: Uri) = saveOne(destUri) {
        writeDestination(destUri) { output -> output.write(text.toByteArray(Charsets.UTF_8)) }
    }

    private fun saveOne(destUri: Uri, write: suspend () -> Unit) = startSave {
        try {
            requireContentUri(destUri)
            write()
            State.Complete(1, 1, emptyList())
        } catch (e: CancellationException) {
            tryDeleteDocument(destUri)
            throw e
        } catch (e: Exception) {
            tryDeleteDocument(destUri)
            State.Complete(0, 1, listOf(errorDetail(e)))
        }
    }

    fun saveMultipleFiles(sourceUris: List<Uri>, treeUri: Uri) = startSave {
        val parentUri = try {
            currentCoroutineContext().ensureActive()
            requireContentUri(treeUri)
            buildDocumentUriUsingTree(treeUri, getTreeDocumentId(treeUri))
        } catch (e: IllegalArgumentException) {
            return@startSave State.Complete(0, sourceUris.size, listOf(errorDetail(e)))
        }
        var copiedCount = 0
        val errors = mutableListOf<String>()
        for (sourceUri in sourceUris) {
            currentCoroutineContext().ensureActive()
            var name = DEFAULT_FILENAME
            var destUri: Uri? = null
            try {
                val (resolvedName, mime) = getFileInfo(sourceUri)
                name = resolvedName
                currentCoroutineContext().ensureActive()
                destUri = createDocument(resolver, parentUri, mime, name)
                    ?: throw IOException("Could not create file")
                copyFile(sourceUri, destUri)
                copiedCount++
            } catch (e: CancellationException) {
                destUri?.let(::tryDeleteDocument)
                throw e
            } catch (e: Exception) {
                destUri?.let(::tryDeleteDocument)
                errors.add("$name: ${errorDetail(e)}")
            }
        }
        State.Complete(copiedCount, sourceUris.size, errors)
    }

    fun cancelSave() {
        saveJob?.cancel()
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun startSave(work: suspend () -> State.Complete) {
        // A picker result is a one-shot operation, including after Activity recreation.
        if (!_state.compareAndSet(State.Idle, State.Saving)) return
        // Enter the cleanup path even if cancellation arrives before the IO worker starts.
        saveJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.ATOMIC) {
            val result = work()
            ensureActive()
            _state.value = result
        }
    }

    internal fun getFileInfo(uri: Uri): Pair<String, String> {
        requireContentUri(uri)
        var mime = optionalMetadata { resolver.getType(uri) }
        val name = optionalMetadata {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
        }?.let(::sanitizeFilename) ?: DEFAULT_FILENAME

        if (mime.isNullOrBlank() || '*' in mime || mime == DEFAULT_MIME) {
            val extension = name.substringAfterLast('.', "").lowercase()
            mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: DEFAULT_MIME
        }
        return name to mime
    }

    private inline fun <T> optionalMetadata(read: () -> T): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        // Display name and MIME are optional. Actual read access is checked when copying.
        null
    }

    private suspend fun copyFile(sourceUri: Uri, destUri: Uri) {
        requireContentUri(sourceUri)
        val context = currentCoroutineContext()
        context.ensureActive()
        val input = resolver.openInputStream(sourceUri)
            ?: throw IOException("Could not open input stream")
        input.use { src ->
            writeDestination(destUri) { dst ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    context.ensureActive()
                    val bytesRead = src.read(buffer)
                    context.ensureActive()
                    if (bytesRead < 0) break
                    if (bytesRead > 0) {
                        dst.write(buffer, 0, bytesRead)
                    } else {
                        // A broken provider stream can return zero repeatedly for a bulk read.
                        val byte = src.read()
                        context.ensureActive()
                        if (byte < 0) break
                        dst.write(byte)
                    }
                }
            }
        }
        context.ensureActive()
    }

    private suspend fun writeDestination(destUri: Uri, write: (OutputStream) -> Unit) {
        val context = currentCoroutineContext()
        context.ensureActive()
        val output = resolver.openOutputStream(destUri, "w")
            ?: throw IOException("Could not open output stream")
        output.use { dst ->
            context.ensureActive()
            write(dst)
            context.ensureActive()
            dst.flush()
        }
        // Some providers only commit on close, which can also fail.
        context.ensureActive()
    }

    private fun tryDeleteDocument(uri: Uri) {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return
        try {
            deleteDocument(resolver, uri)
        } catch (_: Exception) {
            // Some destinations cannot be deleted. Keep the original copy error.
        }
    }

    private fun sanitizeFilename(name: String): String {
        return name.map { if (it.isISOControl() || it in "\\/:*?\"<>|") '_' else it }
            .joinToString("").trim().takeUnless { it.isEmpty() || it == "." || it == ".." }
            ?: DEFAULT_FILENAME
    }

    internal open fun getTreeDocumentId(uri: Uri): String = DocumentsContract.getTreeDocumentId(uri)
    internal open fun buildDocumentUriUsingTree(uri: Uri, docId: String): Uri = DocumentsContract.buildDocumentUriUsingTree(uri, docId)
    internal open fun createDocument(resolver: ContentResolver, parentUri: Uri, mimeType: String, displayName: String): Uri? =
        DocumentsContract.createDocument(resolver, parentUri, mimeType, displayName)
    internal open fun deleteDocument(resolver: ContentResolver, uri: Uri) {
        DocumentsContract.deleteDocument(resolver, uri)
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val DEFAULT_FILENAME = "shared_file"
        private const val DEFAULT_MIME = "application/octet-stream"

        internal fun requireContentUri(uri: Uri) {
            require(uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()) {
                "Expected a shared content URI"
            }
        }

        private fun errorDetail(e: Exception) = e.localizedMessage ?: e.message ?: "Unknown I/O error"
    }
}
