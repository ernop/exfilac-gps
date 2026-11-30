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

import com.io7m.exfilac.core.EFUploadName;
import com.io7m.exfilac.core.internal.EFUploadedFileRecord;

import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

public final class EFQUploadedFileList
  extends EFDatabaseQueryAbstract<EFUploadName, Map<String, EFUploadedFileRecord>>
  implements EFQUploadedFileListType {

  private static final String QUERY = """
    SELECT
      uploaded_file_path,
      uploaded_file_bucket_endpoint,
      uploaded_file_bucket_name,
      uploaded_file_source_uri,
      uploaded_file_size,
      uploaded_file_last_modified,
      uploaded_file_sha256,
      uploaded_file_verified_at
    FROM
      uploaded_files
    WHERE
      uploaded_file_upload_name = ?
    """;

  EFQUploadedFileList(
    final EFDatabaseTransactionType t) {
    super(t);
  }

  /**
   * @return The query provider
   */

  public static EFDatabaseQueryProviderType<EFUploadName, Map<String, EFUploadedFileRecord>, EFQUploadedFileListType>
  provider() {
    return EFDatabaseQueryProvider.provide(
      EFQUploadedFileListType.class,
      EFQUploadedFileList::new
    );
  }

  @Override
  protected Map<String, EFUploadedFileRecord> onExecute(
    final EFDatabaseTransactionType transaction,
    final EFUploadName uploadName)
    throws SQLException {
    final var connection = transaction.connection();
    final var results = new HashMap<String, EFUploadedFileRecord>();
    try (var st = connection.prepareStatement(QUERY)) {
      st.setString(1, uploadName.getValue());
      try (var rs = st.executeQuery()) {
        while (rs.next()) {
          final var filePath = rs.getString("uploaded_file_path");
          results.put(
            filePath,
            new EFUploadedFileRecord(
              uploadName,
              filePath,
              rs.getString("uploaded_file_bucket_endpoint"),
              rs.getString("uploaded_file_bucket_name"),
              rs.getString("uploaded_file_source_uri"),
              rs.getLong("uploaded_file_size"),
              rs.getLong("uploaded_file_last_modified"),
              rs.getString("uploaded_file_sha256"),
              rs.getLong("uploaded_file_verified_at")
            )
          );
        }
      }
    }
    return Map.copyOf(results);
  }
}
