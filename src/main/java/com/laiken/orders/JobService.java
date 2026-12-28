package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Serialization under this instance's monitor only covers the ledger, never inference. */
@Service
class JobService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(JobService.class);
    private static final int MAX_PENDING = 16;
    private static final int MAX_HISTORY = 2000;
    private static final int RETAIN_HOURS = 24;
    enum Status { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }
    record Owner(String tenant, String operator) {}
    record ErrorInfo(String code, String message) {}
    record View(String id, Status status, String createdAt, RecognitionService.Result result, ErrorInfo error) {}
    record Meta(String id, Owner owner, String keyHash, String digest, String targetHash,
                long created, Status status, long finished) {
        Meta transition(Status state) {
            long completed = state == Status.RUNNING ? 0 : System.currentTimeMillis();
            return new Meta(id, owner, keyHash, digest, targetHash, created, state, completed);
        }
    }
    record Row(Meta meta, RecognitionInput input, RecognitionService.Result result, ErrorInfo error) {
        View view() {
            return new View(meta.id(), meta.status(), Instant.ofEpochMilli(meta.created()).toString(), result, error);
        }
    }

    private final Map<String, Meta> index = new HashMap<>();
    private final RecognitionService recognition;
    private final OrderSettings settings;
    private final JobStore store;
    private final String targetHash;
    private final ExecutorService workers;
    private final ScheduledExecutorService cleaner;

    JobService(ObjectMapper json, RecognitionService recognition, OrderSettings settings,
               @Value("${ORDER_BRIDGE_TOKEN:}") String token,
               @Value("${ORDER_JOB_DIR:}") String directory) throws IOException {
        this.recognition = recognition;
        this.settings = settings;
        targetHash = hash(settings.activeMode(), settings.endpoint(), settings.model());
        if (token.isBlank() && directory.isBlank()) {
            store = null;
            workers = null;
            cleaner = null;
            return;
        }
        if (directory.isBlank() || token.length() < 32 || token.isBlank() || token.equals(settings.apiKey())
                || token.equals(settings.serviceToken()) || !token.matches("[!-~]+")) {
            throw new IllegalArgumentException("Set ORDER_JOB_DIR and a distinct 32+ character ORDER_BRIDGE_TOKEN.");
        }
        store = new JobStore(directory, json);
        workers = Executors.newFixedThreadPool(settings.concurrency(), Thread.ofPlatform()
                .name("recognition-worker-", 0).daemon(true).factory());
        cleaner = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon(true).factory());
        try {
            recover();
            cleaner.scheduleWithFixedDelay(this::expire, 1, 1, TimeUnit.MINUTES);
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    boolean enabled() { return store != null; }

    synchronized View submit(Owner owner, String key, RecognitionInput input) {
        if ("unconfigured".equals(settings.activeMode())) {
            throw new ApiException(503, "CONFIGURATION_ERROR", "识别服务配置不完整。");
        }
        expire();
        String keyHash = hash(key);
        String digest = fingerprint(input);
        int count = 0;
        for (var meta : index.values()) {
            if (meta.owner().equals(owner) && meta.keyHash().equals(keyHash)) {
                if (!meta.digest().equals(digest)) {
                    throw new ApiException(409, "KEY_CONFLICT", "该幂等键已用于其他内容。");
                }
                return store.read(meta.id()).view();
            }
            if (meta.finished() == 0) count++;
        }
        if (count >= MAX_PENDING || index.size() >= MAX_HISTORY || workers.isShutdown()) {
            throw new ApiException(429, "JOBS_FULL", "任务容量已满，请稍后重试。");
        }
        var id = UUID.randomUUID().toString();
        var meta = new Meta(id, owner, keyHash, digest, targetHash, System.currentTimeMillis(), Status.QUEUED, 0);
        var row = save(new Row(meta, input, null, null));
        workers.execute(() -> run(id));
        return row.view();
    }

    synchronized View get(Owner owner, String id) {
        require(owner, id);
        return store.read(id).view();
    }

    synchronized View cancel(Owner owner, String id) {
        var meta = require(owner, id);
        if (meta.status() == Status.CANCELLED) return store.read(id).view();
        if (meta.status() != Status.QUEUED) {
            throw new ApiException(409, "NOT_QUEUED", "只能取消等待中的任务。");
        }
        return save(new Row(meta.transition(Status.CANCELLED), null, null, null)).view();
    }

    private Meta require(Owner owner, String id) {
        var meta = index.get(id);
        if (meta == null || !meta.owner().equals(owner) || expired(meta)) throw missing();
        return meta;
    }

    static ApiException missing() {
        return new ApiException(404, "JOB_NOT_FOUND", "任务不存在或已过期。");
    }

    private synchronized void recover() throws IOException {
        var queued = new ArrayList<Meta>();
        for (String id : store.ids()) {
            Meta meta = store.read(id).meta();
            if (!id.equals(meta.id())) throw new IOException("Invalid ledger record.");
            index.put(id, meta);
            if (meta.finished() != 0) continue;
            // A provider may already have charged a RUNNING job. Never replay it blindly.
            if (meta.status() != Status.QUEUED || !targetHash.equals(meta.targetHash())
                    || Instant.ofEpochMilli(meta.created()).isBefore(Instant.now().minus(RETAIN_HOURS, ChronoUnit.HOURS))) {
                finishFailure(meta, "INTERRUPTED", "上次处理被中断或配置已变更，请核对后决定是否重新提交。");
            } else {
                queued.add(meta);
            }
        }
        expire();
        queued.stream().sorted(Comparator.comparingLong(Meta::created))
                .forEach(meta -> workers.execute(() -> run(meta.id())));
    }

    private synchronized Row claim(String id) {
        var meta = index.get(id);
        if (meta == null || meta.status() != Status.QUEUED) return null;
        Row queued = store.read(id);
        save(new Row(meta.transition(Status.RUNNING), null, null, null));
        return queued;
    }

    private void run(String id) {
        try {
            var row = claim(id);
            if (row == null) return;
            try {
                var result = recognition.background(id, row.meta().owner().tenant(), row.input());
                save(new Row(row.meta().transition(Status.SUCCEEDED), null, result, null));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                finishFailure(row.meta(), "INTERRUPTED", "处理已中断。");
            } catch (ApiException e) {
                finishFailure(row.meta(), e.code, e.getMessage());
            } catch (RuntimeException e) {
                log.warn("jobId={} failureType={}", id, e.getClass().getSimpleName());
                finishFailure(row.meta(), "PROCESSING_ERROR", "识别失败，请凭任务编号联系管理员。");
            }
        } catch (ApiException e) {
            log.error("jobId={} errorCode={} action=check_storage", id, e.code);
        }
    }

    private void finishFailure(Meta meta, String code, String message) {
        save(new Row(meta.transition(Status.FAILED), null, null, new ErrorInfo(code, message)));
    }

    private synchronized Row save(Row row) {
        store.write(row);
        index.put(row.meta().id(), row.meta());
        return row;
    }

    private boolean expired(Meta meta) {
        return meta.finished() > 0 && meta.finished() <= System.currentTimeMillis() - TimeUnit.HOURS.toMillis(RETAIN_HOURS);
    }

    private synchronized void expire() {
        var it = index.values().iterator();
        while (it.hasNext()) {
            var meta = it.next();
            if (!expired(meta)) continue;
            try {
                store.delete(meta.id());
                it.remove();
            } catch (ApiException ex) {
                log.error("jobId={} errorCode={} action=check_expiry", meta.id(), ex.code);
            }
        }
    }

    private static String fingerprint(RecognitionInput input) {
        String[] parts = new String[input.files().size() + 1];
        parts[0] = hash(input.text());
        int i = 1;
        for (var file : input.files()) {
            parts[i++] = hash(file.name(), HexFormat.of().formatHex(sha256().digest(file.bytes())));
        }
        return hash(parts);
    }

    private static String hash(String... parts) {
        return HexFormat.of().formatHex(sha256().digest(String.join("\0", parts).getBytes(UTF_8)));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @PreDestroy
    @Override
    public void close() throws IOException {
        if (store == null) return;
        cleaner.shutdownNow();
        workers.shutdown();
        try {
            if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
                workers.shutdownNow();
                workers.awaitTermination(3, TimeUnit.SECONDS);
            }
            cleaner.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
        if (workers.isTerminated() && cleaner.isTerminated()) store.close();
    }
}
