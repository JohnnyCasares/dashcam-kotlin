package dev.dashcam.poc.data

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * At most one copy of each kind of log at a time. The app that the user chooses can read it, and nothing else.
 * [ending] is that of the name, which begins with the time of the trip.
 */
internal class SharedCopies(private val context: Context, ending: String, private val type: String) {
    /** The only folder that the file provider in the manifest gives access to. */
    private val copies = CopyFolder(File(context.cacheDir, "shared-trip-logs"), ending)

    suspend fun share(startMs: Long, text: String) {
        val copy = withContext(Dispatchers.IO) {
            copies.replace("Colmena_${SimpleDateFormat("yyyyMMdd_HHmm", Locale.ROOT).format(Date(startMs))}", text)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.trip-logs", copy)
        val send = Intent(Intent.ACTION_SEND)
            .setType(type)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Without it the flag above would not reach the chosen app.
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) { copies.delete() }
}

/** The copies with this [ending]. Others in the same folder can still be in use by the app that got them. */
internal class CopyFolder(private val directory: File, private val ending: String) {
    fun replace(name: String, text: String): File {
        delete()
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create the folder for the copy")
        return File(directory, name + ending).apply { writeText(text) }
    }

    fun delete() {
        val copies = directory.listFiles { file -> file.name.endsWith(ending) }.orEmpty()
        if (!copies.all { it.delete() }) throw IOException("Cannot delete the copies")
    }
}
