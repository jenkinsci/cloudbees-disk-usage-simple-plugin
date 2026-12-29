package com.cloudbees.simplediskusage;

import hudson.FilePath;
import jenkins.model.Jenkins;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Compute disk usage of a list of paths. Results are published using
 * listeners registered for interesting paths, so we only walk the disk once.
 *
 * The walker process is throttled to prevent IO starvation for other Jenkins
 * tasks.
 */
public class UsageComputation {
    private static final FilePath CHECK_FILE= new FilePath(Jenkins.get().getRootPath(), "simpleDiskUsageCheck");

    public interface CompletionListener {
        void onCompleted(Path dir, long usage, long count);
    }

    /**
     * Optional observer notified for every visited directory and file during the single walk.
     * Lets callers collect subdirectory breakdowns without performing a second filesystem scan.
     */
    public interface SubtreeObserver {
        void onDirectoryCompleted(Path dir, long usageBytes, long fileCount, long lastModifiedMillis);

        default void onFileVisited(Path file, long sizeBytes, long lastModifiedMillis) {}
    }

    private final Map<Path, CompletionListener> listenerMap;
    private final List<Path> pathsToScan;
    private SubtreeObserver subtreeObserver;

    public UsageComputation(List<Path> pathsToScan) {
        this.pathsToScan = pathsToScan;
        this.listenerMap = new HashMap<>();
    }

    public void setSubtreeObserver(SubtreeObserver subtreeObserver) {
        this.subtreeObserver = subtreeObserver;
    }

    public void addListener(Path path, CompletionListener listener) {
        listenerMap.put(path.toAbsolutePath(), listener);
    }

    public int getItemsCount() {
        return listenerMap.size();
    }

    public void compute() throws IOException {
        for (Path path : pathsToScan) {
            computeUsage(path.toAbsolutePath());
        }
    }

    public void computeFS() {
        // setting the disk space usage for the entire FS        
        for (Path path : pathsToScan) {
            try {
                Path dir = path.toAbsolutePath();
                long pathDiskUsage = jenkinsFSUsage();
                CompletionListener listener = listenerMap.get(dir);
                if (listener != null) {
                    listener.onCompleted(dir, pathDiskUsage, 0L);
                }
            }
            catch (Exception e){
                logger.log(Level.WARNING, "cloudbees-disk-usage-plugin: FS information could not get acquired.");
            }
        }
    }

    protected long jenkinsFSUsage() {
        File rd = Jenkins.get().getRootDir();
        long totalJenkins = rd.getTotalSpace();
        long usableJenkins = rd.getUsableSpace();
        if (usableJenkins <= 0 || totalJenkins <= 0) {
            // information unavailable. pointless to try.
            logger.log(Level.WARNING, "cloudbees-disk-usage-plugin: JENKINS_HOME disk usage information isn't available.");
            return -1;
        }
        return (totalJenkins - usableJenkins);
    }

    protected void computeUsage(Path path) throws IOException {
        // we don't really need AtomicLong here, walking the tree is synchronous, but
        // it's convenient for the operations it provides

        // used to throttle IO
        final AtomicLong chunkStartTime = new AtomicLong(System.currentTimeMillis());

        // used to lock this thread if there's a FS freeze ongoing
        final AtomicLong writableLastCheckTime = new AtomicLong(System.currentTimeMillis());

        final Stack<AtomicLong> computeStack = new Stack<>();
        final Stack<AtomicLong> counterStack = new Stack<>();
        final Stack<AtomicLong> lastModStack = subtreeObserver != null ? new Stack<>() : null;

        computeStack.push(new AtomicLong(0));
        counterStack.push(new AtomicLong(0));
        if (lastModStack != null) {
            lastModStack.push(new AtomicLong(0));
        }
        Files.walkFileTree(path, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                computeStack.push(new AtomicLong(0));
                counterStack.push(new AtomicLong(0));
                if (lastModStack != null) {
                    long mod = attrs != null && attrs.lastModifiedTime() != null
                            ? attrs.lastModifiedTime().toMillis()
                            : 0L;
                    lastModStack.push(new AtomicLong(mod));
                }

                // check every 10 seconds that the process can write a file in JENKINS_HOME
                // this will lock this thread if the filesystem is frozen
                // this is to speed up the FS freeze operation which is otherwise slowed down
                if (System.currentTimeMillis() - writableLastCheckTime.get() > 10000) {
                    writableLastCheckTime.set(System.currentTimeMillis());
                    try {
                        CHECK_FILE.touch(System.currentTimeMillis());
                    } catch (InterruptedException e) {
                        logger.log(Level.WARNING, "Exception while touching the checkfile", e);
                    }
                }

                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                long size = attrs.size();
                computeStack.peek().addAndGet(size);
                counterStack.peek().getAndIncrement();
                if (lastModStack != null) {
                    long mod = attrs.lastModifiedTime() != null
                            ? attrs.lastModifiedTime().toMillis()
                            : 0L;
                    updateMax(lastModStack.peek(), mod);
                    subtreeObserver.onFileVisited(file, size, mod);
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                if (exc != null) {
                    logger.log(Level.WARNING, "Exception thrown while walking {}: {}", new Object[] {dir, exc });
                }

                // throttle the walking process so it only consumes at most half of the available IO bandwidth
                // only pause every 100ms to ensure the walk is efficient anyway
                long runTimeInMillis = System.currentTimeMillis() - chunkStartTime.get();
                if (runTimeInMillis > 100) {
                    try {
                        Thread.sleep(runTimeInMillis);
                        chunkStartTime.set(System.currentTimeMillis());
                    } catch (InterruptedException e) {
                        return FileVisitResult.TERMINATE;
                    }
                }

                long pathDiskUsage = computeStack.pop().get();
                long pathFileCount = counterStack.pop().get();
                long pathLastMod = lastModStack != null ? lastModStack.pop().get() : 0L;
                CompletionListener listener = listenerMap.get(dir);
                if (listener != null) {
                    listener.onCompleted(dir, pathDiskUsage, pathFileCount);
                }
                if (subtreeObserver != null) {
                    subtreeObserver.onDirectoryCompleted(dir, pathDiskUsage, pathFileCount, pathLastMod);
                }

                computeStack.peek().addAndGet(pathDiskUsage);
                counterStack.peek().addAndGet(pathFileCount);
                if (lastModStack != null) {
                    updateMax(lastModStack.peek(), pathLastMod);
                }
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void updateMax(AtomicLong target, long candidate) {
        while (true) {
            long current = target.get();
            if (candidate <= current || target.compareAndSet(current, candidate)) {
                return;
            }
        }
    }

    private static final Logger logger = Logger.getLogger(UsageComputation.class.getName());
}
