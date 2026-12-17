package dev.studyforge.infrastructure;

import io.minio.*;
import java.io.ByteArrayInputStream;
import java.util.concurrent.Callable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@Slf4j
class MinioStore implements ObjectStore {
    private final MinioClient client;
    private final String bucket;
    private volatile boolean ready;

    MinioStore(
            @Value("${studyforge.minio.endpoint}") String endpoint,
            @Value("${studyforge.minio.access-key}") String access,
            @Value("${studyforge.minio.secret-key}") String secret,
            @Value("${studyforge.minio.bucket}") String bucket) {
        this.bucket = bucket;
        client =
                secret.isBlank()
                        ? null
                        : MinioClient.builder()
                                .endpoint(endpoint)
                                .credentials(access, secret)
                                .build();
        if (client != null) client.setTimeout(4000, 20000, 20000);
    }

    private synchronized void ensureBucket() throws Exception {
        if (ready) return;
        if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
        ready = true;
    }

    @Override
    public boolean ready() throws Exception {
        if (client == null) return false;
        if (!ready) {
            ensureBucket();
            return true;
        }
        if (client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) return true;
        ready = false;
        return false;
    }

    private <T> T call(Callable<T> request) {
        if (client == null)
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "请先配置 MinIO 凭据");
        try {
            return request.call();
        } catch (Exception e) {
            log.warn("MinIO operation failed ({})", e.getClass().getSimpleName());
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "对象存储不可用，请检查 MinIO 服务和配置", e);
        }
    }

    public void put(String key, byte[] bytes, String type) {
        call(
                () -> {
                    ensureBucket();
                    return client.putObject(
                            PutObjectArgs.builder()
                                    .bucket(bucket)
                                    .object(key)
                                    .contentType(type)
                                    .stream(new ByteArrayInputStream(bytes), bytes.length, -1)
                                    .build());
                });
    }

    public byte[] get(String key) {
        return call(
                () -> {
                    try (var stream =
                            client.getObject(
                                    GetObjectArgs.builder().bucket(bucket).object(key).build())) {
                        return stream.readAllBytes();
                    }
                });
    }

    public void remove(String key) {
        call(
                () -> {
                    client.removeObject(
                            RemoveObjectArgs.builder().bucket(bucket).object(key).build());
                    return null;
                });
    }
}
