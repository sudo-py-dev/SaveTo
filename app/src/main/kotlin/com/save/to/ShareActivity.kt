package com.save.to

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcelable
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.withResumed
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ShareActivity : ComponentActivity() {

    private val viewModel: SaveViewModel by viewModels()
    private var request: ShareRequest? = null
    private var pickerLaunched = false
    private var saveStarted = false
    private var preparing = false
    private var progressDialog: AlertDialog? = null
    private var errorDialog: AlertDialog? = null
    private var errorMessage: String? = null

    class CreateDocumentContract : ActivityResultContract<Pair<String, String>, Uri?>() {
        override fun createIntent(context: Context, input: Pair<String, String>): Intent {
            val (mimeType, filename) = input
            return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = mimeType
                putExtra(Intent.EXTRA_TITLE, filename)
            }
        }

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
            return if (resultCode == Activity.RESULT_OK) intent?.data else null
        }
    }

    private val createDocumentLauncher = registerForActivityResult(CreateDocumentContract()) { destination ->
        if (destination == null) {
            finishCancelled()
        } else if (!saveStarted) {
            saveStarted = true
            when (val source = request) {
                is ShareRequest.File -> viewModel.saveSingleFile(source.uri, destination)
                is ShareRequest.Text -> viewModel.saveText(source.text, destination)
                else -> showErrorDialog(getString(R.string.error_file_path_missing))
            }
        }
    }

    private val openDocumentTreeLauncher = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { destination ->
        if (destination == null) {
            finishCancelled()
        } else if (!saveStarted) {
            saveStarted = true
            val source = request as? ShareRequest.Files
            if (source != null) {
                viewModel.saveMultipleFiles(source.uris, destination)
            } else {
                showErrorDialog(getString(R.string.error_files_list_missing))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pickerLaunched = savedInstanceState?.getBoolean(KEY_PICKER_LAUNCHED) == true
        saveStarted = savedInstanceState?.getBoolean(KEY_SAVE_STARTED) == true
        savedInstanceState?.getString(KEY_ERROR_MESSAGE)?.let {
            showErrorDialog(it)
            return
        }
        // The Activity retains its original share Intent. Don't duplicate potentially large extras in saved state.
        request = try {
            parseShare(intent)
        } catch (_: RuntimeException) {
            showErrorDialog(getString(R.string.error_invalid_share))
            null
        }
        observeState()

        if (saveStarted && viewModel.state.value == SaveViewModel.State.Idle) {
            // A new process cannot resume an in-flight stream with temporary URI grants.
            showErrorDialog(getString(R.string.error_save_interrupted))
        } else if (!pickerLaunched) {
            request?.let(::launchPicker)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_PICKER_LAUNCHED, pickerLaunched)
        outState.putBoolean(KEY_SAVE_STARTED, saveStarted)
        outState.putString(KEY_ERROR_MESSAGE, errorMessage)
    }

    override fun onDestroy() {
        dismissProgress()
        errorDialog?.dismiss()
        errorDialog = null
        super.onDestroy()
    }

    private fun parseShare(intent: Intent?): ShareRequest? {
        if (intent == null) {
            showErrorDialog(getString(R.string.error_intent_empty))
            return null
        }
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val clip = intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)
                val uri = streamExtra(intent) ?: clip?.uri
                if (uri != null) {
                    viewModel.requireContentUri(uri)
                    ShareRequest.File(uri)
                } else {
                    val text = (intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: clip?.text)?.toString()
                    if (!text.isNullOrEmpty()) ShareRequest.Text(text) else {
                        showErrorDialog(getString(R.string.error_no_content))
                        null
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris = streamsExtra(intent)?.takeIf { it.isNotEmpty() } ?: intent.clipData?.let { clip ->
                    (0 until clip.itemCount).map { requireNotNull(clip.getItemAt(it).uri) }
                }
                if (!uris.isNullOrEmpty()) {
                    uris.forEach(viewModel::requireContentUri)
                    ShareRequest.Files(uris)
                } else {
                    showErrorDialog(getString(R.string.error_no_files))
                    null
                }
            }
            else -> {
                showErrorDialog(getString(R.string.error_unsupported_action, intent.action))
                null
            }
        }
    }

    private fun launchPicker(source: ShareRequest) {
        lifecycleScope.launch {
            try {
                when (source) {
                    is ShareRequest.File -> {
                        preparing = true
                        showProgress(R.string.preparing_file)
                        val (name, mime) = try {
                            withContext(Dispatchers.IO) { viewModel.getFileInfo(source.uri) }
                        } finally {
                            preparing = false
                            dismissProgress()
                        }
                        withResumed {
                            if (!isFinishing) {
                                pickerLaunched = true
                                createDocumentLauncher.launch(mime to name)
                            }
                        }
                    }
                    is ShareRequest.Text -> {
                        pickerLaunched = true
                        createDocumentLauncher.launch("text/plain" to getString(R.string.default_text_filename))
                    }
                    is ShareRequest.Files -> {
                        pickerLaunched = true
                        openDocumentTreeLauncher.launch(null)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showErrorDialog(getString(R.string.error_open_picker, e.localizedMessage ?: e.javaClass.simpleName))
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { state ->
                    when (state) {
                        SaveViewModel.State.Idle -> if (!preparing) dismissProgress()
                        SaveViewModel.State.Saving -> showProgress()
                        is SaveViewModel.State.Complete -> handleComplete(state)
                    }
                }
            }
        }
    }

    private fun handleComplete(result: SaveViewModel.State.Complete) {
        dismissProgress()
        if (isFinishing) return
        if (result.errors.isEmpty()) {
            val message = if (result.totalCount == 1) {
                getString(R.string.saved_successfully)
            } else {
                resources.getQuantityString(R.plurals.saved_n_files, result.copiedCount, result.copiedCount)
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            finish()
        } else {
            val message = if (result.totalCount == 1) {
                getString(R.string.error_save_file, result.errors.first())
            } else {
                resources.getQuantityString(R.plurals.error_saved_partial, result.totalCount,
                    result.copiedCount, result.totalCount, result.errors.joinToString("\n"))
            }
            showErrorDialog(if (result.incompleteOutput) {
                "$message\n\n${getString(R.string.error_incomplete_output)}"
            } else {
                message
            })
        }
    }

    private fun finishCancelled() {
        if (isFinishing) return
        viewModel.cancelSave()
        Toast.makeText(this, R.string.save_cancelled, Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun showProgress(title: Int = R.string.saving) {
        if (isFinishing || isDestroyed || progressDialog?.isShowing == true) return
        val progressBar = ProgressBar(this).apply {
            isIndeterminate = true
            setPadding(50, 50, 50, 50)
        }
        progressDialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(progressBar)
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishCancelled() }
            .setOnCancelListener { finishCancelled() }
            .show()
    }

    private fun dismissProgress() {
        progressDialog?.dismiss()
        progressDialog = null
    }

    private fun showErrorDialog(message: String) {
        if (isFinishing || isDestroyed || errorDialog?.isShowing == true) return
        errorMessage = message
        errorDialog = AlertDialog.Builder(this)
            .setTitle(R.string.error_title)
            .setMessage(message)
            .setPositiveButton(R.string.ok) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(intent: Intent): Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri
    }

    @Suppress("DEPRECATION")
    private fun streamsExtra(intent: Intent): List<Uri>? {
        val items: List<*>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableArrayListExtra<Parcelable>(Intent.EXTRA_STREAM)
        }
        return items?.map { requireNotNull(it as? Uri) }
    }

    private sealed interface ShareRequest {
        data class File(val uri: Uri) : ShareRequest
        data class Text(val text: String) : ShareRequest
        data class Files(val uris: List<Uri>) : ShareRequest
    }

    companion object {
        private const val KEY_PICKER_LAUNCHED = "picker_launched"
        private const val KEY_SAVE_STARTED = "save_started"
        private const val KEY_ERROR_MESSAGE = "error_message"
    }
}
