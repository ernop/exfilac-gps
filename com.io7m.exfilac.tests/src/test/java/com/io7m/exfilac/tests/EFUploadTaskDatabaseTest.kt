/*
 * Copyright © 2026 Exfilac GPS contributors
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

package com.io7m.exfilac.tests

import com.io7m.exfilac.clock.api.EFClockServiceType
import com.io7m.exfilac.content_tree.api.EFContentDirectoryType
import com.io7m.exfilac.content_tree.api.EFContentFileType
import com.io7m.exfilac.content_tree.api.EFContentPath
import com.io7m.exfilac.content_tree.api.EFContentTreeFactoryType
import com.io7m.exfilac.content_tree.api.EFContentTreeNodeType
import com.io7m.exfilac.core.EFAccessKey
import com.io7m.exfilac.core.EFBucketAccessStyle
import com.io7m.exfilac.core.EFBucketConfiguration
import com.io7m.exfilac.core.EFBucketName
import com.io7m.exfilac.core.EFBucketReferenceName
import com.io7m.exfilac.core.EFDeviceSource
import com.io7m.exfilac.core.EFRegion
import com.io7m.exfilac.core.EFSecretKey
import com.io7m.exfilac.core.EFUploadConfiguration
import com.io7m.exfilac.core.EFUploadName
import com.io7m.exfilac.core.EFUploadPolicy
import com.io7m.exfilac.core.EFUploadReason
import com.io7m.exfilac.core.EFUploadReasonManual
import com.io7m.exfilac.core.EFUploadReasonManualVerify
import com.io7m.exfilac.core.EFUploadResult
import com.io7m.exfilac.core.EFUploadSchedule
import com.io7m.exfilac.core.EFUploadStatus
import com.io7m.exfilac.core.EFUploadStatusChanged
import com.io7m.exfilac.core.EFUploadStatusFailed
import com.io7m.exfilac.core.internal.EFUploadEventRecord
import com.io7m.exfilac.core.internal.EFUploadRecord
import com.io7m.exfilac.core.internal.database.EFDatabaseConfiguration
import com.io7m.exfilac.core.internal.database.EFDatabaseFactory
import com.io7m.exfilac.core.internal.database.EFDatabaseType
import com.io7m.exfilac.core.internal.database.EFQBucketPutType
import com.io7m.exfilac.core.internal.database.EFQUploadConfigurationPutType
import com.io7m.exfilac.core.internal.database.EFQUploadEventRecordListParameters
import com.io7m.exfilac.core.internal.database.EFQUploadEventRecordListType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordListParameters
import com.io7m.exfilac.core.internal.database.EFQUploadRecordListType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileListType
import com.io7m.exfilac.core.internal.uploads.EFUploadTask
import com.io7m.exfilac.s3_uploader.api.EFS3SessionConfiguration
import com.io7m.exfilac.s3_uploader.api.EFS3SessionType
import com.io7m.exfilac.s3_uploader.api.EFS3UploadRequest
import com.io7m.exfilac.s3_uploader.api.EFS3UploadType
import com.io7m.exfilac.s3_uploader.api.EFS3UploaderType
import com.io7m.jattribute.core.AttributeType
import com.io7m.jattribute.core.Attributes
import com.io7m.taskrecorder.core.TRStep
import com.io7m.taskrecorder.core.TRStepFailed
import com.io7m.taskrecorder.core.TRTask
import com.io7m.taskrecorder.core.TRTaskItemType
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import org.sqlite.SQLiteDataSource
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.Path
import java.time.OffsetDateTime
import java.util.Optional
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Upload tasks against the real database, with an uploader that does no network work.
 */

class EFUploadTaskDatabaseTest {

  private val logger =
    LoggerFactory.getLogger(EFUploadTaskDatabaseTest::class.java)

  private val bucket =
    EFBucketConfiguration(
      referenceName = EFBucketReferenceName("bucket"),
      name = EFBucketName("bucket"),
      region = EFRegion("us-east-1"),
      accessKey = EFAccessKey("aaaa"),
      secret = EFSecretKey("bbbb"),
      accessStyle = EFBucketAccessStyle.PATH_STYLE,
      endpoint = URI.create("http://localhost:9000")
    )

  private val folders =
    listOf("DCIM", "Pictures", "Documents", "Download", "Movies", "Music")

  private lateinit var databaseFile: Path
  private lateinit var database: EFDatabaseType
  private lateinit var status: AttributeType<EFUploadStatusChanged>
  private val outcomes = ConcurrentHashMap<String, Outcome>()
  private val trees = ConcurrentHashMap<URI, Directory>()

  enum class Outcome {
    ALREADY_UPLOADED,
    UPLOADED,
    FAILED
  }

  @BeforeEach
  fun setup(
    @TempDir directory: Path
  ) {
    this.databaseFile = directory.resolve("exfilac.db")
    this.database =
      EFDatabaseFactory()
        .open(
          EFDatabaseConfiguration(
            saxParsersOpt = Optional.empty(),
            filePath = this.databaseFile,
            concurrency = 1
          )
        ) {
        }

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(this.bucket)
      for (folder in this.folders) {
        t.query(EFQUploadConfigurationPutType::class.java).execute(this.uploadOf(folder))
        this.trees[this.sourceOf(folder)] = Directory(EFContentPath(this.sourceOf(folder), listOf(folder)))
      }
      t.commit()
    }

    this.status =
      Attributes.create { e -> this.logger.error("Uncaught exception: ", e) }
        .withValue(EFUploadStatusChanged())
  }

  @AfterEach
  fun tearDown() {
    this.database.close()
  }

  /**
   * Six uploads run at once while another connection keeps writing. No upload may fail on a
   * locked database.
   */

  @Test
  @Timeout(value = 300L, unit = TimeUnit.SECONDS)
  fun testUploadsSucceedWhileTheDatabaseIsBusy() {
    for (folder in this.folders) {
      for (index in 0 until 20) {
        this.addFile(folder, "IMG_$index.jpg", Outcome.ALREADY_UPLOADED)
      }
    }

    val stop = AtomicBoolean(false)
    val writer = Thread { this.writeContinuously(stop) }
    writer.start()

    val failures = mutableListOf<String>()
    val executor = Executors.newFixedThreadPool(this.folders.size)
    try {
      repeat(5) {
        val runs =
          this.folders.map { folder ->
            executor.submit<String?> {
              var failedStatus: EFUploadStatusFailed? = null
              try {
                this.taskOf(folder) { s -> failedStatus = s as? EFUploadStatusFailed ?: failedStatus }
                  .execute()
                null
              } catch (e: Throwable) {
                val step = failedStatus?.let { s -> failedSteps(s.result).firstOrNull()?.description() }
                "$folder at $step: ${e.message}"
              }
            }
          }
        for (run in runs) {
          run.get()?.let { failure -> failures.add(failure) }
        }
      }
    } finally {
      stop.set(true)
      writer.join()
      executor.shutdown()
    }

    assertEquals(listOf<String>(), failures)
    val records = this.records()
    assertEquals(30, records.size)
    for (record in records) {
      assertEquals(EFUploadResult.SUCCEEDED, record.result, record.toString())
      assertEquals(20L, record.filesSkipped, record.toString())
    }
  }

  /**
   * Files whose bucket copy already matches are counted, not listed one by one.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testFilesAlreadyUploadedLeaveOneEvent() {
    for (index in 0 until 200) {
      this.addFile("DCIM", "IMG_$index.jpg", Outcome.ALREADY_UPLOADED)
    }

    this.taskOf("DCIM").execute()

    val record = this.records().single()
    assertEquals(EFUploadResult.SUCCEEDED, record.result)
    assertEquals(200L, record.filesRequired)
    assertEquals(200L, record.filesSkipped)
    assertEquals(0L, record.filesUploaded)
    assertEquals(0L, record.filesFailed)
    assertEquals(
      listOf(
        "Upload started.",
        "200 files have already been uploaded and so were not uploaded again."
      ),
      this.events(record).map { e -> e.message }
    )
  }

  /**
   * A file that is uploaded, or fails, keeps every event about it.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testUploadedAndFailedFilesKeepTheirEvents() {
    this.addFile("Pictures", "new.jpg", Outcome.UPLOADED)
    this.addFile("Pictures", "broken.jpg", Outcome.FAILED)
    this.addFile("Pictures", "old.jpg", Outcome.ALREADY_UPLOADED)

    this.taskOf("Pictures").execute()

    val record = this.records().single()
    assertEquals(EFUploadResult.FAILED, record.result)
    assertEquals(3L, record.filesRequired)
    assertEquals(1L, record.filesSkipped)
    assertEquals(1L, record.filesUploaded)
    assertEquals(1L, record.filesFailed)

    val events = this.events(record)
    assertEquals("Upload started.", events.first().message)
    assertEquals(
      "1 file has already been uploaded and so was not uploaded again.",
      events.last().message
    )

    val byFile = events.groupBy { e -> e.file }
    assertEquals(
      listOf(
        "Remote file does not exist. Upload is required.",
        "Uploading file.",
        "File was successfully uploaded."
      ),
      byFile["Pictures/new.jpg"]!!.map { e -> e.message }
    )
    assertEquals(
      listOf("Uploading file.", "Connection reset"),
      byFile["Pictures/broken.jpg"]!!.map { e -> e.message }
    )
    assertTrue(byFile["Pictures/broken.jpg"]!!.last().failed)
    assertNull(byFile["Pictures/old.jpg"])
  }

  /**
   * Unchanged files indexed from an earlier run are skipped locally with zero S3 sessions,
   * zero S3 checks, and zero file reads.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testSecondRunSkipsUnchangedFilesWithoutS3OrDiskReads() {
    val f0 = this.addFile("DCIM", "a.jpg", Outcome.UPLOADED)
    val f1 = this.addFile("DCIM", "b.jpg", Outcome.ALREADY_UPLOADED)

    val uploader1 = RecordingUploader(this.outcomes, readDuringCheck = true)
    this.taskOf("DCIM", uploader = uploader1).execute()

    assertEquals(1, uploader1.sessionsOpened)
    assertEquals(1, uploader1.sessionsClosed)
    assertEquals(listOf("DCIM/a.jpg", "DCIM/b.jpg").toSet(), uploader1.uploadsCreated.toSet())
    assertEquals(1, f0.reads)
    assertEquals(1, f1.reads)

    val uploader2 = RecordingUploader(this.outcomes, readDuringCheck = true)
    this.taskOf("DCIM", uploader = uploader2).execute()

    assertEquals(0, uploader2.sessionsOpened)
    assertEquals(0, uploader2.sessionsClosed)
    assertEquals(listOf<String>(), uploader2.uploadsCreated)
    assertEquals(1, f0.reads)
    assertEquals(1, f1.reads)

    val latest = this.records().last()
    assertEquals(EFUploadResult.SUCCEEDED, latest.result)
    assertEquals(2L, latest.filesRequired)
    assertEquals(2L, latest.filesSkipped)
    assertEquals(0L, latest.filesUploaded)
    assertEquals(
      listOf(
        "Upload started.",
        "2 files have already been uploaded and so were not uploaded again."
      ),
      this.events(latest).map { e -> e.message }
    )
  }

  /**
   * Modifying a file's size or mtime invalidates only that file in the index.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testModifiedSizeOrTimestampRechecksOnlyChangedFile() {
    val f0 = this.addFile("DCIM", "unchanged.jpg", Outcome.UPLOADED)
    val f1 = this.addFile("DCIM", "resized.jpg", Outcome.UPLOADED)
    val f2 = this.addFile("DCIM", "touched.jpg", Outcome.UPLOADED)

    val uploader1 = RecordingUploader(this.outcomes, readDuringCheck = true)
    this.taskOf("DCIM", uploader = uploader1).execute()
    assertEquals(3, uploader1.uploadsCreated.size)

    f1.fileSize = 99L
    f2.modifiedAt = f2.modifiedAt.plusSeconds(10L)

    val uploader2 = RecordingUploader(this.outcomes, readDuringCheck = true)
    this.taskOf("DCIM", uploader = uploader2).execute()

    assertEquals(1, uploader2.sessionsOpened)
    assertEquals(1, uploader2.sessionsClosed)
    assertEquals(setOf("DCIM/resized.jpg", "DCIM/touched.jpg"), uploader2.uploadsCreated.toSet())
    assertEquals(1, f0.reads)
    assertEquals(2, f1.reads)
    assertEquals(2, f2.reads)
  }

  /**
   * Changing the bucket name/endpoint or upload source invalidates matching against older
   * indexed rows.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testBucketOrSourceChangeInvalidatesCacheMatch() {
    this.addFile("DCIM", "photo.jpg", Outcome.UPLOADED)

    val uploader1 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", uploader = uploader1).execute()
    assertEquals(listOf("DCIM/photo.jpg"), uploader1.uploadsCreated)

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(
        this.bucket.copy(
          name = EFBucketName("other-bucket"),
          endpoint = URI.create("https://other.example.com")
        )
      )
      t.commit()
    }

    val uploader2 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", uploader = uploader2).execute()
    assertEquals(listOf("DCIM/photo.jpg"), uploader2.uploadsCreated)

    val indexed =
      this.database.openTransaction().use { t ->
        t.query(EFQUploadedFileListType::class.java).execute(EFUploadName("DCIM"))
      }["DCIM/photo.jpg"]!!
    assertEquals("other-bucket", indexed.bucketName)
    assertEquals("https://other.example.com", indexed.bucketEndpoint)
  }

  /**
   * Manual verification ignores the local index, re-checks every file, and removes stale
   * index entries on failure.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testManualVerifyBypassesCacheAndPrunesFailedEntry() {
    this.addFile("DCIM", "ok.jpg", Outcome.UPLOADED)
    this.addFile("DCIM", "flaky.jpg", Outcome.UPLOADED)

    val uploader1 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", uploader = uploader1).execute()
    assertEquals(2, uploader1.uploadsCreated.size)

    this.outcomes["DCIM/ok.jpg"] = Outcome.ALREADY_UPLOADED
    this.outcomes["DCIM/flaky.jpg"] = Outcome.FAILED

    val uploader2 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", reason = EFUploadReasonManualVerify, uploader = uploader2).execute()
    assertEquals(setOf("DCIM/ok.jpg", "DCIM/flaky.jpg"), uploader2.uploadsCreated.toSet())

    val remaining =
      this.database.openTransaction().use { t ->
        t.query(EFQUploadedFileListType::class.java).execute(EFUploadName("DCIM"))
      }
    assertEquals(setOf("DCIM/ok.jpg"), remaining.keys)
  }

  /**
   * Deleting a file from the local folder prunes its row from uploaded_files, and a multi-file
   * run opens and closes exactly one session and closes every file upload.
   */

  @Test
  @Timeout(value = 60L, unit = TimeUnit.SECONDS)
  fun testDeletedLocalFilePrunedAndSingleSessionUsedAndClosed() {
    val keep = this.addFile("DCIM", "keep.jpg", Outcome.UPLOADED)
    val remove = this.addFile("DCIM", "gone.jpg", Outcome.UPLOADED)

    val uploader1 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", uploader = uploader1).execute()
    assertEquals(1, uploader1.sessionsOpened)
    assertEquals(1, uploader1.sessionsClosed)
    assertEquals(2, uploader1.uploadsCreated.size)
    assertEquals(2, uploader1.uploadsClosed.size)

    val dir = this.trees[this.sourceOf("DCIM")]!!
    dir.childrenField.remove(remove)

    val uploader2 = RecordingUploader(this.outcomes)
    this.taskOf("DCIM", uploader = uploader2).execute()
    assertEquals(0, uploader2.sessionsOpened)

    val indexed =
      this.database.openTransaction().use { t ->
        t.query(EFQUploadedFileListType::class.java).execute(EFUploadName("DCIM"))
      }
    assertEquals(setOf(keep.path.asS3Path()), indexed.keys)
  }

  /**
   * Another connection writing one short transaction after another, holding the write lock about
   * half of the time.
   */

  private fun writeContinuously(
    stop: AtomicBoolean
  ) {
    val source = SQLiteDataSource()
    source.url = "jdbc:sqlite:${this.databaseFile}"
    source.connection.use { c ->
      c.createStatement().use { st ->
        st.execute("CREATE TABLE IF NOT EXISTS other_writes (x INTEGER NOT NULL)")
      }
      while (!stop.get()) {
        c.createStatement().use { st ->
          st.execute("BEGIN IMMEDIATE")
          st.execute("INSERT INTO other_writes VALUES (1)")
          Thread.sleep(2L)
          st.execute("COMMIT")
        }
        Thread.sleep(2L)
      }
    }
  }

  private fun sourceOf(
    folder: String
  ): URI {
    return URI.create("content://example/$folder")
  }

  private fun uploadOf(
    folder: String
  ): EFUploadConfiguration {
    return EFUploadConfiguration(
      name = EFUploadName(folder),
      source = EFDeviceSource(this.sourceOf(folder)),
      bucket = this.bucket.referenceName,
      policy = EFUploadPolicy(
        schedule = EFUploadSchedule.EVERY_HOUR,
        triggers = setOf()
      )
    )
  }

  private fun addFile(
    folder: String,
    name: String,
    outcome: Outcome
  ): File {
    val directory = this.trees[this.sourceOf(folder)]!!
    val path = EFContentPath(this.sourceOf(folder), listOf(folder, name))
    val file = File(path, directory)
    directory.childrenField.add(file)
    this.outcomes[path.asS3Path()] = outcome
    return file
  }

  private fun failedSteps(
    item: TRTaskItemType
  ): List<TRStep> {
    return when (item) {
      is TRStep -> if (item.resolution() is TRStepFailed) listOf(item) else listOf()
      is TRTask<*> -> item.items().flatMap { i -> this.failedSteps(i) }
      else -> listOf()
    }
  }

  private fun taskOf(
    folder: String,
    reason: EFUploadReason = EFUploadReasonManual,
    uploader: EFS3UploaderType = ScriptedUploader(this.outcomes),
    onStatusChanged: (EFUploadStatus) -> Unit = { }
  ): EFUploadTask {
    return EFUploadTask(
      database = this.database,
      statusChangedSource = this.status,
      contentTrees = object : EFContentTreeFactoryType {
        override fun create(source: URI): EFContentTreeNodeType {
          return this@EFUploadTaskDatabaseTest.trees[source]!!
        }
      },
      s3Uploader = uploader,
      name = EFUploadName(folder),
      reason = reason,
      onStatusChanged = onStatusChanged,
      clock = EFClockMock
    )
  }

  private fun records(): List<EFUploadRecord> {
    return this.database.openTransaction().use { t ->
      t.query(EFQUploadRecordListType::class.java)
        .execute(
          EFQUploadRecordListParameters(
            newerThan = EFClockMock.now().minusYears(1L),
            limit = 1000,
            onlyIncludeForName = null
          )
        )
    }
  }

  private fun events(
    record: EFUploadRecord
  ): List<EFUploadEventRecord> {
    return this.database.openTransaction().use { t ->
      t.query(EFQUploadEventRecordListType::class.java)
        .execute(
          EFQUploadEventRecordListParameters(
            upload = record.id,
            timeStart = record.timeStart,
            limit = 100_000
          )
        )
    }
  }

  class Directory(
    override val path: EFContentPath
  ) : EFContentDirectoryType {
    val childrenField: MutableList<EFContentTreeNodeType> =
      mutableListOf()
    override val lastModified: OffsetDateTime
      get() = EFClockMock.now()
    override val parent: EFContentDirectoryType?
      get() = null
    override val children: List<EFContentTreeNodeType>
      get() = this.childrenField
  }

  class File(
    override val path: EFContentPath,
    override val parent: EFContentDirectoryType,
    var modifiedAt: OffsetDateTime = EFClockMock.now(),
    var fileSize: Long = 6L
  ) : EFContentFileType {
    var reads: Int = 0

    override val lastModified: OffsetDateTime
      get() = this.modifiedAt
    override val contentURI: URI
      get() = URI.create("content://example/${this.path.asS3Path()}")
    override val size: Long
      get() = this.fileSize

    override fun read(): InputStream {
      this.reads += 1
      return ByteArrayInputStream("Hello.".toByteArray())
    }
  }

  /**
   * Calls back as EFS3AMZUpload does for a file whose bucket copy matches, a new file, and a file
   * whose upload fails.
   */

  class ScriptedUploader(
    private val outcomes: Map<String, Outcome>
  ) : EFS3UploaderType {
    override fun create(
      upload: EFS3UploadRequest,
      clock: EFClockServiceType
    ): EFS3UploadType {
      return object : EFS3UploadType {
        override fun execute() {
          when (outcomes[upload.path]!!) {
            Outcome.ALREADY_UPLOADED -> {
              upload.onFileSkipped()
            }

            Outcome.UPLOADED -> {
              upload.onInformativeEvent("Remote file does not exist. Upload is required.")
              upload.onInformativeEvent("Uploading file.")
              upload.onFileSuccessfullyUploaded()
            }

            Outcome.FAILED -> {
              upload.onInformativeEvent("Uploading file.")
              val e = IOException("Connection reset")
              upload.onError(e)
              throw e
            }
          }
        }

        override fun close() {
        }
      }
    }

    override fun description(): String {
      return "Scripted S3 uploader."
    }

    override fun close() {
    }
  }

  class RecordingUploader(
    private val outcomes: Map<String, Outcome>,
    private val readDuringCheck: Boolean = false
  ) : EFS3UploaderType {
    var sessionsOpened: Int = 0
    var sessionsClosed: Int = 0
    val uploadsCreated = mutableListOf<String>()
    val uploadsClosed = mutableListOf<String>()

    override fun openSession(
      configuration: EFS3SessionConfiguration
    ): EFS3SessionType {
      this.sessionsOpened += 1
      return object : EFS3SessionType {
        override fun create(
          upload: EFS3UploadRequest,
          clock: EFClockServiceType
        ): EFS3UploadType {
          return this@RecordingUploader.create(upload, clock)
        }

        override fun close() {
          this@RecordingUploader.sessionsClosed += 1
        }
      }
    }

    override fun create(
      upload: EFS3UploadRequest,
      clock: EFClockServiceType
    ): EFS3UploadType {
      this.uploadsCreated.add(upload.path)
      return object : EFS3UploadType {
        override fun execute() {
          if (this@RecordingUploader.readDuringCheck) {
            upload.streams().use { s -> s.readAllBytes() }
          }
          when (outcomes[upload.path]!!) {
            Outcome.ALREADY_UPLOADED -> {
              upload.onFileVerified("sha256-${upload.path}")
              upload.onFileSkipped()
            }

            Outcome.UPLOADED -> {
              upload.onInformativeEvent("Remote file does not exist. Upload is required.")
              upload.onInformativeEvent("Uploading file.")
              upload.onFileVerified("sha256-${upload.path}")
              upload.onFileSuccessfullyUploaded()
            }

            Outcome.FAILED -> {
              upload.onInformativeEvent("Uploading file.")
              val e = IOException("Connection reset")
              upload.onError(e)
              throw e
            }
          }
        }

        override fun close() {
          this@RecordingUploader.uploadsClosed.add(upload.path)
        }
      }
    }

    override fun description(): String {
      return "Recording S3 uploader."
    }

    override fun close() {
    }
  }
}
