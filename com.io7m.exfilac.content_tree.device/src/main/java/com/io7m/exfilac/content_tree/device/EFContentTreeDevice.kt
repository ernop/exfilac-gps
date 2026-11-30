/*
 * Copyright © 2024 Mark Raynsford <code@io7m.com> https://www.io7m.com
 *
 * Permission to use, copy, modify, and/or distribute this software for any
 * purpose with or without fee is hereby granted, provided that the above
 * copyright notice and this permission notice appear in all copies.
 *
 * THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES
 * WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF
 * MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY
 * SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES
 * WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN
 * ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR
 * IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.
 */

package com.io7m.exfilac.content_tree.device

import android.Manifest
import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.io7m.exfilac.content_tree.api.EFContentDirectoryType
import com.io7m.exfilac.content_tree.api.EFContentFileType
import com.io7m.exfilac.content_tree.api.EFContentPath
import com.io7m.exfilac.content_tree.api.EFContentTreeFactoryType
import com.io7m.exfilac.content_tree.api.EFContentTreeNodeType
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset.UTC

class EFContentTreeDevice(
  private val context: Application,
  private val contentResolver: ContentResolver
) : EFContentTreeFactoryType {

  companion object {
    private val ROOT_PROJECTION =
      arrayOf(
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
      )

    private val CHILD_PROJECTION =
      arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED
      )
  }

  private sealed class Node(
    override val path: EFContentPath
  ) : EFContentTreeNodeType

  private inner class FileNode(
    path: EFContentPath,
    override val contentURI: URI,
    override val lastModified: OffsetDateTime,
    override val size: Long,
    private val mimeType: String?,
    private var parentReference: DirectoryNode?
  ) : Node(path), EFContentFileType {
    override val parent: EFContentDirectoryType?
      get() = this.parentReference

    override fun read(): InputStream {
      return this@EFContentTreeDevice.contentResolver.openInputStream(
        this@EFContentTreeDevice.originalUriOf(
          Uri.parse(this.contentURI.toString()),
          this.mimeType
        )
      ) ?: throw IOException("Failed to open input stream: ${this.contentURI}")
    }

    override fun toString(): String {
      return "[File ${this.contentURI}]"
    }
  }

  private class DirectoryNode(
    path: EFContentPath,
    private var parentReference: DirectoryNode?,
    override val lastModified: OffsetDateTime,
    val childrenList: MutableList<EFContentTreeNodeType>
  ) : Node(path), EFContentDirectoryType {
    override val parent: EFContentDirectoryType?
      get() = this.parentReference
    override val children: List<EFContentTreeNodeType>
      get() = this.childrenList.toList()

    override fun toString(): String {
      return "[Directory ${this.path.path}]"
    }
  }

  /*
   * A read through a document URI is opened by the document provider, so MediaProvider
   * zeroes the location fields of images (Exif) and MP4-family media files. The MediaStore
   * URI is opened as this application: MediaProvider returns the file as written while
   * ACCESS_MEDIA_LOCATION is granted, and otherwise the zeroed copy without an error, so the
   * read refuses to start without it. MediaStore.setRequireOriginal cannot make that check:
   * getMediaUri grants access to the URI without a query, MediaProvider matches the grant
   * against the URI including "?requireOriginal=1", and every open fails with "has no
   * access". MediaStore has no entry for trashed, pending and .thumbnails files; walkDirectory
   * skips them as hidden entries before they get here.
   */

  private fun originalUriOf(
    documentUri: Uri,
    knownMimeType: String?
  ): Uri {
    val mimeType =
      knownMimeType?.takeIf { it.isNotBlank() }
        ?: this.contentResolver.getType(documentUri)
        ?: throw IOException("No MIME type for $documentUri")

    if (listOf("image/", "video/", "audio/").none { prefix -> mimeType.startsWith(prefix) }) {
      return documentUri
    }
    val permission = this.context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)
    if (permission != PackageManager.PERMISSION_GRANTED) {
      throw IOException(
        "ACCESS_MEDIA_LOCATION is not granted; $documentUri would be read with its location removed"
      )
    }
    return try {
      MediaStore.getMediaUri(this.context, documentUri)
    } catch (e: IllegalArgumentException) {
      throw IOException("MediaStore has no entry for $documentUri", e)
    } ?: throw IOException("MediaStore returned no URI for $documentUri")
  }

  override fun create(
    source: URI
  ): EFContentTreeNodeType {
    return this.createActual(this.context as Context, source)
  }

  private fun createActual(
    @Suppress("UNUSED_PARAMETER") context: Context,
    source: URI
  ): EFContentTreeNodeType {
    val sourceURI =
      Uri.parse(source.toString())

    /*
     * We, again, try to obtain persistent permissions to read from the given source. The caller
     * should already have done this, but there don't appear to be any downsides to requesting
     * the permission again.
     */

    this.contentResolver.takePersistableUriPermission(
      sourceURI,
      Intent.FLAG_GRANT_READ_URI_PERMISSION
    )

    val treeDocId =
      try {
        DocumentsContract.getTreeDocumentId(sourceURI)
      } catch (e: IllegalArgumentException) {
        throw IOException("Could not open $source as a filesystem.", e)
      }

    val rootDocUri =
      DocumentsContract.buildDocumentUriUsingTree(sourceURI, treeDocId)

    var rootName: String? = null
    var rootLastModifiedMs = 0L
    this.contentResolver.query(rootDocUri, ROOT_PROJECTION, null, null, null)?.use { cursor ->
      if (cursor.moveToFirst()) {
        val nameIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
        val modIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        if (nameIndex >= 0) {
          rootName = cursor.getString(nameIndex)
        }
        if (modIndex >= 0 && !cursor.isNull(modIndex)) {
          rootLastModifiedMs = cursor.getLong(modIndex)
        }
      }
    } ?: throw IOException("Could not open $source as a filesystem.")

    val resolvedRootName =
      rootName?.takeIf { it.isNotEmpty() }
        ?: throw IOException("Could not open $source as a filesystem.")

    val rootNode =
      DirectoryNode(
        path = EFContentPath(source, listOf(resolvedRootName)),
        parentReference = null,
        lastModified = OffsetDateTime.ofInstant(Instant.ofEpochMilli(rootLastModifiedMs), UTC),
        childrenList = mutableListOf()
      )

    this.walkDirectory(
      source = source,
      treeUri = sourceURI,
      directoryDocId = treeDocId,
      directoryNode = rootNode
    )
    return rootNode
  }

  /*
   * Query each directory once via DocumentsContract to avoid per-file Binder IPC calls through
   * DocumentFile. Entries whose names start with "." are hidden (.thumbnails, .trashed-*,
   * .pending-*, .nomedia); they are skipped without listing their contents.
   */

  private fun walkDirectory(
    source: URI,
    treeUri: Uri,
    directoryDocId: String,
    directoryNode: DirectoryNode
  ) {
    val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, directoryDocId)
    this.contentResolver.query(childrenUri, CHILD_PROJECTION, null, null, null)?.use { cursor ->
      val colDocId = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
      val colName = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
      val colMime = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
      val colSize = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)
      val colLastMod = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)

      while (cursor.moveToNext()) {
        val docId = if (colDocId >= 0) cursor.getString(colDocId) else null
        val name = if (colName >= 0) cursor.getString(colName) else null
        if (docId.isNullOrEmpty() || name.isNullOrEmpty() || name.startsWith(".")) {
          continue
        }

        val mimeType = if (colMime >= 0) cursor.getString(colMime) else null
        val lastModMs =
          if (colLastMod >= 0 && !cursor.isNull(colLastMod)) {
            cursor.getLong(colLastMod)
          } else {
            0L
          }
        val lastModified = OffsetDateTime.ofInstant(Instant.ofEpochMilli(lastModMs), UTC)
        val childPath = EFContentPath(source, directoryNode.path.path.plus(name))

        if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
          val subDir =
            DirectoryNode(
              path = childPath,
              parentReference = directoryNode,
              lastModified = lastModified,
              childrenList = mutableListOf()
            )
          this.walkDirectory(
            source = source,
            treeUri = treeUri,
            directoryDocId = docId,
            directoryNode = subDir
          )
          directoryNode.childrenList.add(subDir)
        } else {
          val size =
            if (colSize >= 0 && !cursor.isNull(colSize)) {
              cursor.getLong(colSize)
            } else {
              0L
            }
          val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
          directoryNode.childrenList.add(
            FileNode(
              path = childPath,
              contentURI = URI.create(childUri.toString()),
              lastModified = lastModified,
              size = size,
              mimeType = mimeType,
              parentReference = directoryNode
            )
          )
        }
      }
    } ?: throw IOException("Could not list children of $directoryDocId in $source.")
  }
}
