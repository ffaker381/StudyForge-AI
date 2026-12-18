package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Retire derived index data only. Preserve artifacts, audit history and other index jobs. */
public class V13__Retire_quiz_index extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        try (var sql = db.createStatement()) {
            sql.executeUpdate(
                    """
                    UPDATE sub_task SET status='CANCELED',run_token=NULL,lease_until=NULL
                    WHERE task_type='INDEX' AND target_key='QUIZ'
                      AND status IN ('PENDING','RETRY_WAIT','RUNNING')
                    """);
            boolean mysql = db.getMetaData().getDatabaseProductName().equals("MySQL");
            sql.execute("DROP INDEX ix_artifact_sync" + (mysql ? " ON artifact" : ""));
            sql.execute("ALTER TABLE artifact DROP COLUMN index_status");
            sql.execute("ALTER TABLE artifact DROP COLUMN index_version");
            sql.execute("ALTER TABLE artifact DROP COLUMN indexed_at");
        }
    }
}
