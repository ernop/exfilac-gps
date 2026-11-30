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

import java.sql.SQLException;

public final class EFQUploadedFileDeletePaths
  extends EFDatabaseQueryAbstract<EFQUploadedFileDeletePathsParameters, DDatabaseUnit>
  implements EFQUploadedFileDeletePathsType {

  private static final String QUERY = """
    DELETE FROM uploaded_files
    WHERE uploaded_file_upload_name = ? AND uploaded_file_path = ?
    """;

  EFQUploadedFileDeletePaths(
    final EFDatabaseTransactionType t) {
    super(t);
  }

  /**
   * @return The query provider
   */

  public static EFDatabaseQueryProviderType<EFQUploadedFileDeletePathsParameters, DDatabaseUnit, EFQUploadedFileDeletePathsType>
  provider() {
    return EFDatabaseQueryProvider.provide(
      EFQUploadedFileDeletePathsType.class,
      EFQUploadedFileDeletePaths::new
    );
  }

  @Override
  protected DDatabaseUnit onExecute(
    final EFDatabaseTransactionType transaction,
    final EFQUploadedFileDeletePathsParameters parameters)
    throws SQLException {
    if (parameters.getPaths().isEmpty()) {
      return DDatabaseUnit.UNIT;
    }

    final var connection = transaction.connection();
    final var uploadName = parameters.getUploadName().getValue();
    try (var st = connection.prepareStatement(QUERY)) {
      for (final var path : parameters.getPaths()) {
        st.setString(1, uploadName);
        st.setString(2, path);
        st.addBatch();
      }
      st.executeBatch();
    }
    return DDatabaseUnit.UNIT;
  }
}
