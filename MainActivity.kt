package com.infinity.statussaver

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.util.Size
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.util.concurrent.Executors

data class Status(val uri: Uri, val name: String, val mime: String, val time: Long)

class MainActivity : Activity() {
    private val io = Executors.newFixedThreadPool(3)
    private val items = mutableListOf<Status>()
    private lateinit var hint: TextView
    private lateinit var grid: GridView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pick = Button(this).apply {
            text = "Choose status folder"
            setOnClickListener { chooseFolder() }
        }
        hint = TextView(this).apply { setPadding(32, 16, 32, 16) }
        grid = GridView(this).apply {
            numColumns = 3
            horizontalSpacing = 4
            verticalSpacing = 4
            adapter = Thumbs()
            setOnItemClickListener { _, _, i, _ -> save(items[i]) }
            setOnItemLongClickListener { _, _, i, _ -> open(items[i]); true }
        }
        root.addView(pick)
        root.addView(hint)
        root.addView(grid)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun chooseFolder() {
        val start = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Android/media/com.whatsapp/WhatsApp/Media/.Statuses")
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, start), 1)
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val tree = data?.data ?: return
        if (code != 1 || result != RESULT_OK) return
        if (!DocumentsContract.getTreeDocumentId(tree).endsWith(".Statuses")) {
            Toast.makeText(this, "Wrong folder. Pick .Statuses", Toast.LENGTH_LONG).show()
            return
        }
        contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        getPreferences(MODE_PRIVATE).edit().putString("tree", tree.toString()).apply()
        load()
    }

    private fun load() {
        val saved = getPreferences(MODE_PRIVATE).getString("tree", null)
        if (saved == null) {
            hint.text = "View some statuses in WhatsApp, then choose the .Statuses folder and tap \"Use this folder\"."
            return
        }
        io.execute {
            val found = mutableListOf<Status>()
            val ok = runCatching {
                val tree = Uri.parse(saved)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(
                    tree, DocumentsContract.getTreeDocumentId(tree))
                val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
                    Document.COLUMN_MIME_TYPE, Document.COLUMN_LAST_MODIFIED)
                contentResolver.query(children, cols, null, null, null)!!.use { c ->
                    while (c.moveToNext()) {
                        val mime = c.getString(2) ?: continue
                        if (!mime.startsWith("image/") && !mime.startsWith("video/")) continue
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                        found.add(Status(uri, c.getString(1), mime, c.getLong(3)))
                    }
                }
            }.isSuccess
            runOnUiThread {
                items.clear()
                items.addAll(found.sortedByDescending { it.time })
                (grid.adapter as BaseAdapter).notifyDataSetChanged()
                hint.text = when {
                    !ok -> "Can't read the folder. Choose it again."
                    items.isEmpty() -> "No statuses yet. View them in WhatsApp first."
                    else -> "Tap to save. Hold to preview."
                }
            }
        }
    }

    private fun save(s: Status) = io.execute {
        val video = s.mime.startsWith("video/")
        val folder = (if (video) "Movies" else "Pictures") + "/StatusSaver/"
        val store = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        var target: Uri? = null
        val message = try {
            val exists = contentResolver.query(store, arrayOf(MediaStore.MediaColumns._ID),
                "_display_name=? AND relative_path=?", arrayOf(s.name, folder), null)
                ?.use { it.count > 0 } == true
            if (exists) "Already saved" else {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, s.name)
                    put(MediaStore.MediaColumns.MIME_TYPE, s.mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val out = contentResolver.insert(store, values)!!
                target = out
                contentResolver.openInputStream(s.uri)!!.use { input ->
                    contentResolver.openOutputStream(out)!!.use { input.copyTo(it) }
                }
                contentResolver.update(out, ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                "Saved to gallery"
            }
        } catch (e: Exception) {
            target?.let { contentResolver.delete(it, null, null) }
            "Save failed. The status may have expired."
        }
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    private fun open(s: Status) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(s.uri, s.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }

    private inner class Thumbs : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(i: Int) = items[i]
        override fun getItemId(i: Int) = i.toLong()
        override fun getView(i: Int, old: View?, parent: ViewGroup): View {
            val side = resources.displayMetrics.widthPixels / 3
            val cell = FrameLayout(this@MainActivity)
            cell.layoutParams = AbsListView.LayoutParams(-1, side)
            val image = ImageView(this@MainActivity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            cell.addView(image, -1, -1)
            val s = items[i]
            if (s.mime.startsWith("video/")) {
                cell.addView(TextView(this@MainActivity).apply {
                    text = "▶"; textSize = 28f; setTextColor(-1); setShadowLayer(8f, 0f, 0f, -16777216)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }
            io.execute {
                runCatching { contentResolver.loadThumbnail(s.uri, Size(side, side), null) }
                    .onSuccess { runOnUiThread { image.setImageBitmap(it) } }
            }
            return cell
        }
    }
}
