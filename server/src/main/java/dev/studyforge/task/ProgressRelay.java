package dev.studyforge.task;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
class ProgressRelay {
    private final ProgressStreams streams;
    private final StringRedisTemplate redis;
    private final String channel;
    private final String origin = UUID.randomUUID() + ":";
    private RedisMessageListenerContainer listener;

    ProgressRelay(
            ProgressStreams streams,
            StringRedisTemplate redis,
            @Value("${studyforge.jobs.namespace}") String namespace,
            @Value("${studyforge.jobs.transport}") String transport) {
        this.streams = streams;
        this.redis = "rocket".equals(transport) ? redis : null;
        channel = namespace + ":progress";
    }

    @TransactionalEventListener
    void committed(TaskRecovery.Changed event) {
        streams.refresh(event.project());
        if (redis != null)
            Thread.startVirtualThread(
                    () -> {
                        try {
                            redis.convertAndSend(channel, origin + event.project());
                        } catch (RuntimeException offline) {
                            log.debug("Progress broadcast unavailable, reconciling locally");
                        }
                    });
    }

    // Retry initial subscription without making application startup depend on Pub/Sub.
    @Scheduled(fixedDelay = 15000)
    synchronized void connect() {
        if (redis == null || listener != null) return;
        var container = new RedisMessageListenerContainer();
        try {
            container.setConnectionFactory(redis.getRequiredConnectionFactory());
            container.setTaskExecutor(task -> Thread.startVirtualThread(task));
            container.addMessageListener(
                    (message, pattern) ->
                            receive(new String(message.getBody(), StandardCharsets.UTF_8)),
                    new ChannelTopic(channel));
            container.afterPropertiesSet();
            container.start();
            listener = container;
        } catch (Exception offline) {
            close(container);
            log.warn("Progress subscription unavailable, retrying");
        }
    }

    void receive(String value) {
        if (value.startsWith(origin)
                || value.length() > 56
                || value.length() < 38
                || value.charAt(36) != ':') return;
        try {
            long id = Long.parseLong(value.substring(37));
            if (id > 0) streams.refresh(id);
        } catch (NumberFormatException ignored) {
            /* Never trust a remote snapshot or payload. */
        }
    }

    @PreDestroy
    synchronized void stop() {
        if (listener != null) close(listener);
    }

    private static void close(RedisMessageListenerContainer container) {
        try {
            container.destroy();
        } catch (Exception ex) {
            log.debug("Progress subscription already closed");
        }
    }
}
