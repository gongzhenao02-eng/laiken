package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.laiken.orders.JobService.*;
import static org.junit.jupiter.api.Assertions.*;

class JobRecoveryTest {
    @TempDir Path directory;
    private final ObjectMapper json = new ObjectMapper();
    private final OrderSettings settings = new OrderSettings("live", "browser", "http://127.0.0.1:9999",
            "synthetic", "model", 8, 1);
    private final String token = "synthetic-token-private-job-testing";
    private final Owner owner = new Owner("30","1");
    private final RecognitionInput data = new RecognitionInput("演示", List.of());
    private final AtomicInteger calls = new AtomicInteger();
    private final CountDownLatch entered = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);

    private JobService start() throws IOException {
        var stub = new ModelClient(settings) {
            @Override Draft extract(Source source) {
                calls.incrementAndGet();
                entered.countDown();
                try {
                    if (!release.await(6, TimeUnit.SECONDS)) throw new IllegalStateException();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return new Draft(List.of(), List.of("测试无订购意图"));
            }
        };
        var recognition = new RecognitionService(settings, new ExcelReader(), new ImageReaderService(),
                new DemoExtractor(json), stub, new CatalogService(""));
        return new JobService(json, recognition, settings, token, directory.toString());
    }

    private void success(JobService jobs, String id) throws Exception {
        for (int i = 0; i < 100; i++) {
            if (jobs.get(owner,id).status() == Status.SUCCEEDED) return;
            Thread.sleep(20);
        }
        fail("Task did not complete.");
    }

    @Test
    void oneCallAcrossDuplicateSubmissionRestartAndCancellation() throws Exception {
        String id;
        try (var jobs = start()) {
            id = jobs.submit(owner,"dedup-01",data).id();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertEquals(Status.RUNNING, jobs.get(owner, id).status());
            assertEquals(id, jobs.submit(owner,"dedup-01",data).id());
            assertEquals(409, assertThrows(ApiException.class,() -> jobs.cancel(owner,id)).status);
            var pending = jobs.submit(owner,"dedup-02",data);
            assertEquals(Status.CANCELLED, jobs.cancel(owner,pending.id()).status());
            assertEquals(Status.CANCELLED, jobs.cancel(owner,pending.id()).status());
            release.countDown();
            success(jobs, id);
        }
        try (var jobs = start()) {
            assertEquals(id, jobs.submit(owner, "dedup-01", data).id());
            assertEquals(Status.CANCELLED, jobs.submit(owner, "dedup-02", data).status());
            assertEquals(1,calls.get());
        }
    }

    @Test
    void restartResumesQueuedOnlyAndExpiresOldResult() throws Exception {
        String done;
        String interrupted = UUID.randomUUID().toString();
        String pending = UUID.randomUUID().toString();
        release.countDown();
        try (var jobs = start()) {
            done = jobs.submit(owner,"first-key",data).id();
            success(jobs,done);
        }
        try (var store = new JobStore(directory.toString(), json)) {
            var first = store.read(done);
            var meta = first.meta();
            store.write(new Row(new Meta(done,owner,"k","d",meta.targetHash(),
                    1,Status.SUCCEEDED,2),null,first.result(),null));
            store.write(new Row(new Meta(interrupted,owner,"r","d",meta.targetHash(),
                    meta.created(),Status.RUNNING,0),null,null,null));
            store.write(new Row(new Meta(pending,owner,"q","d",meta.targetHash(),
                    meta.created(),Status.QUEUED,0),data,null,null));
        }
        try (var jobs = start()) {
            assertEquals("INTERRUPTED", jobs.get(owner,interrupted).error().code());
            assertFalse(Files.exists(directory.resolve("jobs-v1/" + done + ".job")));
            success(jobs,pending);
            assertEquals(2,calls.get());
        }
    }

    @Test
    void oneOwnerProcessPerDirectory() throws Exception {
        try (var store = new JobStore(directory.toString(), json)) {
            assertThrows(java.nio.channels.OverlappingFileLockException.class,
                    () -> new JobStore(directory.toString(), json));
        }
    }

    @Test
    void refusesSharedSecretsAndIncompleteConfig() {
        var same = new OrderSettings("demo",token,"","","",8,1);
        assertThrows(IllegalArgumentException.class, () -> new JobService(json,null,same,token,directory.toString()));
        assertThrows(IllegalArgumentException.class, () -> new JobService(json,null,settings,token,""));
        assertThrows(IllegalArgumentException.class, () -> new JobService(json,null,settings,"",directory.toString()));
    }
}
