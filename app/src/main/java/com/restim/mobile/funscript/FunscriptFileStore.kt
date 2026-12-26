package com.restim.mobile.funscript

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.IOException

/** SAF（Storage Access Framework）读写辅助。 */
object FunscriptFileStore {

    fun displayName(context: Context, uri: Uri): String {
        try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = cursor.getString(idx)
                        if (!name.isNullOrEmpty()) return name
                    }
                }
            }
        } catch (_: Exception) {
        }
        val last = uri.lastPathSegment
        if (!last.isNullOrEmpty()) {
            val name = last.substringAfterLast('/').substringAfterLast(':')
            if (name.isNotEmpty()) return name
        }
        return "funscript.funscript"
    }

    fun readText(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 在 SAF 目录树中创建并写入多个文件，返回成功写入的文件名列表。 */
    fun writeFilesToTree(
        context: Context,
        treeUri: Uri,
        files: List<Pair<String, String>>,
    ): List<String> {
        val resolver = context.contentResolver
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        val created = ArrayList<String>()
        for ((name, content) in files) {
            val docUri = DocumentsContract.createDocument(
                resolver, parentUri, "application/json", name
            ) ?: throw IOException("createDocument failed: $name")
            resolver.openOutputStream(docUri, "wt")?.use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
            } ?: throw IOException("openOutputStream failed: $name")
            created.add(name)
        }
        return created
    }
}
