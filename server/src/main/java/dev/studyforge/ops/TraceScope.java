package dev.studyforge.ops;

import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * Server-generated correlation only. Do not carry cookies, usernames or arbitrary headers across
 * threads.
 */
public final class TraceScope implements AutoCloseable {
    private final Map<String, String> previous = MDC.getCopyOfContextMap();

    private TraceScope(String trace) {
        MDC.clear();
        MDC.put("traceId", trace);
    }

    public static String fresh() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String id() {
        return MDC.get("traceId");
    }

    public static TraceScope request() {
        return new TraceScope(fresh());
    }

    public static TraceScope task(String trace, long project, long task, String phase) {
        var scope = new TraceScope(trace == null ? fresh() : trace);
        MDC.put("projectId", Long.toString(project));
        MDC.put("taskId", Long.toString(task));
        MDC.put("phase", phase);
        return scope;
    }

    @Override
    public void close() {
        if (previous == null) MDC.clear();
        else MDC.setContextMap(previous);
    }
}
