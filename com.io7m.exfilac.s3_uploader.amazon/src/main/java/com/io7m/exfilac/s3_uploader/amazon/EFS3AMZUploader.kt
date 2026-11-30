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

package com.io7m.exfilac.s3_uploader.amazon

import com.io7m.exfilac.clock.api.EFClockServiceType
import com.io7m.exfilac.s3_uploader.api.EFS3SessionConfiguration
import com.io7m.exfilac.s3_uploader.api.EFS3SessionType
import com.io7m.exfilac.s3_uploader.api.EFS3UploadRequest
import com.io7m.exfilac.s3_uploader.api.EFS3UploadType
import com.io7m.exfilac.s3_uploader.api.EFS3UploaderType
import com.io7m.peixoto.sdk.software.amazon.awssdk.auth.credentials.AwsBasicCredentials
import com.io7m.peixoto.sdk.software.amazon.awssdk.auth.credentials.StaticCredentialsProvider
import com.io7m.peixoto.sdk.software.amazon.awssdk.awscore.retry.AwsRetryStrategy
import com.io7m.peixoto.sdk.software.amazon.awssdk.http.SdkHttpClient
import com.io7m.peixoto.sdk.software.amazon.awssdk.http.apache.ApacheHttpClient
import com.io7m.peixoto.sdk.software.amazon.awssdk.regions.Region
import com.io7m.peixoto.sdk.software.amazon.awssdk.services.s3.S3Client
import java.net.URI
import java.time.Duration

internal class EFS3AMZClientHandle(
  private val httpClient: SdkHttpClient,
  val client: S3Client
) : AutoCloseable {
  override fun close() {
    try {
      this.client.close()
    } finally {
      this.httpClient.close()
    }
  }
}

internal fun createS3ClientHandle(
  accessKey: String,
  secretKey: String,
  region: String,
  endpoint: URI,
  pathStyle: Boolean
): EFS3AMZClientHandle {
  val credentials =
    StaticCredentialsProvider.create(
      AwsBasicCredentials.create(accessKey, secretKey)
    )

  val httpClient =
    ApacheHttpClient.builder()
      .connectionTimeout(Duration.ofSeconds(60L))
      .socketTimeout(Duration.ofSeconds(60L))
      .build()

  try {
    val strategy =
      AwsRetryStrategy.standardRetryStrategy()
        .toBuilder()
        .maxAttempts(5)
        .build()

    val client =
      S3Client.builder()
        .credentialsProvider(credentials)
        .httpClient(httpClient)
        .region(Region.of(region))
        .forcePathStyle(pathStyle)
        .endpointOverride(endpoint)
        .overrideConfiguration { o -> o.retryStrategy(strategy) }
        .build()

    return EFS3AMZClientHandle(httpClient, client)
  } catch (e: Throwable) {
    httpClient.close()
    throw e
  }
}

class EFS3AMZUploader : EFS3UploaderType {

  override fun create(
    upload: EFS3UploadRequest,
    clock: EFClockServiceType
  ): EFS3UploadType {
    return EFS3AMZUpload(upload, clock)
  }

  override fun openSession(
    configuration: EFS3SessionConfiguration
  ): EFS3SessionType {
    val handle =
      createS3ClientHandle(
        accessKey = configuration.accessKey,
        secretKey = configuration.secretKey,
        region = configuration.region,
        endpoint = configuration.endpoint,
        pathStyle = configuration.pathStyle
      )

    return object : EFS3SessionType {
      override fun create(
        upload: EFS3UploadRequest,
        clock: EFClockServiceType
      ): EFS3UploadType {
        return EFS3AMZUpload(upload, clock, sharedClient = handle.client)
      }

      override fun close() {
        handle.close()
      }
    }
  }

  override fun description(): String {
    return "S3 uploader service (Amazon SDK)."
  }

  override fun close() {
    // Nothing
  }
}
