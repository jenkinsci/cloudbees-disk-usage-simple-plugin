package com.cloudbees.simplediskusage;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.FileTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@WithJenkins
class UsageComputationTest {

    private JenkinsRule j;

    @BeforeEach
    void setUp(JenkinsRule rule) {
        j = rule;
    }

    @Test
    void compute() throws Exception {
        final AtomicBoolean notified = new AtomicBoolean(false);
        final AtomicLong testUsage = new AtomicLong(0);
        final AtomicLong testCount = new AtomicLong(0);

        final UsageComputation uc = new UsageComputation(List.of(Paths.get(".")));
        uc.addListener(Paths.get("."), (dir, usage, count) -> {
            notified.set(true);
            testUsage.set(usage);
            testCount.set(count);
        });
        uc.compute();

        assertTrue(notified.get());
        assertTrue(testUsage.get() >  0);
        assertTrue(testCount.get() > 0);
    }

    @Test
    void subtreeObserverReceivesAggregatedSizesCountsAndMaxLastModified(@TempDir Path tempDir) throws Exception {
        Path subA = Files.createDirectories(tempDir.resolve("a"));
        Path subB = Files.createDirectories(tempDir.resolve("a/b"));
        Path file1 = subA.resolve("one.bin");
        Path file2 = subB.resolve("two.bin");
        Files.write(file1, new byte[100]);
        Files.write(file2, new byte[250]);

        long olderMillis = 1_700_000_000_000L;
        long newerMillis = 1_750_000_000_000L;
        Files.setLastModifiedTime(file1, FileTime.fromMillis(olderMillis));
        Files.setLastModifiedTime(file2, FileTime.fromMillis(newerMillis));
        Files.setLastModifiedTime(subB, FileTime.fromMillis(olderMillis));
        Files.setLastModifiedTime(subA, FileTime.fromMillis(olderMillis));
        Files.setLastModifiedTime(tempDir, FileTime.fromMillis(olderMillis));

        Map<Path, long[]> dirs = new HashMap<>();
        Map<Path, long[]> files = new HashMap<>();
        AtomicLong listenerBytes = new AtomicLong(-1L);
        AtomicLong listenerCount = new AtomicLong(-1L);

        UsageComputation uc = new UsageComputation(List.of(tempDir));
        uc.addListener(tempDir, (dir, usage, count) -> {
            listenerBytes.set(usage);
            listenerCount.set(count);
        });
        uc.setSubtreeObserver(new UsageComputation.SubtreeObserver() {
            @Override
            public void onDirectoryCompleted(Path dir, long usageBytes, long fileCount, long lastModifiedMillis) {
                dirs.put(dir.toAbsolutePath().normalize(), new long[] {usageBytes, fileCount, lastModifiedMillis});
            }

            @Override
            public void onFileVisited(Path file, long sizeBytes, long lastModifiedMillis) {
                files.put(file.toAbsolutePath().normalize(), new long[] {sizeBytes, lastModifiedMillis});
            }
        });
        uc.compute();

        assertEquals(350L, listenerBytes.get());
        assertEquals(2L, listenerCount.get());

        long[] bStats = dirs.get(subB.toAbsolutePath().normalize());
        assertNotNull(bStats);
        assertEquals(250L, bStats[0]);
        assertEquals(1L, bStats[1]);
        assertEquals(newerMillis, bStats[2]);

        long[] aStats = dirs.get(subA.toAbsolutePath().normalize());
        assertNotNull(aStats);
        assertEquals(350L, aStats[0]);
        assertEquals(2L, aStats[1]);
        assertEquals(newerMillis, aStats[2]);

        long[] rootStats = dirs.get(tempDir.toAbsolutePath().normalize());
        assertNotNull(rootStats);
        assertEquals(350L, rootStats[0]);
        assertEquals(2L, rootStats[1]);
        assertEquals(newerMillis, rootStats[2]);

        long[] f1Stats = files.get(file1.toAbsolutePath().normalize());
        assertNotNull(f1Stats);
        assertEquals(100L, f1Stats[0]);
        assertEquals(olderMillis, f1Stats[1]);

        long[] f2Stats = files.get(file2.toAbsolutePath().normalize());
        assertNotNull(f2Stats);
        assertEquals(250L, f2Stats[0]);
        assertEquals(newerMillis, f2Stats[1]);
    }
}