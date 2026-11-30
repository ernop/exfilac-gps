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

package com.io7m.exfilac.core.internal.database;

import com.io7m.darco.api.DDatabaseUnit;
import com.io7m.exfilac.core.internal.EFUploadedFileRecord;

import java.sql.SQLException;
import java.util.List;

public final class EFQUploadedFilePutBatch
  extends EFDatabaseQueryAbstract<List<EFUploadedFileRecord>, DDatabaseUnit>
  implements EFQUploadedFilePutBatchType {

  private static final String QUERY = """
    INSERT INTO uploaded_files (
      uploaded_file_upload_name,
      uploaded_file_path,
      uploaded_file_bucket_endpoint,
      uploaded_file_bucket_name,
      uploaded_file_source_uri,
      uploaded_file_size,
      uploaded_file_last_modified,
      uploaded_file_sha256,
      uploaded_file_verified_at
    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT (uploaded_file_upload_name, uploaded_file_path) DO UPDATE SET
        uploaded_file_bucket_endpoint = excluded.uploaded_file_bucket_endpoint,
        uploaded_file_bucket_name     = excluded.uploaded_file_bucket_name,
        uploaded_file_source_uri      = excluded.uploaded_file_source_uri,
        uploaded_file_size            = excluded.uploaded_file_size,
        uploaded_file_last_modified   = excluded.uploaded_file_last_modified,
        uploaded_file_sha256          = excluded.uploaded_file_sha256,
        uploaded_file_verified_at     = excluded.uploaded_file_verified_at
    """;

  EFQUploadedFilePutBatch(
    final EFDatabaseTransactionType t) {
    super(t);
  }

  /**
   * @return The query provider
   */

  public static EFDatabaseQueryProviderType<List<EFUploadedFileRecord>, DDatabaseUnit, EFQUploadedFilePutBatchType>
  provider() {
    return EFDatabaseQueryProvider.provide(
      EFQUploadedFilePutBatchType.class,
      EFQUploadedFilePutBatch::new
    );
  }

  @Override
  protected DDatabaseUnit onExecute(
    final EFDatabaseTransactionType transaction,
    final List<EFUploadedFileRecord> records)
    throws SQLException {
    if (records.isEmpty()) {
      return DDatabaseUnit.UNIT;
    }

    final var connection = transaction.connection();
    try (var st = connection.prepareStatement(QUERY)) {
      for (final var record : records) {
        st.setString(1, record.getUploadName().getValue());
        st.setString(2, record.getFilePath());
        st.setString(3, record.getBucketEndpoint());
        st.setString(4, record.getBucketName());
        st.setString(5, record.getSourceUri());
        st.setLong(6, record.getSize());
        st.setLong(7, record.getLastModifiedMillis());
        st.setString(8, record.getSha256());
        st.setLong(9, record.getVerifiedAtMillis());
        st.addBatch();
      }
      st.executeBatch();
    }
    return DDatabaseUnit.UNIT;
  }
}
