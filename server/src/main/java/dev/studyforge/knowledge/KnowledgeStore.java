package dev.studyforge.knowledge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.document.SourceParser.Chunk;
import dev.studyforge.generation.StudyPack;
import dev.studyforge.knowledge.Knowledge.*;
import dev.studyforge.retrieval.IndexSync;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class KnowledgeStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final IndexSync sync;

    public record Evidence(
            long chunkId,
            int seq,
            String filename,
            String location,
            String hash,
            int start,
            int end,
            String excerpt) {}

    public record Claim(
            long id,
            long conceptId,
            String concept,
            String scope,
            String statement,
            String relation,
            String review,
            String conflictGroup,
            List<Evidence> sources) {}

    public List<Source> candidates(long project) {
        var result = new ArrayList<Source>();
        db.query(
                """
                SELECT c.*,d.filename FROM document_chunk c JOIN document d ON c.document_id=d.id
                WHERE c.project_id=? ORDER BY c.document_id,c.seq
                """,
                rs -> {
                    var chunk =
                            new Chunk(
                                    rs.getInt("seq"),
                                    rs.getString("heading_path"),
                                    rs.getObject("page_start", Integer.class),
                                    rs.getInt("paragraph_no"),
                                    rs.getString("content"));
                    try {
                        for (var item :
                                json.readValue(
                                        rs.getString("candidates_json"), Candidate[].class)) {
                            if (!chunk.text()
                                    .substring(item.start(), item.end())
                                    .equals(item.quote()))
                                throw new IllegalStateException("Unverified source");
                            result.add(
                                    new Source(
                                            rs.getLong("id"),
                                            chunk.seq(),
                                            rs.getString("filename"),
                                            StudyPack.locate(chunk),
                                            HexFormat.of().formatHex(rs.getBytes("content_hash")),
                                            item));
                        }
                    } catch (JsonProcessingException e) {
                        throw new IllegalStateException(e);
                    }
                },
                project);
        return result;
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] hash(String key) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // Called in the fenced MERGE transaction. Database-generated IDs are scoped by business keys.
    public void save(long project, List<Merged> merged) {
        var concepts = new HashMap<String, Long>();
        for (var m : merged) {
            var c = m.first().item();
            String name = c.concept();
            String norm = HexFormat.of().formatHex(hash(name));
            long concept =
                    concepts.computeIfAbsent(
                            norm,
                            key -> {
                                var aliases =
                                        name.equals("消息重试策略")
                                                ? List.of("重投", "重试", "再投", "重发")
                                                : List.of(name);
                                db.update(
                                        """
                    INSERT INTO knowledge_concept(project_id,name,normalized_name,scope_key,aliases_json)
                    VALUES(?,?,?,'ROOT',?)
                    """,
                                        project,
                                        name,
                                        norm,
                                        encode(aliases));
                                return db.queryForObject(
                                        "SELECT id FROM knowledge_concept WHERE project_id=? AND normalized_name=?",
                                        Long.class,
                                        project,
                                        norm);
                            });
            byte[] digest = hash(encode(List.of(c.scope(), c.canonical())));
            db.update(
                    """
                INSERT INTO knowledge_claim(project_id,concept_id,statement,conditions_json,claim_hash,
                  relation,conflict_group,review_status) VALUES(?,?,?,?,?,?,?,?)
                """,
                    project,
                    concept,
                    c.quote(),
                    encode(Map.of("scope", c.scope(), "facet", c.facet())),
                    digest,
                    m.relation(),
                    m.group(),
                    m.review());
            long claim =
                    db.queryForObject(
                            "SELECT id FROM knowledge_claim WHERE concept_id=? AND claim_hash=?",
                            Long.class,
                            concept,
                            digest);
            for (var s : m.sources())
                db.update(
                        """
                INSERT INTO claim_source(claim_id,chunk_id,start_offset,end_offset,excerpt) VALUES(?,?,?,?,?)
                """,
                        claim,
                        s.chunkId(),
                        s.item().start(),
                        s.item().end(),
                        s.item().quote());
        }
        sync.enqueue(project, 0, "KNOWLEDGE");
    }

    public List<Claim> claims(long project) {
        var claims = new LinkedHashMap<Long, Claim>();
        db.query(
                """
            SELECT k.*,n.name,s.chunk_id,s.start_offset,s.end_offset,s.excerpt,d.filename,c.seq,
                   c.heading_path,c.page_start,c.paragraph_no,c.content_hash
            FROM knowledge_claim k JOIN knowledge_concept n ON n.id=k.concept_id
            JOIN claim_source s ON s.claim_id=k.id JOIN document_chunk c ON c.id=s.chunk_id AND c.project_id=k.project_id
            JOIN document d ON d.id=c.document_id JOIN project p ON p.id=k.project_id
            WHERE k.project_id=? AND p.deleted_at IS NULL ORDER BY k.id,s.id
            """,
                rs -> {
                    long id = rs.getLong("id");
                    if (!claims.containsKey(id)) {
                        try {
                            var scope =
                                    json.readTree(rs.getString("conditions_json"))
                                            .path("scope")
                                            .asText();
                            claims.put(
                                    id,
                                    new Claim(
                                            id,
                                            rs.getLong("concept_id"),
                                            rs.getString("name"),
                                            scope,
                                            rs.getString("statement"),
                                            rs.getString("relation"),
                                            rs.getString("review_status"),
                                            rs.getString("conflict_group"),
                                            new ArrayList<>()));
                        } catch (JsonProcessingException e) {
                            throw new IllegalStateException(e);
                        }
                    }
                    var chunk =
                            new Chunk(
                                    rs.getInt("seq"),
                                    rs.getString("heading_path"),
                                    rs.getObject("page_start", Integer.class),
                                    rs.getInt("paragraph_no"),
                                    "");
                    claims.get(id)
                            .sources()
                            .add(
                                    new Evidence(
                                            rs.getLong("chunk_id"),
                                            chunk.seq(),
                                            rs.getString("filename"),
                                            StudyPack.locate(chunk),
                                            HexFormat.of().formatHex(rs.getBytes("content_hash")),
                                            rs.getInt("start_offset"),
                                            rs.getInt("end_offset"),
                                            rs.getString("excerpt")));
                },
                project);
        return List.copyOf(claims.values());
    }
}
