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

package com.io7m.exfilac.main

import android.app.Service
import android.content.ContentResolver
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import com.io7m.exfilac.core.EFMediaPathMatcher
import com.io7m.exfilac.core.EFUploadReasonTrigger
import com.io7m.exfilac.core.EFUploadTrigger
import org.slf4j.LoggerFactory
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class EFPhotoService : Service() {

  private val logger =
    LoggerFactory.getLogger(EFPhotoService::class.java)

  companion object {
    private val isRunning =
      AtomicBoolean(false)

    private val observerExecutor =
      Executors.newSingleThreadExecutor { r ->
        val thread = Thread(r)
        thread.isDaemon = true
        thread.name = "com.io7m.exfilac.main.photo_observer[${thread.id}]"
        thread.priority = Thread.MIN_PRIORITY
        thread
      }

    fun isRunning(): Boolean {
      return this.isRunning.get()
    }
  }

  private val mediaObserver =
    MediaObserver(Handler(Looper.getMainLooper()))

  override fun onStartCommand(
    intent: Intent?,
    flags: Int,
    startId: Int
  ): Int {
    if (isRunning.compareAndSet(false, true)) {
      this.logger.debug("Starting photo service…")

      val sourceURIs = listOf(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
      )

      val ok =
        sourceURIs.all { uri ->
          try {
            this.contentResolver.registerContentObserver(uri, true, this.mediaObserver)
            true
          } catch (e: Throwable) {
            this.logger.debug("Failed to register observer for {}: ", uri, e)
            false
          }
        }

      if (!ok) {
        try {
          this.contentResolver.unregisterContentObserver(this.mediaObserver)
        } catch (e: Throwable) {
          this.logger.debug("Failed to deregister observer: ", e)
        } finally {
          isRunning.set(false)
        }
      }
    } else {
      this.logger.debug("Ignoring redundant request to start photo service.")
    }

    return super.onStartCommand(intent, flags, startId)
  }

  override fun onDestroy() {
    if (isRunning.compareAndSet(true, false)) {
      try {
        this.contentResolver.unregisterContentObserver(this.mediaObserver)
      } catch (e: Throwable) {
        this.logger.debug("Failed to deregister observer: ", e)
      }
    }
    super.onDestroy()
  }

  override fun onBind(intent: Intent?): IBinder? {
    return null
  }

  private sealed interface UriInspection {
    data object Unscoped : UriInspection
    data object Ignore : UriInspection
    data class Matched(val relativePath: String) : UriInspection
  }

  private fun isConcreteItemUri(
    uri: Uri
  ): Boolean {
    val last = uri.lastPathSegment ?: return false
    return last.isNotEmpty() && last.all { c -> c.isDigit() }
  }

  private fun inspectUri(
    uri: Uri
  ): UriInspection {
    if (!this.isConcreteItemUri(uri)) {
      return UriInspection.Unscoped
    }

    val projection =
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        arrayOf(
          MediaStore.MediaColumns.RELATIVE_PATH,
          MediaStore.MediaColumns.DISPLAY_NAME,
          MediaStore.MediaColumns.IS_PENDING,
          MediaStore.MediaColumns.IS_TRASHED
        )
      } else {
        arrayOf(
          MediaStore.MediaColumns.RELATIVE_PATH,
          MediaStore.MediaColumns.DISPLAY_NAME,
          MediaStore.MediaColumns.IS_PENDING
        )
      }

    try {
      this.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) {
          return UriInspection.Ignore
        }
        val colPending = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
        if (colPending >= 0 && !cursor.isNull(colPending) && cursor.getInt(colPending) != 0) {
          return UriInspection.Ignore
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
          val colTrashed = cursor.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED)
          if (colTrashed >= 0 && !cursor.isNull(colTrashed) && cursor.getInt(colTrashed) != 0) {
            return UriInspection.Ignore
          }
        }
        val colName = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
        val displayName = if (colName >= 0) cursor.getString(colName) else null
        if (displayName != null && displayName.startsWith(".")) {
          return UriInspection.Ignore
        }
        val colRel = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
        if (colRel < 0) {
          return UriInspection.Unscoped
        }
        val relPath = cursor.getString(colRel)?.trim('/') ?: ""
        val combined =
          when {
            relPath.isNotEmpty() && !displayName.isNullOrEmpty() -> "$relPath/$displayName"
            relPath.isNotEmpty() -> relPath
            !displayName.isNullOrEmpty() -> displayName
            else -> ""
          }
        return UriInspection.Matched(combined)
      }
      return UriInspection.Ignore
    } catch (e: Throwable) {
      this.logger.debug("Failed to inspect changed media URI {}: ", uri, e)
      return UriInspection.Ignore
    }
  }

  private fun handleMediaChange(
    uris: List<Uri>,
    flags: Int
  ) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && flags != 0) {
      val deleteOnly =
        (flags and ContentResolver.NOTIFY_DELETE) != 0 &&
          (flags and (ContentResolver.NOTIFY_INSERT or ContentResolver.NOTIFY_UPDATE)) == 0
      if (deleteOnly) {
        return
      }
    }

    val reason = EFUploadReasonTrigger(EFUploadTrigger.TRIGGER_WHEN_PHOTO_TAKEN)
    if (uris.isEmpty()) {
      EFApplication.application.exfilac.uploadStartAllAsNecessary(reason)
      return
    }

    val matchedPaths = mutableListOf<String>()
    var sawUnscoped = false
    for (uri in uris) {
      when (val result = this.inspectUri(uri)) {
        UriInspection.Unscoped -> {
          sawUnscoped = true
          break
        }

        UriInspection.Ignore -> Unit

        is UriInspection.Matched -> {
          matchedPaths.add(result.relativePath)
        }
      }
    }

    if (sawUnscoped) {
      EFApplication.application.exfilac.uploadStartAllAsNecessary(reason)
      return
    }

    if (matchedPaths.isEmpty()) {
      return
    }

    EFApplication.application.exfilac.uploadStartMatchingAsNecessary(reason) { upload ->
      matchedPaths.any { relPath ->
        EFMediaPathMatcher.matchesTreeUri(upload.source.value, relPath)
      }
    }
  }

  private inner class MediaObserver(
    handler: Handler
  ) : ContentObserver(handler) {
    override fun onChange(
      selfChange: Boolean
    ) {
      observerExecutor.execute {
        this@EFPhotoService.handleMediaChange(listOf(), 0)
      }
    }

    override fun onChange(
      selfChange: Boolean,
      uris: MutableCollection<Uri>,
      flags: Int
    ) {
      val snapshot = uris.toList()
      observerExecutor.execute {
        this@EFPhotoService.handleMediaChange(snapshot, flags)
      }
    }

    override fun onChange(
      selfChange: Boolean,
      uri: Uri?,
      flags: Int
    ) {
      val snapshot = listOfNotNull(uri)
      observerExecutor.execute {
        this@EFPhotoService.handleMediaChange(snapshot, flags)
      }
    }

    override fun onChange(
      selfChange: Boolean,
      uri: Uri?
    ) {
      this.onChange(selfChange, uri, 0)
    }
  }
}
