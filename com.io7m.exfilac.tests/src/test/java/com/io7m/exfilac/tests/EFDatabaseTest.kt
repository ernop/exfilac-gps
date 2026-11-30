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

package com.io7m.exfilac.tests

import com.io7m.darco.api.DDatabaseUnit
import com.io7m.exfilac.core.EFAccessKey
import com.io7m.exfilac.core.EFBucketAccessStyle
import com.io7m.exfilac.core.EFBucketConfiguration
import com.io7m.exfilac.core.EFBucketName
import com.io7m.exfilac.core.EFBucketReferenceName
import com.io7m.exfilac.core.EFDeviceSource
import com.io7m.exfilac.core.EFRegion
import com.io7m.exfilac.core.EFSecretKey
import com.io7m.exfilac.core.EFSettings
import com.io7m.exfilac.core.EFSettingsNetworking
import com.io7m.exfilac.core.EFUploadConfiguration
import com.io7m.exfilac.core.EFUploadName
import com.io7m.exfilac.core.EFUploadPolicy
import com.io7m.exfilac.core.EFUploadResult
import com.io7m.exfilac.core.EFUploadSchedule
import com.io7m.exfilac.core.EFUploadTrigger
import com.io7m.exfilac.core.internal.EFUploadEventID
import com.io7m.exfilac.core.internal.EFUploadEventRecord
import com.io7m.exfilac.core.internal.EFUploadRecord
import com.io7m.exfilac.core.internal.EFUploadedFileRecord
import com.io7m.exfilac.core.internal.database.EFDatabaseConfiguration
import com.io7m.exfilac.core.internal.database.EFDatabaseFactory
import com.io7m.exfilac.core.internal.database.EFDatabaseType
import com.io7m.exfilac.core.internal.database.EFQBucketDeleteType
import com.io7m.exfilac.core.internal.database.EFQBucketListType
import com.io7m.exfilac.core.internal.database.EFQBucketPutType
import com.io7m.exfilac.core.internal.database.EFQSettingsGetType
import com.io7m.exfilac.core.internal.database.EFQSettingsPutType
import com.io7m.exfilac.core.internal.database.EFQUploadConfigurationDeleteType
import com.io7m.exfilac.core.internal.database.EFQUploadConfigurationListType
import com.io7m.exfilac.core.internal.database.EFQUploadConfigurationPutType
import com.io7m.exfilac.core.internal.database.EFQUploadEventRecordAddType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordCreateParameters
import com.io7m.exfilac.core.internal.database.EFQUploadRecordCreateType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordDeleteByAgeType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordGetType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordListParameters
import com.io7m.exfilac.core.internal.database.EFQUploadRecordListType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordMostRecentType
import com.io7m.exfilac.core.internal.database.EFQUploadRecordUpdateType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileClearType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileDeletePathsParameters
import com.io7m.exfilac.core.internal.database.EFQUploadedFileDeletePathsType
import com.io7m.exfilac.core.internal.database.EFQUploadedFileListType
import com.io7m.exfilac.core.internal.database.EFQUploadedFilePutBatchType
import com.io7m.exfilac.core.internal.database.EFUploadPolicies
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.sqlite.SQLiteDataSource
import java.net.URI
import java.nio.file.Path
import java.time.OffsetDateTime
import java.util.Optional
import java.util.concurrent.TimeUnit

class EFDatabaseTest {

  private lateinit var database: EFDatabaseType
  private lateinit var databaseFile: Path
  private lateinit var directory: Path

  @BeforeEach
  fun testSetup(
    @TempDir directory: Path
  ) {
    this.directory = directory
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
  }

  @AfterEach
  fun tearDown() {
    this.database.close()
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testOpen() {

  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testCreateBucket() {
    val c0 =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket"),
        name = EFBucketName("bucket"),
        region = EFRegion("us-east-1"),
        accessKey = EFAccessKey("aaaa"),
        secret = EFSecretKey("bbbb"),
        accessStyle = EFBucketAccessStyle.PATH_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )

    val c0r =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket"),
        name = EFBucketName("bucket2"),
        region = EFRegion("us-east-2"),
        accessKey = EFAccessKey("bbbb"),
        secret = EFSecretKey("cccc"),
        accessStyle = EFBucketAccessStyle.VIRTUALHOST_STYLE,
        endpoint = URI.create("https://s4.example.com")
      )

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(c0)
      t.commit()
      assertEquals(
        listOf(c0),
        t.query(EFQBucketListType::class.java).execute(DDatabaseUnit.UNIT)
      )

      t.query(EFQBucketPutType::class.java).execute(c0r)
      t.commit()
      assertEquals(
        listOf(c0r),
        t.query(EFQBucketListType::class.java).execute(DDatabaseUnit.UNIT)
      )

      t.query(EFQBucketDeleteType::class.java).execute(setOf(c0.referenceName))
      t.commit()
      assertEquals(
        listOf<EFBucketConfiguration>(),
        t.query(EFQBucketListType::class.java).execute(DDatabaseUnit.UNIT)
      )
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testCreateUploadConfiguration() {
    val c0 =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket"),
        name = EFBucketName("bucket"),
        region = EFRegion("us-east-1"),
        accessKey = EFAccessKey("aaaa"),
        secret = EFSecretKey("bbbb"),
        accessStyle = EFBucketAccessStyle.PATH_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )
    val u0 =
      EFUploadConfiguration(
        name = EFUploadName("upload"),
        source = EFDeviceSource(URI.create("content://xyz")),
        bucket = c0.referenceName,
        policy = EFUploadPolicy(
          schedule = EFUploadSchedule.EVERY_HOUR,
          triggers = setOf(EFUploadTrigger.TRIGGER_WHEN_NETWORK_AVAILABLE)
        )
      )
    val u0r =
      EFUploadConfiguration(
        name = EFUploadName("upload"),
        source = EFDeviceSource(URI.create("content://xyza")),
        bucket = c0.referenceName,
        policy = EFUploadPolicy(
          schedule = EFUploadSchedule.EVERY_FIVE_MINUTES,
          triggers = setOf(EFUploadTrigger.TRIGGER_WHEN_PHOTO_TAKEN)
        )
      )

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(c0)
      t.query(EFQUploadConfigurationPutType::class.java).execute(u0)
      t.commit()

      assertEquals(
        listOf(u0),
        t.query(EFQUploadConfigurationListType::class.java)
          .execute(DDatabaseUnit.UNIT)
      )

      t.query(EFQUploadConfigurationPutType::class.java).execute(u0r)
      t.commit()

      assertEquals(
        listOf(u0r),
        t.query(EFQUploadConfigurationListType::class.java)
          .execute(DDatabaseUnit.UNIT)
      )

      t.query(EFQUploadConfigurationDeleteType::class.java).execute(setOf(u0.name))
      t.commit()
      assertEquals(
        listOf<EFUploadConfiguration>(),
        t.query(EFQUploadConfigurationListType::class.java)
          .execute(DDatabaseUnit.UNIT)
      )
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testCreateUploadRecord() {
    val c0 =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket"),
        name = EFBucketName("bucket"),
        region = EFRegion("us-east-1"),
        accessKey = EFAccessKey("aaaa"),
        secret = EFSecretKey("bbbb"),
        accessStyle = EFBucketAccessStyle.PATH_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )
    val u0 =
      EFUploadConfiguration(
        name = EFUploadName("upload"),
        source = EFDeviceSource(URI.create("content://xyz")),
        bucket = c0.referenceName,
        policy = EFUploadPolicy(
          schedule = EFUploadSchedule.EVERY_HOUR,
          triggers = setOf(EFUploadTrigger.TRIGGER_WHEN_NETWORK_AVAILABLE)
        )
      )

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(c0)
      t.query(EFQUploadConfigurationPutType::class.java).execute(u0)
      t.commit()

      val ui =
        t.query(EFQUploadRecordCreateType::class.java)
          .execute(
            EFQUploadRecordCreateParameters(
              OffsetDateTime.parse("2010-01-01T00:00:00+00:00"),
              u0.name,
              "Manually triggered."
            )
          )
      t.commit()

      assertEquals(OffsetDateTime.parse("2010-01-01T00:00:00+00:00"), ui.timeStart)
      assertEquals(null, ui.timeEnd)
      assertEquals(0L, ui.filesUploaded)
      assertEquals(0L, ui.filesFailed)
      assertEquals(0L, ui.filesSkipped)
      assertEquals(0L, ui.filesRequired)
      assertEquals("Manually triggered.", ui.reason)
      assertEquals(null, ui.result)

      t.query(EFQUploadEventRecordAddType::class.java)
        .execute(
          EFUploadEventRecord(
            eventID = EFUploadEventID(ULong.MIN_VALUE),
            uploadID = ui.id,
            time = OffsetDateTime.parse("2010-01-01T00:00:01+00:00"),
            message = "Message 1",
            file = "file1.txt",
            exceptionTrace = null,
            failed = false
          )
        )

      t.query(EFQUploadEventRecordAddType::class.java)
        .execute(
          EFUploadEventRecord(
            eventID = EFUploadEventID(ULong.MIN_VALUE),
            uploadID = ui.id,
            time = OffsetDateTime.parse("2010-01-01T00:00:02+00:00"),
            message = "Message 2",
            file = "file1.txt",
            exceptionTrace = null,
            failed = false
          )
        )

      t.query(EFQUploadEventRecordAddType::class.java)
        .execute(
          EFUploadEventRecord(
            eventID = EFUploadEventID(ULong.MIN_VALUE),
            uploadID = ui.id,
            time = OffsetDateTime.parse("2010-01-01T00:00:03+00:00"),
            message = "Message 3",
            file = "file1.txt",
            exceptionTrace = null,
            failed = false
          )
        )

      val ui1 = ui.copy(
        timeEnd = OffsetDateTime.parse("2010-01-01T00:00:05+00:00"),
        bucket = u0.bucket,
        filesUploaded = 100,
        filesRequired = 102,
        filesFailed = 1,
        filesSkipped = 1,
        result = EFUploadResult.FAILED
      )

      t.query(EFQUploadRecordUpdateType::class.java).execute(ui1)
      t.commit()

      assertEquals(
        listOf(ui1),
        t.query(EFQUploadRecordListType::class.java)
          .execute(
            EFQUploadRecordListParameters(
              newerThan = OffsetDateTime.parse("2010-01-01T00:00:00+00:00").minusDays(1),
              limit = 1000,
              onlyIncludeForName = null
            )
          )
      )
      assertEquals(
        listOf(ui1),
        t.query(EFQUploadRecordListType::class.java)
          .execute(
            EFQUploadRecordListParameters(
              newerThan = OffsetDateTime.parse("2010-01-01T00:00:00+00:00").minusDays(1),
              limit = 1000,
              onlyIncludeForName = ui.configuration
            )
          )
      )
      assertEquals(
        Optional.of(ui1),
        t.query(EFQUploadRecordMostRecentType::class.java)
          .execute(ui.configuration)
      )
      assertEquals(
        Optional.of(ui1),
        t.query(EFQUploadRecordGetType::class.java)
          .execute(ui.id)
      )

      /*
       * Delete all records that are older than a year into the "future". That should
       * mean every record.
       */

      t.query(EFQUploadRecordDeleteByAgeType::class.java)
        .execute(OffsetDateTime.parse("2010-01-01T00:00:00+00:00").plusYears(1L))
      t.commit()

      assertEquals(
        listOf<EFUploadRecord>(),
        t.query(EFQUploadRecordListType::class.java)
          .execute(
            EFQUploadRecordListParameters(
              newerThan = OffsetDateTime.parse("2010-01-01T00:00:00+00:00").minusDays(1),
              limit = 1000,
              onlyIncludeForName = null
            )
          )
      )
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testSettings() {
    this.database.openTransaction().use { t ->
      assertEquals(
        EFSettings.defaults(),
        t.query(EFQSettingsGetType::class.java)
          .execute(DDatabaseUnit.UNIT)
      )

      val newSettings0 =
        EFSettings.defaults()
        .copy(
          networking = EFSettingsNetworking(
            uploadOnCellular = true,
            uploadOnWifi = false
          )
        )

      t.query(EFQSettingsPutType::class.java).execute(newSettings0)
      t.commit()

      assertEquals(
        newSettings0,
        t.query(EFQSettingsGetType::class.java).execute(DDatabaseUnit.UNIT)
      )

      val newSettings1 =
        EFSettings.defaults()
          .copy(
            networking = EFSettingsNetworking(
              uploadOnCellular = true,
              uploadOnWifi = true
            )
          )

      t.query(EFQSettingsPutType::class.java).execute(newSettings1)
      t.commit()

      assertEquals(
        newSettings1,
        t.query(EFQSettingsGetType::class.java).execute(DDatabaseUnit.UNIT)
      )
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testUploadedFilesQueriesAndCascadeDelete() {
    val b0 =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket-a"),
        name = EFBucketName("bucket-a"),
        region = EFRegion("us-east-1"),
        accessKey = EFAccessKey("aaaa"),
        secret = EFSecretKey("bbbb"),
        accessStyle = EFBucketAccessStyle.PATH_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )
    val u0 =
      EFUploadConfiguration(
        name = EFUploadName("dcim"),
        source = EFDeviceSource(URI.create("content://xyz/dcim")),
        bucket = b0.referenceName,
        policy = EFUploadPolicy(EFUploadSchedule.EVERY_HOUR, setOf())
      )
    val u1 =
      EFUploadConfiguration(
        name = EFUploadName("pictures"),
        source = EFDeviceSource(URI.create("content://xyz/pictures")),
        bucket = b0.referenceName,
        policy = EFUploadPolicy(EFUploadSchedule.EVERY_HOUR, setOf())
      )

    val r0 =
      EFUploadedFileRecord(
        uploadName = u0.name,
        filePath = "DCIM/a.jpg",
        bucketEndpoint = "https://s3.example.com",
        bucketName = "bucket-a",
        sourceUri = "content://xyz/dcim",
        size = 100L,
        lastModifiedMillis = 1_000L,
        sha256 = "sha-a",
        verifiedAtMillis = 2_000L
      )
    val r1 =
      EFUploadedFileRecord(
        uploadName = u0.name,
        filePath = "DCIM/b.jpg",
        bucketEndpoint = "https://s3.example.com",
        bucketName = "bucket-a",
        sourceUri = "content://xyz/dcim",
        size = 200L,
        lastModifiedMillis = 3_000L,
        sha256 = "sha-b",
        verifiedAtMillis = 4_000L
      )
    val r2 =
      EFUploadedFileRecord(
        uploadName = u1.name,
        filePath = "Pictures/c.jpg",
        bucketEndpoint = "https://s3.example.com",
        bucketName = "bucket-a",
        sourceUri = "content://xyz/pictures",
        size = 300L,
        lastModifiedMillis = 5_000L,
        sha256 = "sha-c",
        verifiedAtMillis = 6_000L
      )

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(b0)
      t.query(EFQUploadConfigurationPutType::class.java).execute(u0)
      t.query(EFQUploadConfigurationPutType::class.java).execute(u1)
      t.query(EFQUploadedFilePutBatchType::class.java).execute(listOf(r0, r1, r2))
      t.commit()

      assertEquals(
        mapOf("DCIM/a.jpg" to r0, "DCIM/b.jpg" to r1),
        t.query(EFQUploadedFileListType::class.java).execute(u0.name)
      )

      val r0Updated = r0.copy(size = 150L, sha256 = "sha-a2")
      t.query(EFQUploadedFilePutBatchType::class.java).execute(listOf(r0Updated))
      t.commit()
      assertEquals(
        r0Updated,
        t.query(EFQUploadedFileListType::class.java).execute(u0.name)["DCIM/a.jpg"]
      )

      t.query(EFQUploadedFileDeletePathsType::class.java)
        .execute(EFQUploadedFileDeletePathsParameters(u0.name, listOf("DCIM/b.jpg")))
      t.commit()
      assertEquals(
        mapOf("DCIM/a.jpg" to r0Updated),
        t.query(EFQUploadedFileListType::class.java).execute(u0.name)
      )

      t.query(EFQUploadedFileClearType::class.java).execute(Optional.of(u0.name))
      t.commit()
      assertEquals(
        mapOf<String, EFUploadedFileRecord>(),
        t.query(EFQUploadedFileListType::class.java).execute(u0.name)
      )
      assertEquals(
        mapOf("Pictures/c.jpg" to r2),
        t.query(EFQUploadedFileListType::class.java).execute(u1.name)
      )

      t.query(EFQUploadedFilePutBatchType::class.java).execute(listOf(r0))
      t.commit()

      t.query(EFQUploadConfigurationDeleteType::class.java).execute(setOf(u0.name))
      t.commit()
      assertEquals(
        mapOf<String, EFUploadedFileRecord>(),
        t.query(EFQUploadedFileListType::class.java).execute(u0.name)
      )
      assertEquals(
        mapOf("Pictures/c.jpg" to r2),
        t.query(EFQUploadedFileListType::class.java).execute(u1.name)
      )

      t.query(EFQBucketDeleteType::class.java).execute(setOf(b0.referenceName))
      t.commit()
      assertEquals(
        mapOf<String, EFUploadedFileRecord>(),
        t.query(EFQUploadedFileListType::class.java).execute(u1.name)
      )
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testNullableBucketOnUploadRecords() {
    val c0 =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("bucket"),
        name = EFBucketName("bucket"),
        region = EFRegion("us-east-1"),
        accessKey = EFAccessKey("aaaa"),
        secret = EFSecretKey("bbbb"),
        accessStyle = EFBucketAccessStyle.PATH_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )
    val u0 =
      EFUploadConfiguration(
        name = EFUploadName("upload"),
        source = EFDeviceSource(URI.create("content://xyz")),
        bucket = c0.referenceName,
        policy = EFUploadPolicy(EFUploadSchedule.EVERY_HOUR, setOf())
      )

    this.database.openTransaction().use { t ->
      t.query(EFQBucketPutType::class.java).execute(c0)
      t.query(EFQUploadConfigurationPutType::class.java).execute(u0)
      val created =
        t.query(EFQUploadRecordCreateType::class.java)
          .execute(
            EFQUploadRecordCreateParameters(
              OffsetDateTime.parse("2010-01-01T00:00:00+00:00"),
              u0.name,
              "Failed early."
            )
          )
      t.commit()

      assertNull(created.bucket)
      val fetched = t.query(EFQUploadRecordGetType::class.java).execute(created.id).get()
      assertNull(fetched.bucket)
      val recent = t.query(EFQUploadRecordMostRecentType::class.java).execute(u0.name).get()
      assertNull(recent.bucket)
      val listed =
        t.query(EFQUploadRecordListType::class.java)
          .execute(
            EFQUploadRecordListParameters(
              newerThan = OffsetDateTime.parse("2009-01-01T00:00:00+00:00"),
              limit = 10,
              onlyIncludeForName = u0.name
            )
          )
      assertEquals(1, listed.size)
      assertNull(listed[0].bucket)
    }
  }

  @Test
  @Timeout(value = 10L, unit = TimeUnit.SECONDS)
  fun testSchemaV3MigrationToV4() {
    val v3DbFile = this.directory.resolve("legacy-v3.db")
    val bucket =
      EFBucketConfiguration(
        referenceName = EFBucketReferenceName("legacy-bucket"),
        name = EFBucketName("legacy-bucket"),
        region = EFRegion("us-west-004"),
        accessKey = EFAccessKey("key1"),
        secret = EFSecretKey("sec1"),
        accessStyle = EFBucketAccessStyle.VIRTUALHOST_STYLE,
        endpoint = URI.create("https://s3.example.com")
      )
    val upload =
      EFUploadConfiguration(
        name = EFUploadName("legacy-upload"),
        source = EFDeviceSource(URI.create("content://xyz/legacy")),
        bucket = bucket.referenceName,
        policy = EFUploadPolicy(EFUploadSchedule.EVERY_FOUR_HOURS, setOf(EFUploadTrigger.TRIGGER_WHEN_PHOTO_TAKEN))
      )

    val ds = SQLiteDataSource()
    ds.url = "jdbc:sqlite:$v3DbFile"
    ds.connection.use { c ->
      c.createStatement().use { st ->
        st.execute(
          """
          CREATE TABLE schema_version (
            version_lock INTEGER NOT NULL DEFAULT 1,
            version_application_id TEXT NOT NULL,
            version_number INTEGER NOT NULL,
            CONSTRAINT check_lock_primary PRIMARY KEY (version_lock),
            CONSTRAINT check_lock_locked CHECK (version_lock = 1)
          ) STRICT
          """.trimIndent()
        )
        st.execute(
          """
          CREATE TABLE buckets (
            bucket_id INTEGER NOT NULL PRIMARY KEY,
            bucket_ref_name TEXT NOT NULL,
            bucket_name TEXT NOT NULL,
            bucket_region TEXT NOT NULL,
            bucket_access_key TEXT NOT NULL,
            bucket_secret TEXT NOT NULL,
            bucket_access_style TEXT NOT NULL,
            bucket_endpoint TEXT NOT NULL,
            CONSTRAINT bucket_ref_name_unique UNIQUE (bucket_ref_name)
          ) STRICT
          """.trimIndent()
        )
        st.execute(
          """
          CREATE TABLE upload_configurations (
            upload_configuration_id INTEGER NOT NULL PRIMARY KEY,
            upload_name TEXT NOT NULL,
            upload_device_source TEXT NOT NULL,
            upload_bucket_id INTEGER NOT NULL,
            upload_policy BLOB NOT NULL,
            CONSTRAINT upload_name_unique UNIQUE (upload_name),
            CONSTRAINT upload_configurations_bucket_exists
              FOREIGN KEY (upload_bucket_id) REFERENCES buckets (bucket_id) ON DELETE CASCADE
          ) STRICT
          """.trimIndent()
        )
        st.execute(
          """
          CREATE TABLE upload_records (
            upload_record_id INTEGER NOT NULL PRIMARY KEY,
            upload_record_time_start INTEGER NOT NULL,
            upload_record_time_end INTEGER,
            upload_name TEXT NOT NULL,
            upload_bucket TEXT,
            upload_reason TEXT NOT NULL,
            upload_files_required INTEGER NOT NULL,
            upload_files_skipped INTEGER NOT NULL,
            upload_files_uploaded INTEGER NOT NULL,
            upload_files_failed INTEGER NOT NULL,
            upload_result TEXT
          ) STRICT
          """.trimIndent()
        )
        st.execute(
          """
          CREATE TABLE upload_events (
            upload_event_id INTEGER PRIMARY KEY NOT NULL,
            upload_event_record_id INTEGER NOT NULL,
            upload_event_time INTEGER NOT NULL,
            upload_event_message TEXT NOT NULL,
            upload_event_file TEXT,
            upload_event_exception TEXT,
            upload_event_failed INTEGER NOT NULL,
            CONSTRAINT upload_event_unique UNIQUE (upload_event_id, upload_event_record_id),
            CONSTRAINT upload_events_upload_exists
              FOREIGN KEY (upload_event_record_id) REFERENCES upload_records (upload_record_id) ON DELETE CASCADE
          ) STRICT
          """.trimIndent()
        )
        st.execute(
          """
          CREATE TABLE settings (
            settings_lock INTEGER NOT NULL DEFAULT 1,
            settings_text BLOB NOT NULL,
            CONSTRAINT settings_check_lock_primary PRIMARY KEY (settings_lock),
            CONSTRAINT settings_check_lock_locked CHECK (settings_lock = 1)
          ) STRICT
          """.trimIndent()
        )
        st.execute("INSERT INTO schema_version (version_lock, version_application_id, version_number) VALUES (1, 'com.io7m.exfilac', 3)")
        st.execute("INSERT INTO buckets (bucket_id, bucket_ref_name, bucket_name, bucket_region, bucket_access_key, bucket_secret, bucket_access_style, bucket_endpoint) VALUES (1, 'legacy-bucket', 'legacy-bucket', 'us-west-004', 'key1', 'sec1', 'VIRTUALHOST_STYLE', 'https://s3.example.com')")
        st.execute("INSERT INTO upload_records (upload_record_id, upload_record_time_start, upload_record_time_end, upload_name, upload_bucket, upload_reason, upload_files_required, upload_files_skipped, upload_files_uploaded, upload_files_failed, upload_result) VALUES (10, 1700000000000, 1700000001000, 'legacy-upload', 'legacy-bucket', 'Manual', 1, 1, 0, 0, 'SUCCEEDED')")
      }
      c.prepareStatement(
        "INSERT INTO upload_configurations (upload_configuration_id, upload_name, upload_device_source, upload_bucket_id, upload_policy) VALUES (1, ?, ?, 1, ?)"
      ).use { ps ->
        ps.setString(1, upload.name.value)
        ps.setString(2, upload.source.value.toString())
        ps.setBytes(3, EFUploadPolicies.serializeToBytes(upload.policy))
        ps.execute()
      }
    }

    val upgradedDb =
      EFDatabaseFactory().open(
        EFDatabaseConfiguration(
          saxParsersOpt = Optional.empty(),
          filePath = v3DbFile,
          concurrency = 1
        )
      ) { }

    try {
      upgradedDb.openTransaction().use { t ->
        assertEquals(listOf(bucket), t.query(EFQBucketListType::class.java).execute(DDatabaseUnit.UNIT))
        assertEquals(listOf(upload), t.query(EFQUploadConfigurationListType::class.java).execute(DDatabaseUnit.UNIT))
        assertEquals(10L, t.query(EFQUploadRecordMostRecentType::class.java).execute(upload.name).get().id.toLong())

        val rec =
          EFUploadedFileRecord(
            uploadName = upload.name,
            filePath = "legacy/file.jpg",
            bucketEndpoint = bucket.endpoint.toString(),
            bucketName = bucket.name.value,
            sourceUri = upload.source.value.toString(),
            size = 42L,
            lastModifiedMillis = 1234L,
            sha256 = "sha-legacy",
            verifiedAtMillis = 5678L
          )
        t.query(EFQUploadedFilePutBatchType::class.java).execute(listOf(rec))
        t.commit()
        assertEquals(mapOf("legacy/file.jpg" to rec), t.query(EFQUploadedFileListType::class.java).execute(upload.name))

        val indexNames = mutableSetOf<String>()
        t.connection().createStatement().use { st ->
          st.executeQuery("SELECT name FROM sqlite_master WHERE type='index'").use { rs ->
            while (rs.next()) {
              indexNames.add(rs.getString("name"))
            }
          }
          st.executeQuery("SELECT version_number FROM schema_version").use { rs ->
            assertTrue(rs.next())
            assertEquals(4, rs.getInt("version_number"))
          }
        }
        assertTrue(indexNames.contains("upload_events_by_record"))
        assertTrue(indexNames.contains("upload_records_by_name"))
        assertTrue(indexNames.contains("upload_records_by_time"))
      }
    } finally {
      upgradedDb.close()
    }
  }
}
