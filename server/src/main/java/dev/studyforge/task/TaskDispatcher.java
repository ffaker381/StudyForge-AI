package dev.studyforge.task;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.infrastructure.DeliveryProbe;
import dev.studyforge.ops.ForgeMetrics;
import dev.studyforge.ops.TraceScope;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.*;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.common.consumer.ConsumeFromWhere;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageQueue;
import org.apache.rocketmq.remoting.protocol.ResponseCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@EnableScheduling
class TaskDispatcher implements DeliveryProbe {
    private final DispatchStore store;
    private final TaskWorker worker;
    private final RateLimit limit;
    private final ObjectMapper json;
    private final String topic;
    private final ForgeMetrics metrics;
    private final DefaultMQProducer producer;
    private final DefaultMQPushConsumer consumer;

    TaskDispatcher(
            DispatchStore store,
            TaskWorker worker,
            RateLimit limit,
            ObjectMapper json,
            ForgeMetrics metrics,
            @Value("${studyforge.jobs.transport}") String transport,
            @Value("${studyforge.jobs.namespace}") String namespace,
            @Value("${studyforge.jobs.namesrv}") String namesrv) {
        this.store = store;
        this.worker = worker;
        this.limit = limit;
        this.json = json;
        this.metrics = metrics;
        topic = namespace + "_Tasks";
        if ("local".equals(transport)) {
            producer = null;
            consumer = null;
            return;
        }
        if (!"rocket".equals(transport))
            throw new IllegalArgumentException("Unknown task transport");
        producer = new DefaultMQProducer(namespace + "_Producer");
        producer.setNamesrvAddr(namesrv);
        producer.setInstanceName("producer_" + UUID.randomUUID());
        producer.setVipChannelEnabled(false);
        producer.setRetryTimesWhenSendFailed(0);
        consumer = new DefaultMQPushConsumer(namespace + "_Worker");
        consumer.setNamesrvAddr(namesrv);
        consumer.setInstanceName("worker_" + UUID.randomUUID());
        consumer.setVipChannelEnabled(false);
        consumer.setConsumeFromWhere(ConsumeFromWhere.CONSUME_FROM_FIRST_OFFSET);
        consumer.setPollNameServerInterval(3000);
        consumer.setHeartbeatBrokerInterval(5000);
        consumer.setConsumeThreadMin(2);
        consumer.setConsumeThreadMax(4);
        consumer.setPullThresholdForQueue(32);
    }

    @PostConstruct
    void start() throws Exception {
        if (producer == null) return;
        producer.start();
        consumer.subscribe(topic, "*");
        consumer.registerMessageListener(
                (MessageListenerConcurrently)
                        (messages, context) -> {
                            for (var message : messages) {
                                if (!receive(message.getBody()))
                                    return ConsumeConcurrentlyStatus.RECONSUME_LATER;
                            }
                            return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
                        });
        consumer.start();
    }

    // Invalid envelopes can never improve on redelivery. ACK only after durable quarantine.
    boolean receive(byte[] body) {
        byte[] payload = body == null ? new byte[0] : body;
        try {
            Tasks.Message message;
            try {
                var value =
                        json.reader()
                                .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                                .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                                .readTree(payload);
                if (value == null
                        || !value.isObject()
                        || value.size() != 2
                        || !value.path("id").isIntegralNumber()
                        || !value.path("id").canConvertToLong()
                        || value.path("id").longValue() < 1
                        || !value.path("version").isIntegralNumber()
                        || !value.path("version").canConvertToInt()
                        || value.path("version").intValue() < 0)
                    return quarantine(payload, "INVALID_ENVELOPE");
                message =
                        new Tasks.Message(
                                value.get("id").longValue(), value.get("version").intValue());
            } catch (IOException malformed) {
                return quarantine(payload, "INVALID_JSON");
            }
            worker.submit(message);
            return true;
        } catch (RuntimeException transientError) {
            metrics.incident("delivery");
            log.warn("delivery deferred type={}", transientError.getClass().getSimpleName());
            return false;
        }
    }

    private boolean quarantine(byte[] payload, String reason) {
        store.reject(payload, reason);
        metrics.incident("poison");
        log.warn("message quarantined reason={}", reason);
        return true;
    }

    @Scheduled(fixedDelayString = "${studyforge.jobs.poll-ms:350}")
    void dispatch() {
        for (var ready : store.due()) {
            var job = ready.message();
            boolean reserved = false;
            try {
                reserved = store.reserve(job.id());
                if (!reserved) continue;
                if (producer == null) {
                    worker.submit(job);
                } else {
                    if (!limit.allow(ready.owner())) {
                        store.dispatched(job.id(), "RATE_LIMITED");
                        continue;
                    }
                    var message = new Message(topic, json.writeValueAsBytes(job));
                    if (producer.send(message, 2000).getSendStatus() != SendStatus.SEND_OK)
                        throw new IllegalStateException("Broker did not confirm task");
                }
                store.dispatched(job.id(), "SENT");
            } catch (Exception ex) {
                metrics.incident("dispatch");
                if (reserved) {
                    try {
                        store.dispatched(job.id(), "DISPATCH_ERROR");
                    } catch (RuntimeException failedUpdate) {
                        // The reservation expires automatically if this write fails.
                        log.warn(
                                "dispatch reset failed task={} type={}",
                                job.id(),
                                failedUpdate.getClass().getSimpleName());
                    }
                }
                try (var scope =
                        TraceScope.task(ready.trace(), ready.project(), job.id(), ready.phase())) {
                    log.warn("dispatch failed type={} next=retry", ex.getClass().getSimpleName());
                }
                // Avoid multiplying broker or Redis timeouts across a batch.
                if (producer != null
                        && (ex
                                        instanceof
                                        org.springframework.data.redis
                                                .RedisConnectionFailureException
                                || ex instanceof QueryTimeoutException
                                || ex instanceof MQClientException)) break;
            }
        }
    }

    @Override
    public boolean reachable() throws Exception {
        if (producer == null) return true;
        if (!limit.reachable()) return false;
        // A cached route alone survives a broker outage. Ask the broker for a read-only offset.
        List<MessageQueue> routes;
        try {
            routes = producer.fetchPublishMessageQueues(topic);
        } catch (MQClientException missing) {
            // On a new auto-create broker the business topic is created by its first send.
            if (!(missing.getCause() instanceof MQClientException cause)
                    || cause.getResponseCode() != ResponseCode.TOPIC_NOT_EXIST) throw missing;
            routes = producer.fetchPublishMessageQueues(producer.getCreateTopicKey());
        }
        return !routes.isEmpty() && producer.maxOffset(routes.getFirst()) >= 0;
    }

    @PreDestroy
    void stop() {
        if (consumer != null) consumer.shutdown();
        if (producer != null) producer.shutdown();
    }
}
