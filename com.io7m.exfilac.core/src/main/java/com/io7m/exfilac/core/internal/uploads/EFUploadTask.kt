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

package com.io7m.exfilac.core.internal.uploads

import com.io7m.darco.api.DDatabaseUnit
import com.io7m.exfilac.clock.api.EFClockServiceType
import com.io7m.exfilac.content_tree.api.EFContentDirectoryType
import com.io7m.exfilac.content_tree.api.EFContentFileType
import com.io7m.exfilac.content_tree.api.EFContentPath
import com.io7m.exfilac.content_tree.api.EFContentTreeFactoryType
import com.io7m.exfilac.content_tree.api.EFContentTreeNodeType
import com.io7m.exfilac.core.EFBucketAccessStyle
import com.io7m.exfilac.core.EFBucketConfiguration
import com.io7m.exfilac.core.EFUploadConfiguration
import com.io7m.exfilac.core.EFUploadName
import com.io7m.exfilac.core.EFUploadReason
import com.io7m.exfilac.core.EFUploadReasonManual
import com.io7m.exfilac.core.EFUploadReasonManualVerify
import com.io7m.exfilac.core.EFUploadReasonTime
import com.io7m.exfilac.core.EFUploadReasonTrigger
import com.io7m.exfilac.core.EFUploadResult
import com.io7m.exfilac.core.EFUploadStatus
import com.io7m.exfilac.core.EFUploadStatusCancelled
import com.io7m.exfilac.core.EFUploadStatusCancelling
import com.io7m.exfilac.core.EFUploadStatusChanged
import com.io7m.exfilac.core.EFUploadStatusFailed
import com.io7m.exfilac.core.EFUploadStatusRunning
import com.io7m.exfilac.core.EFUploadStatusSucceeded
import com.io7m.exfilac.core.EFUploadTrigger
import com.io7m.exfilac.core.internal.EFUploadEventID
import com.io7m.exfilac.core.internal.EFUploadEventRecord
import com.io7m.exfilac.core.internal.EFUploadRecord
import com.io7m.exfilac.core.internal.EFUploadedFileRecord
import com.io7m.exfilac.core.internal.database.EFDatabaseBusy
import com.io7m.exfilac.core.internal.database.EFDatabaseTransactionType
import com.io7m.exfilac.core.internal.database.EFDatabaseType
import com.io7m.exfilac.core.internal.database.EFQBucketListType
import com.io7m.exfilac.core.internal.database.EFQUploadConfigurationListType
import com.io7m.exfilac.core.internal.database.EFQUploadEventRecordAddType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordCreateParameters
import com.io7m.exfilac.core.internal.database.EFQUploadRecordCreateType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordUpdateType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileDeletePathsParameters
import com.io7m.exfilac.core.internal.database.EFQUploadedFileDeletePathsType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileListType
import com.io7m.exfilac.core.internal.database.EFQUploadedFilePutBatchType
import com.io7m.exfilac.s3_uploader.api.EFS3SessionConfiguration
import com.io7m.exfilac.s3_uploader.api.EFS3SessionType
import com.io7m.exfilac.s3_uploader.api.EFS3TransferStatistics
import com.io7m.exfilac.s3_uploader.api.EFS3UploadRequest
import com.io7m.exfilac.s3_uploader.api.EFS3UploadType
import com.io7m.exfilac.s3_uploader.api.EFS3UploaderType
import com.io7m.jattribute.core.AttributeType
import com.io7m.taskrecorder.core.TRNoResult
import com.io7m.taskrecorder.core.TRTaskRecorder
import com.io7m.taskrecorder.core.TRTaskRecorderType
import org.slf4j.LoggerFactory
import java.io.PrintWriter
import java.io.StringWriter
import java.net.URI
import java.nio.file.Paths
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToLong

class EFUploadTask(
  val database: EFDatabaseType,
  val statusChangedSource: AttributeType<EFUploadStatusChanged>,
  val contentTrees: EFContentTreeFactoryType,
  val s3Uploader: EFS3UploaderType,
  val name: EFUploadName,
  val reason: EFUploadReason,
  val onStatusChanged: (EFUploadStatus) -> Unit,
  val clock: EFClockServiceType,
) {

  private val currentS3Upload = AtomicReference<EFS3UploadType?>(null)
  private val currentS3Session = AtomicReference<EFS3SessionType?>(null)
  private val bypassCache = this.reason == EFUploadReasonManualVerify
  private val uploadRecord: AtomicReference<EFUploadRecord> = AtomicReference()
  private var bucketConfiguration: EFBucketConfiguration? = null
  private var uploadConfiguration: EFUploadConfiguration? = null

  private val logger =
    LoggerFactory.getLogger(EFUploadTask::class.java)
  private val cancelled =
    AtomicBoolean(false)
  private val failed =
    AtomicBoolean(false)
  private val files =
    mutableListOf<EFContentFileType>()
  private var recordWrittenAt =
    System.nanoTime()

  private val taskRecorder: TRTaskRecorderType<TRNoResult> =
    TRTaskRecorder.create(this.logger, "Upload files.")

  fun execute() {
    try {
      this.createRecord()
      this.findConfiguration()
      this.listFiles()
      this.uploadFiles()
      this.finish()
    } catch (e: CancellationException) {
      this.setCancelled()
      throw e
    } catch (e: Throwable) {
      this.setFailed(e)
      throw e
    } finally {
      try {
        this.currentS3Upload.getAndSet(null)?.close()
      } catch (e: Throwable) {
        this.logger.debug("Failed to close upload: ", e)
      }
      try {
        this.currentS3Session.getAndSet(null)?.close()
      } catch (e: Throwable) {
        this.logger.debug("Failed to close S3 session: ", e)
      }
    }
  }

  private fun createRecord() {
    val step = this.taskRecorder.beginStep("Creating upload record…")

    try {
      this.checkCancelled()
      this.setRunningFromTask(0.0, null)

      this.doTransactionalUpdate { transaction ->
        this.uploadRecord.set(
          transaction.query(EFQUploadRecordCreateType::class.java)
            .execute(
              EFQUploadRecordCreateParameters(
                timeStart = this.clock.now(),
                uploadName = this.name,
                reason = this.reasonTextOf(this.reason)
              )
            )
        )
        transaction.commit()
      }

      val created = this.uploadRecord.get()
      this.logger.info(
        "[{}] Upload started (id={}, reason={})",
        this.name.value,
        created.id,
        created.reason
      )

      this.onUploadInformativeEvent(
        EFContentPath(URI.create("urn:unused"), listOf()),
        "Upload started."
      )
      step.setStepSucceeded("OK")
    } catch (e: Throwable) {
      step.setStepFailed(this.exceptionMessage(e), e)
      this.failed.set(true)
      throw e
    }
  }

  private fun reasonTextOf(
    reason: EFUploadReason
  ): String {
    return when (reason) {
      EFUploadReasonManual -> "Upload was triggered manually."
      EFUploadReasonManualVerify -> "Full bucket verification was triggered manually."
      EFUploadReasonTime -> "Upload was triggered due to the time-based schedule."
      is EFUploadReasonTrigger ->
        when (reason.trigger) {
          EFUploadTrigger.TRIGGER_WHEN_PHOTO_TAKEN -> {
            "Upload was triggered because a photo was taken."
          }

          EFUploadTrigger.TRIGGER_WHEN_NETWORK_AVAILABLE -> {
            "Upload was triggered because the network became available."
          }
        }
    }
  }

  private fun uploadFiles() {
    val step = this.taskRecorder.beginStep("Uploading files…")

    try {
      this.checkCancelled()
      this.setRunningFromTask(0.0, null)

      val uConfiguration = checkNotNull(this.uploadConfiguration)
      val bConfiguration = checkNotNull(this.bucketConfiguration)
      val bucketEndpoint = bConfiguration.endpoint.toString()
      val bucketName = bConfiguration.name.value
      val sourceUri = uConfiguration.source.value.toString()

      val cachedFiles = this.loadUploadedFiles()
      val currentPaths = this.files.map { f -> f.path.asS3Path() }.toHashSet()
      val stalePaths = cachedFiles.keys.filter { p -> !currentPaths.contains(p) }
      if (stalePaths.isNotEmpty()) {
        this.doTransactionalUpdate { transaction ->
          transaction.query(EFQUploadedFileDeletePathsType::class.java)
            .execute(EFQUploadedFileDeletePathsParameters(this.name, stalePaths))
          transaction.commit()
        }
      }

      var unchangedCount = 0
      val filesToProcess = mutableListOf<EFContentFileType>()
      for (file in this.files) {
        val s3Path = file.path.asS3Path()
        val localMtimeMs = file.lastModified.toInstant().toEpochMilli()
        val cached = cachedFiles[s3Path]
        val cacheHit =
          !this.bypassCache &&
            cached != null &&
            localMtimeMs > 0L &&
            cached.size == file.size &&
            cached.lastModifiedMillis == localMtimeMs &&
            cached.bucketEndpoint == bucketEndpoint &&
            cached.bucketName == bucketName &&
            cached.sourceUri == sourceUri

        if (cacheHit) {
          unchangedCount += 1
        } else {
          filesToProcess.add(file)
        }
      }

      this.logger.info(
        "[{}] Listed {} files ({} unchanged in index, {} to check)",
        this.name.value,
        this.files.size,
        unchangedCount,
        filesToProcess.size
      )

      if (unchangedCount > 0) {
        this.uploadRecord.getAndUpdate { r -> r.copy(filesSkipped = r.filesSkipped + unchangedCount.toLong()) }
        this.doTransactionalUpdate { transaction ->
          transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
          transaction.commit()
        }
      }

      if (filesToProcess.isNotEmpty()) {
        val sessionConfig =
          EFS3SessionConfiguration(
            accessKey = bConfiguration.accessKey.value,
            secretKey = bConfiguration.secret.value,
            region = bConfiguration.region.value,
            endpoint = bConfiguration.endpoint,
            bucket = bConfiguration.name.value,
            pathStyle = when (bConfiguration.accessStyle) {
              EFBucketAccessStyle.VIRTUALHOST_STYLE -> false
              EFBucketAccessStyle.PATH_STYLE -> true
            }
          )
        val session = this.s3Uploader.openSession(sessionConfig)
        this.currentS3Session.set(session)
        val pendingCacheUpserts = mutableListOf<EFUploadedFileRecord>()
        var lastCacheFlushAt = System.nanoTime()

        try {
          for ((index, file) in filesToProcess.withIndex()) {
            lastCacheFlushAt =
              this.uploadFile(
                fileIndex = unchangedCount + index,
                file = file,
                session = session,
                uConfiguration = uConfiguration,
                bConfiguration = bConfiguration,
                cachedFiles = cachedFiles,
                pendingCacheUpserts = pendingCacheUpserts,
                lastCacheFlushAt = lastCacheFlushAt
              )
          }
        } finally {
          try {
            this.flushCacheUpserts(pendingCacheUpserts)
          } catch (e: Throwable) {
            this.logger.warn("[{}] Failed to flush upload index batch: {}", this.name.value, e.message, e)
          }
          try {
            this.currentS3Session.getAndSet(null)?.close()
          } catch (e: Throwable) {
            this.logger.debug("Failed to close S3 session: ", e)
          }
        }
      }

      step.setStepSucceeded("OK")
    } catch (e: Throwable) {
      step.setStepFailed(this.exceptionMessage(e), e)
      this.failed.set(true)
      throw e
    }
  }

  private fun loadUploadedFiles(): Map<String, EFUploadedFileRecord> {
    var loaded: Map<String, EFUploadedFileRecord> = mapOf()
    this.doTransactionalUpdate { transaction ->
      loaded =
        transaction.query(EFQUploadedFileListType::class.java)
          .execute(this.name)
    }
    return loaded
  }

  private fun flushCacheUpserts(
    pendingCacheUpserts: MutableList<EFUploadedFileRecord>
  ) {
    if (pendingCacheUpserts.isEmpty()) {
      return
    }
    val batch = pendingCacheUpserts.toList()
    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadedFilePutBatchType::class.java)
        .execute(batch)
      transaction.commit()
    }
    pendingCacheUpserts.clear()
  }

  private fun uploadedRecordFor(
    s3Path: String,
    file: EFContentFileType,
    localMtimeMs: Long,
    sha256: String,
    uConfiguration: EFUploadConfiguration,
    bConfiguration: EFBucketConfiguration
  ): EFUploadedFileRecord {
    return EFUploadedFileRecord(
      uploadName = this.name,
      filePath = s3Path,
      bucketEndpoint = bConfiguration.endpoint.toString(),
      bucketName = bConfiguration.name.value,
      sourceUri = uConfiguration.source.value.toString(),
      size = file.size,
      lastModifiedMillis = localMtimeMs,
      sha256 = sha256,
      verifiedAtMillis = this.clock.now().toInstant().toEpochMilli()
    )
  }

  private fun uploadFile(
    fileIndex: Int,
    file: EFContentFileType,
    session: EFS3SessionType,
    uConfiguration: EFUploadConfiguration,
    bConfiguration: EFBucketConfiguration,
    cachedFiles: Map<String, EFUploadedFileRecord>,
    pendingCacheUpserts: MutableList<EFUploadedFileRecord>,
    lastCacheFlushAt: Long
  ): Long {
    val s3Path = file.path.asS3Path()
    val localMtimeMs = file.lastModified.toInstant().toEpochMilli()
    var flushTimestamp = lastCacheFlushAt
    var verifiedSha256: String? = null
    val step = this.taskRecorder.beginStep("Uploading $s3Path…")
    try {
      this.checkCancelled()
      this.setRunningFromTaskIndexed(fileIndex, this.files.size, 0.0)

      val uploadInfo =
        EFS3UploadRequest(
          accessKey = bConfiguration.accessKey.value,
          secretKey = bConfiguration.secret.value,
          region = bConfiguration.region.value,
          endpoint = bConfiguration.endpoint,
          bucket = bConfiguration.name.value,
          path = s3Path,
          contentType = "application/octet-stream",
          size = file.size,
          streams = { file.read() },
          pathStyle = when (bConfiguration.accessStyle) {
            EFBucketAccessStyle.VIRTUALHOST_STYLE -> false
            EFBucketAccessStyle.PATH_STYLE -> true
          },
          temporaryDirectory = Paths.get("/tmp"),
          onStatistics = { statistics ->
            this.onUploadStatisticsReceived(statistics, fileIndex)
          },
          onInformativeEvent = { message ->
            this.onUploadInformativeEvent(file.path, message)
          },
          onError = { exception ->
            if (!this.cancelled.get()) {
              this.onUploadError(
                path = file.path,
                exception = exception,
                removeStaleIndexEntry = cachedFiles.containsKey(s3Path)
              )
            }
          },
          onFileSkipped = {
            val sha = verifiedSha256
            if (sha != null && localMtimeMs > 0L) {
              pendingCacheUpserts.add(
                this.uploadedRecordFor(
                  s3Path = s3Path,
                  file = file,
                  localMtimeMs = localMtimeMs,
                  sha256 = sha,
                  uConfiguration = uConfiguration,
                  bConfiguration = bConfiguration
                )
              )
            }
            val now = System.nanoTime()
            if (pendingCacheUpserts.size >= 50 || now - flushTimestamp >= 5_000_000_000L) {
              this.flushCacheUpserts(pendingCacheUpserts)
              flushTimestamp = now
            }
            this.onUploadFileAlreadyUploaded(file.path)
          },
          onFileSuccessfullyUploaded = {
            val sha = verifiedSha256
            if (sha != null && localMtimeMs > 0L) {
              pendingCacheUpserts.add(
                this.uploadedRecordFor(
                  s3Path = s3Path,
                  file = file,
                  localMtimeMs = localMtimeMs,
                  sha256 = sha,
                  uConfiguration = uConfiguration,
                  bConfiguration = bConfiguration
                )
              )
            }
            this.onUploadFileSuccessfullyUploaded(file.path, pendingCacheUpserts)
            flushTimestamp = System.nanoTime()
          },
          onFileVerified = { sha256 ->
            verifiedSha256 = sha256
          }
        )

      val upload = session.create(uploadInfo, this.clock)
      this.currentS3Upload.set(upload)
      try {
        upload.execute()
      } finally {
        this.currentS3Upload.compareAndSet(upload, null)
        upload.close()
      }
      step.setStepSucceeded("OK")
    } catch (e: CancellationException) {
      step.setStepFailed(this.exceptionMessage(e), e)
      throw e
    } catch (e: Throwable) {
      step.setStepFailed(this.exceptionMessage(e), e)
      if (this.cancelled.get()) {
        throw CancellationException("Cancelled task")
      }
      this.failed.set(true)
    }
    return flushTimestamp
  }

  private fun onUploadFileSuccessfullyUploaded(
    path: EFContentPath,
    pendingCacheUpserts: MutableList<EFUploadedFileRecord>
  ) {
    this.logger.info("[{}] Uploaded {}", this.name.value, path.asS3Path())
    this.uploadRecord.getAndUpdate { r -> r.copy(filesUploaded = r.filesUploaded + 1L) }

    val e = EFUploadEventRecord(
      eventID = EFUploadEventID(ULong.MIN_VALUE),
      uploadID = this.uploadRecord.get().id,
      time = this.clock.now(),
      message = "File was successfully uploaded.",
      file = path.asS3Path(),
      exceptionTrace = null,
      failed = false
    )

    val cacheBatch = pendingCacheUpserts.toList()
    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
      transaction.query(EFQUploadEventRecordAddType::class.java).execute(e)
      if (cacheBatch.isNotEmpty()) {
        transaction.query(EFQUploadedFilePutBatchType::class.java).execute(cacheBatch)
      }
      transaction.commit()
    }
    pendingCacheUpserts.clear()
  }

  /*
   * Most files of a run are already in the bucket. They get no events of their own, only the
   * count in the upload record, written at most once a second, and one event when the upload
   * ends.
   */

  private fun onUploadFileAlreadyUploaded(
    path: EFContentPath
  ) {
    this.logger.debug(
      "{}: File has already been uploaded and so will not be uploaded again.",
      path.asS3Path()
    )
    this.uploadRecord.getAndUpdate { r -> r.copy(filesSkipped = r.filesSkipped + 1L) }

    val now = System.nanoTime()
    if (now - this.recordWrittenAt < 1_000_000_000L) {
      return
    }
    this.recordWrittenAt = now
    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
      transaction.commit()
    }
  }

  private fun onUploadError(
    path: EFContentPath,
    exception: Throwable,
    removeStaleIndexEntry: Boolean
  ) {
    val s3Path = path.asS3Path()
    this.logger.error(
      "[{}] Failed {}: {}",
      this.name.value,
      s3Path,
      exception.message ?: exception.javaClass.name,
      exception
    )
    this.uploadRecord.getAndUpdate { r -> r.copy(filesFailed = r.filesFailed + 1L) }

    val e = EFUploadEventRecord(
      eventID = EFUploadEventID(ULong.MIN_VALUE),
      uploadID = this.uploadRecord.get().id,
      time = this.clock.now(),
      message = exception.message ?: exception.javaClass.name,
      file = s3Path,
      exceptionTrace = this.exceptionTextOf(exception),
      failed = true
    )

    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
      transaction.query(EFQUploadEventRecordAddType::class.java).execute(e)
      if (removeStaleIndexEntry) {
        transaction.query(EFQUploadedFileDeletePathsType::class.java)
          .execute(EFQUploadedFileDeletePathsParameters(this.name, listOf(s3Path)))
      }
      transaction.commit()
    }
  }

  private fun exceptionTextOf(
    exception: Throwable
  ): String {
    val w = StringWriter()
    val p = PrintWriter(w)
    exception.printStackTrace(p)
    p.flush()
    return w.toString()
  }

  private fun onUploadInformativeEvent(
    path: EFContentPath,
    message: String
  ) {
    this.logger.debug("{}: {}", path.asS3Path(), message)

    val e = EFUploadEventRecord(
      eventID = EFUploadEventID(ULong.MIN_VALUE),
      uploadID = this.uploadRecord.get().id,
      time = this.clock.now(),
      message = message,
      file = path.asS3Path(),
      exceptionTrace = null,
      failed = false
    )

    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadEventRecordAddType::class.java).execute(e)
      transaction.commit()
    }
  }

  private fun onUploadStatisticsReceived(
    statistics: EFS3TransferStatistics,
    fileIndex: Int
  ) {
    val minor =
      statistics.octetsTransferred.toDouble() / statistics.octetsExpected.toDouble()

    this.setRunningFromTaskIndexed(
      fileIndex = fileIndex,
      size = this.files.size,
      progressMinor = minor
    )
  }

  /**
   * Collect the files that need to be uploaded. The list of files is shuffled such that, if
   * a single file repeatedly fails to upload, the failure doesn't prevent other files from being
   * uploaded.
   */

  private fun listFiles() {
    val step = this.taskRecorder.beginStep("Listing files…")
    try {
      this.checkCancelled()
      this.setRunningFromTask(0.0, null)

      val uConfiguration = this.uploadConfiguration
      checkNotNull(uConfiguration)
      val bConfiguration = this.bucketConfiguration
      checkNotNull(bConfiguration)

      this.listFilesTreeWalk(this.contentTrees.create(uConfiguration.source.value))
      this.files.shuffle()

      this.uploadRecord.getAndUpdate { r -> r.copy(filesRequired = this.files.size.toLong()) }
      this.doTransactionalUpdate { transaction ->
        transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
        transaction.commit()
      }

      step.setStepSucceeded("Collected ${this.files.size} files.")
    } catch (e: Throwable) {
      step.setStepFailed(this.exceptionMessage(e), e)
      this.failed.set(true)
      throw e
    }
  }

  private fun exceptionMessage(e: Throwable): String {
    return e.message ?: e.javaClass.name
  }

  private fun checkCancelled() {
    if (this.cancelled.get()) {
      throw CancellationException("Cancelled task")
    }
  }

  private fun listFilesTreeWalk(
    node: EFContentTreeNodeType
  ) {
    this.checkCancelled()

    return when (node) {
      is EFContentFileType -> {
        this.files.add(node)
        Unit
      }

      is EFContentDirectoryType -> {
        for (e in node.children) {
          this.listFilesTreeWalk(e)
        }
      }

      else -> {
        throw IllegalStateException("Unrecognized node type: ${node.javaClass}")
      }
    }
  }

  private fun findConfiguration() {
    val step = this.taskRecorder.beginStep("Loading configurations…")
    try {
      this.checkCancelled()
      this.setRunningFromTask(0.0, null)

      /*
       * The configurations are read in a transaction of their own. When a transaction that has
       * read tries to write while another connection is writing, SQLite fails it at once with
       * SQLITE_BUSY instead of waiting.
       */

      this.doTransactionalUpdate { transaction ->
        this.checkCancelled()

        val uConfiguration =
          transaction.query(EFQUploadConfigurationListType::class.java)
            .execute(DDatabaseUnit.UNIT)
            .find { c -> c.name == this.name }

        this.uploadConfiguration = uConfiguration
        if (uConfiguration == null) {
          throw IllegalStateException("No such upload configuration.")
        }

        this.checkCancelled()

        val bConfiguration =
          transaction.query(EFQBucketListType::class.java)
            .execute(DDatabaseUnit.UNIT)
            .find { c -> c.referenceName == uConfiguration.bucket }

        this.bucketConfiguration = bConfiguration
        if (bConfiguration == null) {
          throw IllegalStateException("No such bucket configuration.")
        }
      }

      val bucket = checkNotNull(this.bucketConfiguration).referenceName
      this.uploadRecord.getAndUpdate { r -> r.copy(bucket = bucket) }
      this.doTransactionalUpdate { transaction ->
        transaction.query(EFQUploadRecordUpdateType::class.java).execute(this.uploadRecord.get())
        transaction.commit()
      }

      step.setStepSucceeded("OK")
    } catch (e: Throwable) {
      step.setStepFailed(this.exceptionMessage(e), e)
      this.failed.set(true)
      throw e
    }
  }

  private fun setRunningFromTaskIndexed(
    fileIndex: Int,
    size: Int,
    progressMinor: Double
  ) {
    this.setRunningFromTask(
      progressMajor = fileIndex.toDouble() / size.toDouble(),
      progressMinor = progressMinor
    )
  }

  private fun setRunningFromTask(
    progressMajor: Double,
    progressMinor: Double?
  ) {
    this.onStatusChanged(
      EFUploadStatusRunning(
        name = this.name,
        id = this.uploadRecord.get()?.id,
        description = this.taskRecorder.stepCurrent().toStep().description,
        progressMajor = progressMajor,
        progressMinor = progressMinor
      )
    )
    this.statusChangedSource.set(EFUploadStatusChanged())
  }

  private fun finish() {
    if (this.failed.get()) {
      this.writeLastRecord(EFUploadResult.FAILED)
      val rec = this.uploadRecord.get()
      this.logger.warn(
        "[{}] Upload finished with failures (id={}, required={}, uploaded={}, skipped={}, failed={})",
        this.name.value,
        rec?.id,
        rec?.filesRequired,
        rec?.filesUploaded,
        rec?.filesSkipped,
        rec?.filesFailed
      )

      this.taskRecorder.setTaskFailed("One or more steps failed.")
      this.onStatusChanged(
        EFUploadStatusFailed(
          name = this.name,
          id = rec?.id,
          result = this.taskRecorder.toTask(),
          failedAt = this.clock.now()
        )
      )
      this.statusChangedSource.set(EFUploadStatusChanged())
      return
    }

    this.writeLastRecord(EFUploadResult.SUCCEEDED)
    val rec = this.uploadRecord.get()
    this.logger.info(
      "[{}] Upload succeeded (id={}, required={}, uploaded={}, skipped={}, failed={})",
      this.name.value,
      rec?.id,
      rec?.filesRequired,
      rec?.filesUploaded,
      rec?.filesSkipped,
      rec?.filesFailed
    )

    this.taskRecorder.setTaskSucceeded("OK", TRNoResult.NO_RESULT)
    this.onStatusChanged(
      EFUploadStatusSucceeded(
        name = this.name,
        id = rec?.id,
        completedAt = this.clock.now()
      )
    )
    this.statusChangedSource.set(EFUploadStatusChanged())
  }

  private fun setCancelled() {
    this.taskRecorder.setTaskSucceeded("Cancelled", TRNoResult.NO_RESULT)
    this.writeLastRecordAfterStopping(EFUploadResult.CANCELLED)
    val rec = this.uploadRecord.get()
    this.logger.info(
      "[{}] Upload cancelled (id={}, required={}, uploaded={}, skipped={}, failed={})",
      this.name.value,
      rec?.id,
      rec?.filesRequired,
      rec?.filesUploaded,
      rec?.filesSkipped,
      rec?.filesFailed
    )

    this.onStatusChanged(
      EFUploadStatusCancelled(
        name = this.name,
        id = rec?.id,
        cancelledAt = this.clock.now()
      )
    )
    this.statusChangedSource.set(EFUploadStatusChanged())
  }

  private fun setFailed(e: Throwable) {
    this.taskRecorder.setTaskFailed(this.exceptionMessage(e), Optional.of(e))
    this.writeLastRecordAfterStopping(EFUploadResult.FAILED)
    val rec = this.uploadRecord.get()
    this.logger.error(
      "[{}] Upload failed (id={}): {}",
      this.name.value,
      rec?.id,
      this.exceptionMessage(e),
      e
    )

    this.onStatusChanged(
      EFUploadStatusFailed(
        name = this.name,
        id = rec?.id,
        result = this.taskRecorder.toTask(),
        failedAt = this.clock.now()
      )
    )
    this.statusChangedSource.set(EFUploadStatusChanged())
  }

  fun cancel() {
    this.cancelled.set(true)

    try {
      this.currentS3Upload.getAndSet(null)?.close()
    } catch (e: Throwable) {
      this.logger.debug("Failed to close upload: ", e)
    }
    try {
      this.currentS3Session.getAndSet(null)?.close()
    } catch (e: Throwable) {
      this.logger.debug("Failed to close S3 session: ", e)
    }

    this.onStatusChanged(EFUploadStatusCancelling(this.name, id = this.uploadRecord.get()?.id))
    this.statusChangedSource.set(EFUploadStatusChanged())
  }

  /*
   * The last write of the record also adds the one event that counts the files that were
   * already uploaded.
   */

  private fun writeLastRecord(
    result: EFUploadResult
  ) {
    val current = this.uploadRecord.get() ?: return
    val record = current.copy(result = result, timeEnd = this.clock.now())
    this.uploadRecord.set(record)

    val skipped = record.filesSkipped
    this.doTransactionalUpdate { transaction ->
      transaction.query(EFQUploadRecordUpdateType::class.java).execute(record)
      if (skipped > 0L) {
        transaction.query(EFQUploadEventRecordAddType::class.java).execute(
          EFUploadEventRecord(
            eventID = EFUploadEventID(ULong.MIN_VALUE),
            uploadID = record.id,
            time = this.clock.now(),
            message = if (skipped == 1L) {
              "1 file has already been uploaded and so was not uploaded again."
            } else {
              "$skipped files have already been uploaded and so were not uploaded again."
            },
            file = "",
            exceptionTrace = null,
            failed = false
          )
        )
      }
      transaction.commit()
    }
  }

  /*
   * A database that cannot be written must not keep a cancelled or failed upload from
   * reporting its status.
   */

  private fun writeLastRecordAfterStopping(
    result: EFUploadResult
  ) {
    try {
      this.writeLastRecord(result)
    } catch (e: Throwable) {
      this.logger.error("Failed to record the end of the upload: ", e)
    }
  }

  private fun doTransactionalUpdate(
    f: (EFDatabaseTransactionType) -> Unit
  ) {
    for (attempt in 1..10) {
      try {
        this.database.openTransaction().use(f)
        return
      } catch (e: Exception) {
        if (!EFDatabaseBusy.isBusy(e) || attempt == 10) {
          throw e
        }
        this.logger.debug("doTransactionalUpdate: attempt {} found the database busy: ", attempt, e)
        Thread.sleep((Math.random() * 1_000L).roundToLong())
      }
    }
  }
}
