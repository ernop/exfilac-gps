package com.io7m.exfilac.core.internal.database;

import com.io7m.darco.api.DDatabaseException;
import com.io7m.darco.sqlite.DSDatabaseFactory;
import com.io7m.jmulticlose.core.CloseableCollectionType;
import com.io7m.lanark.core.RDottedName;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

import java.io.InputStream;
import java.util.List;

public final class EFDatabaseFactory extends DSDatabaseFactory<
  EFDatabaseConfiguration,
  EFDatabaseConnectionType,
  EFDatabaseTransactionType,
  EFDatabaseQueryProviderType<?, ?, ?>,
  EFDatabaseType> {

  private static final Logger LOG =
    LoggerFactory.getLogger(EFDatabaseFactory.class);

  /**
   * Each transaction opens its own connection, and uploads run at the same time, so a write
   * waits up to this long for another connection's write to finish before SQLite reports
   * SQLITE_BUSY. The driver's default is three seconds.
   */

  private static final int BUSY_TIMEOUT_MILLISECONDS = 30_000;

  /**
   * The main database factory.
   */

  public EFDatabaseFactory() {

  }

  @Override
  protected RDottedName applicationId() {
    return new RDottedName("com.io7m.exfilac");
  }

  @Override
  protected Logger logger() {
    return LOG;
  }

  @Override
  protected EFDatabaseType onCreateDatabase(
    final EFDatabaseConfiguration configuration,
    final SQLiteDataSource source,
    final List<EFDatabaseQueryProviderType<?, ?, ?>> queryProviders,
    final CloseableCollectionType<DDatabaseException> resources) {
    return new EFDatabase(
      configuration,
      source,
      queryProviders,
      resources
    );
  }

  @Override
  protected InputStream onRequireDatabaseSchemaXML() {
    return EFDatabaseFactory.class.getResourceAsStream(
      "/com/io7m/exfilac/core/database.xml"
    );
  }

  @Override
  protected void onEvent(
    final String message) {

  }

  @Override
  protected void onAdjustSQLiteConfig(
    final SQLiteConfig config) {
    config.setBusyTimeout(BUSY_TIMEOUT_MILLISECONDS);
  }

  @Override
  protected List<EFDatabaseQueryProviderType<?, ?, ?>> onRequireDatabaseQueryProviders() {
    return List.of(
      EFQBucketDelete.provider(),
      EFQBucketList.provider(),
      EFQBucketPut.provider(),
      EFQSettingsGet.provider(),
      EFQSettingsPut.provider(),
      EFQUploadConfigurationDelete.provider(),
      EFQUploadConfigurationList.provider(),
      EFQUploadConfigurationPut.provider(),
      EFQUploadEventRecordAdd.provider(),
      EFQUploadEventRecordList.provider(),
      EFQUploadRecordCreate.provider(),
      EFQUploadRecordDeleteByAge.provider(),
      EFQUploadRecordGet.provider(),
      EFQUploadRecordList.provider(),
      EFQUploadRecordMostRecent.provider(),
      EFQUploadRecordUpdate.provider(),
      EFQUploadRecordsMarkCancelled.provider(),
      EFQUploadedFileClear.provider(),
      EFQUploadedFileDeletePaths.provider(),
      EFQUploadedFileList.provider(),
      EFQUploadedFilePutBatch.provider()
    );
  }
}
