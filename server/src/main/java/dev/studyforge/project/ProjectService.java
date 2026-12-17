package dev.studyforge.project;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import dev.studyforge.generation.Plan;
import dev.studyforge.task.Tasks;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
class ProjectService {
    private final ProjectMapper projects;
    private final NamedParameterJdbcTemplate db;
    private final Tasks tasks;
    private final ObjectJournal journal;
    private final dev.studyforge.retrieval.IndexSync sync;

    // Always scope the SQL itself, including the count and the deletion.
    private LambdaQueryWrapper<Project> visible(long owner) {
        return Wrappers.<Project>lambdaQuery()
                .eq(Project::getUserId, owner)
                .isNull(Project::getDeletedAt);
    }

    @Transactional
    Project create(long owner, String title, String goal, Project.Options options) {
        Project project = new Project();
        project.setUserId(owner);
        project.setTitle(title.strip());
        project.setGoal(goal.strip());
        project.setOptions(options);
        projects.insert(project);
        return get(owner, project.getId());
    }

    Project get(long owner, long id) {
        Project project = projects.selectOne(visible(owner).eq(Project::getId, id));
        if (project == null) throw missing();
        return project;
    }

    record Counts(int requested, int delivered) {}

    record ProjectPage(List<Project> items, long total, Map<Long, Counts> counts) {}

    // Only load the current page and version. Counting all revisions inflates regenerated projects.
    Map<Long, Counts> counts(long owner, List<Project> rows) {
        var ids =
                rows.stream()
                        .filter(p -> !"DRAFT".equals(p.getStatus()))
                        .map(Project::getId)
                        .toList();
        Map<Long, Counts> counts = new HashMap<>();
        if (!ids.isEmpty())
            db.query(
                    """
            SELECT p.id,p.plan_json,
              (SELECT COUNT(*) FROM artifact a WHERE a.project_id=p.id AND a.plan_version=p.plan_version
                AND a.kind='QUESTION' AND a.status='ACCEPTED') AS delivered
            FROM project p WHERE p.user_id=:owner AND p.deleted_at IS NULL AND p.id IN (:ids)
            """,
                    Map.of("owner", owner, "ids", ids),
                    rs -> {
                        var plan = Plan.read(rs.getString("plan_json"));
                        if (plan != null)
                            counts.put(
                                    rs.getLong("id"),
                                    new Counts(
                                            plan.chapters().stream()
                                                    .mapToInt(Plan.Chapter::questions)
                                                    .sum(),
                                            rs.getInt("delivered")));
                    });
        return counts;
    }

    @Transactional(readOnly = true)
    ProjectPage page(long owner, int page, int size) {
        long total = projects.selectCount(visible(owner));
        long offset = (page - 1L) * size;
        List<Project> rows =
                offset >= total
                        ? List.of()
                        : projects.selectList(
                                visible(owner)
                                        .orderByDesc(Project::getUpdatedAt, Project::getId)
                                        .last("LIMIT " + size + " OFFSET " + offset));
        return new ProjectPage(rows, total, counts(owner, rows));
    }

    @Transactional
    void delete(long owner, long id) {
        int changed =
                projects.update(
                        null,
                        Wrappers.<Project>lambdaUpdate()
                                .eq(Project::getUserId, owner)
                                .eq(Project::getId, id)
                                .isNull(Project::getDeletedAt)
                                .set(Project::getDeletedAt, LocalDateTime.now(ZoneOffset.UTC))
                                .setSql("lock_version = lock_version + 1"));
        if (changed == 0) throw missing();
        tasks.cancelPending(id);
        db.update("DELETE FROM review_checkpoint WHERE project_id=:project", Map.of("project", id));
        journal.deleted(id);
        sync.enqueue(id, 0, "PURGE");
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
    }
}
