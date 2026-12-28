package com.laiken.orders;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.*;

/** One private, exclusively locked directory per instance. Replace whole records atomically. */
final class JobStore implements AutoCloseable {
    private final Path root;
    private final ObjectMapper json;
    private final FileChannel lockFile;
    private final FileLock lock;

    JobStore(String directory, ObjectMapper json) throws IOException {
        root = Files.createDirectories(Path.of(directory).toAbsolutePath().resolve("jobs-v1"));
        if (root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
        }
        this.json = json;
        this.lockFile = FileChannel.open(root.resolve(".lock"), CREATE, WRITE);
        try {
            lock = lockFile.tryLock();
            if (lock == null) throw new IOException("Job directory already in use.");
            try (var pending = Files.newDirectoryStream(root, "*.part")) {
                for (Path path : pending) Files.deleteIfExists(path);
            }
        } catch (IOException | RuntimeException ex) {
            lockFile.close();
            throw ex;
        }
    }

    List<String> ids() throws IOException {
        try (var files = Files.list(root)) {
            return files.map(path -> path.getFileName().toString())
                    .filter(name -> name.matches("[0-9a-f-]{36}[.]job"))
                    .map(name -> name.substring(0, 36)).toList();
        }
    }

    JobService.Row read(String id) {
        try {
            return json.readValue(Files.readAllBytes(root.resolve(id + ".job")), JobService.Row.class);
        } catch (IOException ex) {
            throw failure();
        }
    }

    void write(JobService.Row row) {
        String id = row.meta().id();
        Path target = root.resolve(id + ".job");
        Path partial = root.resolve(id + ".part");
        try {
            ByteBuffer bytes = ByteBuffer.wrap(json.writeValueAsBytes(row));
            try (var file = FileChannel.open(partial, CREATE, WRITE, TRUNCATE_EXISTING)) {
                while (bytes.hasRemaining()) file.write(bytes);
                file.force(true);
            }
            Files.move(partial, target, ATOMIC_MOVE, REPLACE_EXISTING);
        } catch (IOException ex) {
            throw failure();
        }
    }

    void delete(String id) {
        try {
            Files.deleteIfExists(root.resolve(id + ".job"));
        } catch (IOException ex) {
            throw failure();
        }
    }

    private static ApiException failure() {
        return new ApiException(503, "JOB_STORAGE", "无法读写任务存储，请联系管理员。");
    }

    @Override
    public void close() throws IOException {
        try (lockFile) {
            lock.release();
        }
    }
}
