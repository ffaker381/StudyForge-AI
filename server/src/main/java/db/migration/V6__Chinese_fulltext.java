package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V6__Chinese_fulltext extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        var db = context.getConnection();
        if (db.getMetaData().getDatabaseProductName().equals("MySQL")) {
            try (var sql = db.createStatement()) {
                sql.execute(
                        "CREATE FULLTEXT INDEX ft_chunk ON document_chunk(content) WITH PARSER ngram");
            }
        }
    }
}
