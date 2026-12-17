package dev.studyforge.project;

import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.generation.AgentExecutor.Part;
import dev.studyforge.generation.StudyPack;
import dev.studyforge.infrastructure.ObjectStore;
import dev.studyforge.knowledge.Knowledge.Candidate;
import dev.studyforge.retrieval.IndexSync;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.sql.Types;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@lombok.extern.slf4j.Slf4j
@Repository
@RequiredArgsConstructor
class MaterialStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IndexSync sync;
    private final ObjectStore objects;
    private final ObjectJournal journal;

    @org.springframework.beans.factory.annotation.Value("${studyforge.document-limit}")
    private int limit;

    int limit() {
        return limit;
    }

    record Document(
            long id,
            String filename,
            long size,
            String type,
            String key,
            String state,
            byte[] hash) {
        byte[] verify(byte[] data) {
            if (data.length != size || !MessageDigest.isEqual(MaterialStore.hash(data), hash))
                throw new ResponseStatusException(UNPROCESSABLE_ENTITY, "原始资料完整性校验失败，请移除后重新上传");
            return data;
        }
    }

    record FileRef(long id, String key, long size, byte[] sha256) {
        byte[] verify(byte[] data) {
            if (data.length != size || !java.security.MessageDigest.isEqual(hash(data), sha256))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_GATEWAY, "学习包完整性校验失败，请重新生成");
            return data;
        }
    }

    static byte[] hash(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    List<Document> documents(long project) {
        return db.query(
                "SELECT * FROM document WHERE project_id=? ORDER BY id",
                (rs, i) ->
                        new Document(
                                rs.getLong("id"),
                                rs.getString("filename"),
                                rs.getLong("byte_size"),
                                rs.getString("mime_type"),
                                rs.getString("object_key"),
                                rs.getString("parse_status"),
                                rs.getBytes("sha256")),
                project);
    }

    private void lock(long project, String state) {
        var rows =
                db.queryForList(
                        "SELECT status FROM project WHERE id=? AND deleted_at IS NULL FOR UPDATE",
                        String.class,
                        project);
        if (rows.isEmpty() || !rows.getFirst().equals(state)) {
            throw new ResponseStatusException(CONFLICT, "项目状态已变化，请重新打开");
        }
    }

    // Never delete a referenced object on an ambiguous database commit.
    void discardOnRollback(String key) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status != STATUS_ROLLED_BACK) return;
                        try {
                            objects.remove(key);
                        } catch (RuntimeException e) {
                            log.warn(
                                    "Object cleanup after rollback failed ({})",
                                    e.getClass().getSimpleName());
                        }
                    }
                });
    }

    @Transactional
    public boolean attach(
            long project, String name, String type, String key, byte[] bytes, byte[] hash) {
        discardOnRollback(key);
        lock(project, "DRAFT");
        var existing = documents(project);
        if (existing.stream().anyMatch(d -> Arrays.equals(d.hash(), hash))) return false;
        if (existing.size() >= limit)
            throw new ResponseStatusException(CONFLICT, "每个项目最多上传 " + limit + " 份资料");
        db.update(
                """
                INSERT INTO document(project_id,filename,mime_type,byte_size,sha256,object_key,parse_status)
                VALUES(?,?,?,?,?,?,'UPLOADED')
                """,
                project,
                name,
                type,
                bytes.length,
                hash,
                key);
        journal.adopt(project, key);
        return true;
    }

    @Transactional
    public void detach(long project, long document) {
        if (db.update(
                        """
                UPDATE project SET status='DRAFT',stage=NULL,lock_version=lock_version+1
                WHERE id=? AND plan_version=0 AND stage IN ('PARSE','MERGE') AND status IN ('FAILED','CANCELED')
                AND deleted_at IS NULL
                """,
                        project)
                == 1) {
            db.update("DELETE FROM document_chunk WHERE project_id=?", project);
            db.update("UPDATE document SET parse_status='UPLOADED' WHERE project_id=?", project);
            db.update("DELETE FROM sub_task WHERE project_id=? AND plan_version=0", project);
        }
        lock(project, "DRAFT");
        var file =
                documents(project).stream()
                        .filter(d -> d.id() == document)
                        .findFirst()
                        .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "资料不存在"));
        db.update("DELETE FROM document WHERE project_id=? AND id=?", project, document);
        journal.detach(project, file.key());
    }

    @Transactional
    public void parsed(
            long project, long document, List<Chunk> chunks, Map<Integer, List<Candidate>> items) {
        lock(project, "ANALYZING");
        int n =
                db.update(
                        "UPDATE document SET parse_status='READY' WHERE project_id=? AND id=?",
                        project,
                        document);
        if (n == 0) throw new ResponseStatusException(CONFLICT, "资料已变化，请重新解析");
        db.batchUpdate(
                """
            INSERT INTO document_chunk(document_id,project_id,seq,heading_path,page_start,page_end,
                paragraph_no,content,content_hash,candidates_json) VALUES(?,?,?,?,?,?,?,?,?,?)
            """,
                chunks,
                100,
                (ps, chunk) -> {
                    ps.setLong(1, document);
                    ps.setLong(2, project);
                    ps.setInt(3, chunk.seq());
                    ps.setString(4, chunk.heading());
                    ps.setObject(5, chunk.page(), Types.INTEGER);
                    ps.setObject(6, chunk.page(), Types.INTEGER);
                    ps.setInt(7, chunk.paragraph());
                    ps.setString(8, chunk.text());
                    ps.setBytes(9, hash(chunk.text().getBytes(StandardCharsets.UTF_8)));
                    ps.setString(10, encode(items.get(chunk.seq())));
                });
    }

    List<Chunk> chunks(long project) {
        return db.query(
                "SELECT * FROM document_chunk WHERE project_id=? ORDER BY document_id,seq",
                this::mapChunk,
                project);
    }

    Map<Long, String> chunkTexts(long project) {
        Map<Long, String> texts = new HashMap<>();
        db.query(
                "SELECT id,content FROM document_chunk WHERE project_id=?",
                rs -> {
                    texts.put(rs.getLong(1), rs.getString(2));
                },
                project);
        return texts;
    }

    Chunk byId(long project, long id) {
        return db
                .query(
                        "SELECT * FROM document_chunk WHERE project_id=? AND id=?",
                        this::mapChunk,
                        project,
                        id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "原文片段不存在"));
    }

    Chunk evidenceChunk(long project, int sequence) {
        return db
                .query(
                        "SELECT * FROM document_chunk WHERE project_id=? AND seq=?",
                        this::mapChunk,
                        project,
                        sequence)
                .stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(NOT_FOUND, "原文片段不存在"));
    }

    private Chunk mapChunk(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        return new Chunk(
                rs.getInt("seq"),
                rs.getString("heading_path"),
                rs.getObject("page_start", Integer.class),
                rs.getInt("paragraph_no"),
                rs.getString("content"));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    public void savePart(long project, int version, String key, Part part) {
        lock(project, "GENERATING");
        insertItem(
                project,
                version,
                key.startsWith("CHAPTER:") ? "CHAPTER" : "QUIZ_BATCH",
                key,
                part,
                part.evidence());
    }

    @Transactional
    public void generated(long project, StudyPack pack) {
        lock(project, pack.sections().isEmpty() ? "GENERATING" : "VALIDATING");
        if (pack.handbook() && pack.sections().isEmpty()) {
            insertItem(project, 1, "CHAPTER", "1", pack.chapter(), pack.points());
        }
        for (var q : pack.questions()) {
            var evidence =
                    pack.points().stream()
                            .filter(p -> p.id().equals(q.evidenceId()))
                            .findFirst()
                            .orElseThrow();
            insertItem(project, 1, "QUESTION", q.id(), q, evidence);
        }
        insertItem(
                project,
                1,
                "MANIFEST",
                "ROOT",
                pack,
                pack.points().stream().map(StudyPack.Point::id).toList());
    }

    @Transactional
    public void accept(long project) {
        lock(project, "VALIDATING");
        db.update(
                "UPDATE artifact SET status='ACCEPTED' WHERE project_id=? AND plan_version=1",
                project);
        if (db.update(
                        "UPDATE artifact SET index_status='PENDING' WHERE project_id=? AND kind='QUESTION'",
                        project)
                > 0) sync.enqueue(project, 1, "QUIZ");
    }

    @Transactional
    public void published(long project, int version, String key, byte[] zip) {
        discardOnRollback(key);
        lock(project, "EXPORTING");
        db.update(
                """
            INSERT INTO export_file(project_id,plan_version,format,object_key,size_bytes,sha256,status)
            VALUES(?,?,'ZIP',?,?,?,'READY')
            """,
                project,
                version,
                key,
                zip.length,
                hash(zip));
        journal.adopt(project, key);
    }

    private void insertItem(
            long project, int version, String kind, String item, Object content, Object evidence) {
        db.update(
                """
            INSERT INTO artifact(project_id,plan_version,kind,item_key,content_json,evidence_json,status)
            VALUES(?,?,?,?,?,?,'STAGED')
            """,
                project,
                version,
                kind,
                item,
                encode(content),
                encode(evidence));
    }

    StudyPack manifest(long project) {
        return manifest(project, "ACCEPTED");
    }

    StudyPack manifest(long project, String status) {
        var rows =
                db.queryForList(
                        """
                SELECT a.content_json FROM artifact a JOIN project p ON p.id=a.project_id AND p.plan_version=a.plan_version
                WHERE p.id=? AND p.deleted_at IS NULL AND a.kind='MANIFEST' AND a.status=?
                """,
                        String.class,
                        project,
                        status);
        if (rows.isEmpty()) throw new ResponseStatusException(NOT_FOUND, "学习包尚未生成");
        try {
            return json.readValue(rows.getFirst(), StudyPack.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    Optional<FileRef> exported(long project) {
        return db
                .query(
                        """
                SELECT e.id,e.object_key,e.size_bytes,e.sha256 FROM export_file e JOIN project p ON p.id=e.project_id AND p.plan_version=e.plan_version
                WHERE p.id=? AND p.deleted_at IS NULL AND e.status='READY'
                """,
                        (rs, i) ->
                                new FileRef(
                                        rs.getLong("id"),
                                        rs.getString("object_key"),
                                        rs.getLong("size_bytes"),
                                        rs.getBytes("sha256")),
                        project)
                .stream()
                .findFirst();
    }
}
