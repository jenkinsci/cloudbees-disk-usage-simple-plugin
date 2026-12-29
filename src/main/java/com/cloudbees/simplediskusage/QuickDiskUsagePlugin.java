/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2015, CloudBees, Inc.
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 * THE SOFTWARE.
 */
package com.cloudbees.simplediskusage;

import hudson.*;
import hudson.init.InitMilestone;
import hudson.model.Api;
import hudson.model.Job;
import hudson.model.ModelObject;
import hudson.model.TopLevelItem;
import hudson.security.ACL;
import hudson.security.ACLContext;
import hudson.util.NamingThreadFactory;
import jenkins.model.Jenkins;
import jenkins.util.Timer;
import org.kohsuke.stapler.StaplerRequest2;
import org.kohsuke.stapler.StaplerResponse2;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;
import org.kohsuke.stapler.interceptor.RequirePOST;

import jakarta.inject.Singleton;
import jakarta.servlet.ServletException;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.sf.json.JSONArray;
import net.sf.json.JSONObject;
import org.kohsuke.stapler.verb.GET;

@ExportedBean
@Extension
@Singleton
public class QuickDiskUsagePlugin extends Plugin implements ModelObject {

    public static final int QUIET_PERIOD = 15 * 60 * 1000;

    private static final Executor singleExecutorService = Executors.newSingleThreadExecutor(
            new NamingThreadFactory(Executors.defaultThreadFactory(),"Simple disk usage computation"));

    private static final Logger logger = Logger.getLogger(QuickDiskUsagePlugin.class.getName());

    private final CopyOnWriteArrayList<DiskItem> directoriesUsages = new CopyOnWriteArrayList<>();

    private final CopyOnWriteArrayList<JobDiskItem> jobsUsages = new CopyOnWriteArrayList<>();

    private CopyOnWriteArrayList<ExplorerItem> explorerItems = new CopyOnWriteArrayList<>();

    private long lastRunStart = 0;

    private long lastRunEnd = 0;

    private transient final AtomicInteger progress = new AtomicInteger();
    
    private transient final AtomicInteger total = new AtomicInteger();

    @Override
    public void start() throws Exception {
        try {
            load();
        } catch (IOException e) {
            logger.log(Level.WARNING, "Failed to load " + getConfigXml(), e);
        }
        if (explorerItems == null) {
            explorerItems = new CopyOnWriteArrayList<>();
        }
        if (isRunning()) {
            // It's impossible, the plugin was just loaded. Let's reset end date
            lastRunEnd = lastRunStart;
        }
    }

    @Override
    public String getDisplayName() {
        return "Disk Usage";
    }

    public Api getApi() {
        return new Api(this);
    }

    public void refreshData() {
        if (!isRunning()) {
            singleExecutorService.execute(computeDiskUsage);
        }
    }

    public void refreshDataOnStartup() {
         singleExecutorService.execute(computeDiskUsageOnStartup);
    }

    @Exported(inline = true)
    public CopyOnWriteArrayList<DiskItem> getDirectoriesUsages() throws IOException {
        if (System.currentTimeMillis() - lastRunEnd >= QUIET_PERIOD) {
            refreshData();
        }
        return directoriesUsages;
    }

    @Exported(inline = true)
    public CopyOnWriteArrayList<JobDiskItem> getJobsUsages() throws IOException {
        if (System.currentTimeMillis() - lastRunEnd >= QUIET_PERIOD) {
            refreshData();
        }
        return jobsUsages;
    }

    @Exported(inline = true)
    public CopyOnWriteArrayList<ExplorerItem> getExplorerItems() {
        if (explorerItems == null) {
            explorerItems = new CopyOnWriteArrayList<>();
        }
        if (System.currentTimeMillis() - lastRunEnd >= QUIET_PERIOD) {
            refreshData();
        }
        return explorerItems;
    }

    /**
     * Returns JSON data for the Explorer tab (workspaces, tools, caches, plugin backups, and jobs).
     * Requires {@link Jenkins#SYSTEM_READ}.
     */
    @GET
    public void doExplorerData(StaplerRequest2 req, StaplerResponse2 res) throws IOException {
        Jenkins jenkins = Jenkins.get();
        jenkins.checkPermission(Jenkins.SYSTEM_READ);

        if (explorerItems == null) {
            explorerItems = new CopyOnWriteArrayList<>();
        }
        JSONArray items = new JSONArray();
        for (ExplorerItem item : explorerItems) {
            JSONObject obj = new JSONObject();
            obj.put("relativePath", item.getRelativePath());
            obj.put("name", item.getName());
            obj.put("category", item.getCategory());
            obj.put("categoryDisplayName", item.getCategoryDisplayName());
            obj.put("sizeBytes", item.getSizeBytes());
            obj.put("fileCount", item.getFileCount());
            obj.put("lastModifiedMillis", item.getLastModifiedMillis());
            obj.put("orphaned", item.isOrphaned());
            obj.put("owningJobFullName", item.getOwningJobFullName());
            obj.put("directory", item.isDirectory());
            obj.put("container", item.isContainer());
            items.add(obj);
        }

        // Also include job directory usage from existing jobsUsages without any extra filesystem walk
        for (JobDiskItem job : jobsUsages) {
            if (job.getUsage() <= 0) {
                continue;
            }
            JSONObject obj = new JSONObject();
            obj.put("relativePath", "jobs/" + job.getFullName().replace("/", "/jobs/"));
            obj.put("name", job.getFullName());
            obj.put("category", ExplorerItem.Category.JOB.name());
            obj.put("categoryDisplayName", ExplorerItem.Category.JOB.getDisplayName());
            obj.put("sizeBytes", job.getUsage() * 1024L);
            obj.put("fileCount", job.getCount());
            obj.put("lastModifiedMillis", 0L);
            obj.put("orphaned", false);
            obj.put("owningJobFullName", job.getFullName());
            obj.put("directory", true);
            obj.put("container", false);
            items.add(obj);
        }

        JSONObject payload = new JSONObject();
        payload.put("lastRunStart", lastRunStart);
        payload.put("lastRunEnd", lastRunEnd);
        payload.put("running", isRunning());
        payload.put("items", items);

        res.setContentType("application/json; charset=UTF-8");
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setHeader("Cache-Control", "no-store");
        res.getWriter().write(payload.toString());
    }

    @Exported
    public long getLastRunStart() {
        return lastRunStart;
    }

    @Exported
    public long getLastRunEnd() {
        return lastRunEnd;
    }

    public String getSince() {
        return Util.getTimeSpanString(System.currentTimeMillis() - lastRunEnd);
    }

    public String getDuration() {
        return Util.getTimeSpanString(lastRunEnd - lastRunStart);
    }

    public boolean isRunning() {
        return lastRunEnd < lastRunStart;
    }

    @RequirePOST
    public void doRefresh(StaplerRequest2 req, StaplerResponse2 res) throws IOException, ServletException {
        refreshData();
        res.forwardToPreviousPage(req);
    }

    @RequirePOST
    public void doClean(StaplerRequest2 req, StaplerResponse2 res) throws IOException, ServletException {
        Jenkins jenkins = Jenkins.get();
        final Job job = jenkins.getItemByFullName(req.getParameter("job"), Job.class);
        Timer.get().submit(new Runnable() {
            @Override
            public void run() {
                try {
                    job.logRotate();
                } catch (Exception e) {
                    logger.log(Level.WARNING, "logRotate failed", e);
                }
            }
        });
        res.forwardToPreviousPage(req);
    }

    class JobUsageListener implements UsageComputation.CompletionListener {
        final Job<?, ?> job;

        JobUsageListener(Job<?, ?> job) {
            this.job = job;
        }

        @Deprecated
        public void onCompleted(Path dir, long usage) {
            onCompleted(dir, usage, 0L);
        }
        @Override
        public void onCompleted(Path dir, long usage, long count) {
            JobDiskItem jobDiskItem = new JobDiskItem(job, usage / 1024, count);
            jobsUsages.remove(jobDiskItem);
            jobsUsages.add(jobDiskItem);
            progress.incrementAndGet();
        }
    }

    class DirectoryUsageListener implements UsageComputation.CompletionListener {
        final String displayName;

        DirectoryUsageListener(String displayName) {
            this.displayName = displayName;
        }

        public void onCompleted(Path dir, long usage) {
            onCompleted(dir, usage, 0);
        }
        @Override
        public void onCompleted(Path dir, long usage, long count) {
            DiskItem diskItem = new DiskItem(displayName, dir.toFile(), usage / 1024, count);
            directoriesUsages.remove(diskItem);
            directoriesUsages.add(diskItem);
            progress.incrementAndGet();
        }
    }

    private void registerJobs(UsageComputation uc) throws IOException, InterruptedException {
        Jenkins jenkins = Jenkins.get();

        // Remove useless entries for jobs
        for (JobDiskItem item : jobsUsages) {
            if (!item.getPath().exists() || jenkins.getItemByFullName(item.getFullName(), Job.class) == null) {
                jobsUsages.remove(item);
            }
        }

        // Add or update entries for jobs
        for (Job job : jenkins.getAllItems(Job.class)) {
            if (job instanceof TopLevelItem) {
                uc.addListener(job.getRootDir().toPath(), new JobUsageListener(job));
            }
        }
    }

    private File getJenkinsBaseDirectory() throws NullPointerException {
        // finds the lowest non-null value of parent.
        // for example, would return "/" for "/var/jenkins_home"
        Jenkins jenkins = Jenkins.get();
        Path basePath = jenkins.getRootDir().toPath();
        try {
            while (basePath.getParent() != null) {
                basePath = basePath.getParent();
            }
        }
        catch (NullPointerException e){
            logger.log(Level.WARNING, "cloudbees-disk-usage-plugin: Could not find Jenkins Base Directory");
        }
        return basePath.toFile();
    }

    private void registerDirectoriesFS(UsageComputation uc) throws IOException, InterruptedException {
        Map<File, String> directoriesToProcess = new HashMap<>();
        // Display JENKINS_FS size
        File rootPath = getJenkinsBaseDirectory();
        directoriesToProcess.put(rootPath, "JENKINS_FS");

        // Add or update entries for directories
        for (Map.Entry<File, String> item : directoriesToProcess.entrySet()) {
            uc.addListener(item.getKey().toPath(), new DirectoryUsageListener(item.getValue()));
        }
    }

    private void registerDirectories(UsageComputation uc) throws IOException, InterruptedException {
        Jenkins jenkins = Jenkins.get();
        Map<File, String> directoriesToProcess = new HashMap<>();
        // Display JENKINS_HOME size
        directoriesToProcess.put(jenkins.getRootDir(), "JENKINS_HOME");
        // Display JENKINS_HOME first level sub-directories
        File[] jenkinsHomeRootDirectories = jenkins.getRootDir().listFiles();
        if (jenkinsHomeRootDirectories != null) {
            for (File child : jenkinsHomeRootDirectories) {
                if (child.isDirectory()) {
                    directoriesToProcess.put(child, "JENKINS_HOME/" + child.getName());
                }
            }
        }
        // Display java.io.tmpdir size
        directoriesToProcess.put(new File(System.getProperty("java.io.tmpdir")), "java.io.tmpdir");

        // Remove useless entries for directories
        for (DiskItem item : directoriesUsages) {
            if (!item.getPath().exists() || !directoriesToProcess.containsKey(item.getPath())) {
                directoriesUsages.remove(item);
            }
        }

        // Add or update entries for directories
        for (Map.Entry<File, String> item : directoriesToProcess.entrySet()) {
            uc.addListener(item.getKey().toPath(), new DirectoryUsageListener(item.getValue()));
        }
    }

    // unused
    public int getItemsCount() {
        return total.intValue();
    }

    /**
     * Progress in percentage of the total number of items to process. Returns 100 if there is no item to process.
     *
     * @return progress in percentage of the total number of items to process
     */
    // Jelly only
    public int getProgress() {
        if (total.intValue() == 0) {
            return 100;
        }
        return Double.valueOf(progress.intValue() * 100.0 / total.intValue()).intValue();
    }

    private transient final Runnable computeDiskUsage = new Runnable() {

        public void run() {
            logger.fine("Re-estimating disk usage");
            progress.set(0);
            lastRunStart = System.currentTimeMillis();
            Jenkins jenkins = Jenkins.get();
            try (ACLContext old = ACL.as2(ACL.SYSTEM2)) {
                UsageComputation uc = new UsageComputation(Arrays.asList(Paths.get(System.getProperty("java.io.tmpdir")), jenkins.getRootDir().toPath()));
                ExplorerCollector explorerCollector = new ExplorerCollector(jenkins.getRootDir().toPath(), jenkins);
                uc.setSubtreeObserver(explorerCollector);
                registerJobs(uc);
                registerDirectories(uc);
                total.set(uc.getItemsCount());
                uc.compute();
                List<ExplorerItem> collected = explorerCollector.buildResult();
                if (explorerItems == null) {
                    explorerItems = new CopyOnWriteArrayList<>();
                }
                explorerItems.clear();
                explorerItems.addAll(collected);
                
                // Adds JENKINS_FS section with relevant disk usage info
                File rootPath = getJenkinsBaseDirectory();
                UsageComputation ucfs = new UsageComputation(Arrays.asList(rootPath.toPath()));
                registerJobs(ucfs);
                registerDirectoriesFS(ucfs);
                total.set(ucfs.getItemsCount());
                ucfs.computeFS();

                logger.fine("Finished re-estimating disk usage.");

                lastRunEnd = System.currentTimeMillis();
            } catch (IOException | InterruptedException e) {
                logger.log(Level.WARNING, "Unable to run disk usage check", e);
                lastRunEnd = lastRunStart;
            }
            try {
                // Save data
                save();
            } catch (IOException e) {
                logger.log(Level.WARNING, "Failed to save " + getConfigXml(), e);
            }
        }
    };

    private transient final Runnable computeDiskUsageOnStartup = new Runnable() {
        public void run() {
            Jenkins jenkins = Jenkins.get();
            while (jenkins.getInitLevel() != InitMilestone.COMPLETED) {
                try {
                    logger.log(Level.FINE, "Waiting for Jenkins to be up before computing disk usage");
                    Thread.sleep(3 * 60 * 1000);
                } catch (InterruptedException e) {
                    return;
                }
            }
            refreshData();
        }
    };
}
