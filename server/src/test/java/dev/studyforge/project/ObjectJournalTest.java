package dev.studyforge.project;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import dev.studyforge.infrastructure.ObjectStore;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.jdbc.JdbcTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

@JdbcTest
@ActiveProfiles("test")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class ObjectJournalTest {
    @Autowired JdbcTemplate db;
    final ObjectStore objects = mock(ObjectStore.class);
    ObjectJournal journal;
    long project;
    final byte[] bytes = {1, 2, 3};

    @BeforeEach
    void createProject() {
        String login = UUID.randomUUID().toString().replace("-", "");
        db.update("INSERT INTO app_user(login_name,password_hash) VALUES(?,'test')", login);
        long owner =
                db.queryForObject("SELECT id FROM app_user WHERE login_name=?", Long.class, login);
        db.update(
                "INSERT INTO project(user_id,title,goal,options_json) VALUES(?,'t','g','{}')",
                owner);
        project = db.queryForObject("SELECT id FROM project WHERE user_id=?", Long.class, owner);
        journal = new ObjectJournal(db, objects, -1);
    }

    String upload() {
        return journal.put(project, bytes, "text/plain", false);
    }

    void reference(String key) {
        db.update(
                """
                INSERT INTO document(project_id,filename,mime_type,byte_size,sha256,object_key,parse_status)
                VALUES(?,'file.txt','text/plain',3,?,?,'UPLOADED')
                """,
                project,
                MaterialStore.hash(bytes),
                key);
    }

    String status(String key) {
        return db
                .queryForList(
                        "SELECT status FROM object_intent WHERE object_key=?", String.class, key)
                .stream()
                .findFirst()
                .orElse("ABSENT");
    }

    void due(String key) {
        db.update(
                "UPDATE object_intent SET due_at=? WHERE object_key=?",
                LocalDateTime.now(ZoneOffset.UTC).minusSeconds(2),
                key);
    }

    @Test
    void abandonedWriteRecoveredAfterRestartAndLatePublicationRejected() {
        String key = journal.put(project, bytes, "application/zip", true);
        assertThat(status(key)).isEqualTo("OPEN");
        var restarted = new ObjectJournal(db, objects, -1);
        restarted.sweep();
        verify(objects, never()).remove(key);
        due(key);
        restarted.sweep();
        journal.sweep();
        verify(objects, times(1)).remove(key);
        assertThat(status(key)).isEqualTo("ABSENT");
        assertThatThrownBy(() -> journal.adopt(project, key))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void publishedKeysAreNeverDiscardedAndSoftDeleteRetainsByDefault() {
        String key = upload();
        reference(key);
        journal.adopt(project, key);
        journal.discard(key);
        db.update("UPDATE project SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", project);
        journal.deleted(project);
        assertThat(status(key)).isEqualTo("ABSENT");
        journal.sweep();
        verify(objects, never()).remove(key);
    }

    @Test
    void explicitRetentionProtectsUntilDueAndRequiresDeletedProject() {
        String key = upload();
        reference(key);
        journal.adopt(project, key);
        var configured = new ObjectJournal(db, objects, 7);
        db.update("UPDATE project SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", project);
        configured.deleted(project);
        configured.sweep();
        assertThat(status(key)).isEqualTo("READY");
        verify(objects, never()).remove(key);
        due(key);
        configured.sweep();
        verify(objects).remove(key);
        assertThat(status(key)).isEqualTo("ABSENT");
    }

    @Test
    void blockStaleReferencesAndUnmanagedPaths() {
        String key = upload();
        reference(key);
        journal.discard(key);
        String invalid = project + "/source/../elsewhere";
        journal.detach(project, invalid);
        journal.sweep();
        assertThat(status(key)).isEqualTo("FAILED");
        assertThat(status(invalid)).isEqualTo("FAILED");
        verify(objects, never()).remove(anyString());
    }

    @Test
    void transientFailureBacksOffAndAbandonedCleanupCanBeReclaimed() {
        String key = upload();
        journal.discard(key);
        doThrow(new IllegalStateException()).doNothing().when(objects).remove(key);
        journal.sweep();
        journal.sweep();
        verify(objects).remove(key);
        assertThat(status(key)).isEqualTo("READY");
        db.update(
                "UPDATE object_intent SET status='RUNNING',run_token='abandoned' WHERE object_key=?",
                key);
        due(key);
        journal.sweep();
        verify(objects, times(2)).remove(key);
        assertThat(status(key)).isEqualTo("ABSENT");
    }

    @Test
    void permanentStorageFailureStopsAfterFiveAttempts() {
        String key = upload();
        doThrow(new IllegalStateException()).when(objects).remove(key);
        for (int i = 0; i < 7; i++) {
            due(key);
            journal.sweep();
        }
        assertThat(status(key)).isEqualTo("FAILED");
        verify(objects, times(5)).remove(key);
    }
}
