/*
 * The MIT License (MIT)
 *
 * Copyright (c) 2026, CloudBees, Inc. and contributors.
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

import hudson.model.Item;
import hudson.model.ItemGroup;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import jenkins.model.Jenkins;

/**
 * Single-pass {@link UsageComputation.SubtreeObserver} that collects bounded subdirectory
 * breakdowns inside {@code $JENKINS_HOME/workspace}, {@code tools}, {@code caches}, and
 * {@code plugins/*.bak} without performing any additional filesystem walk.
 *
 * <p>Cross-references {@code workspaces.txt} (supporting both {@code branch-api}'s alternating
 * line-pair format and {@code key=value} entries) and {@link Jenkins#getItemByFullName} to
 * identify orphaned workspaces while treating folder/{@link ItemGroup} containers properly.
 */
public class ExplorerCollector implements UsageComputation.SubtreeObserver {

    private static final Logger LOGGER = Logger.getLogger(ExplorerCollector.class.getName());
    static final int MAX_ENTRIES_PER_CATEGORY = Math.max(
            1, Integer.getInteger(ExplorerCollector.class.getName() + ".MAX_ENTRIES_PER_CATEGORY", 500));
    private static final int MAX_TOOL_DEPTH = 2;
    private static final int MAX_CACHE_DEPTH = 2;
    private static final Pattern WORKSPACE_SUFFIX_PATTERN = Pattern.compile("^(.*?)@(libs|tmp|script|\\d+)$");

    private final Path jenkinsHome;
    private final Path wsRoot;
    private final Path toolsRoot;
    private final Path cachesRoot;
    private final Path pluginsRoot;
    private final Jenkins jenkins;
    private final Map<String, String> workspacesTxt;
    private final Set<String> workspaceContainers = new HashSet<>();

    private final EnumMap<ExplorerItem.Category, List<ExplorerItem>> byCategory =
            new EnumMap<>(ExplorerItem.Category.class);

    public ExplorerCollector(Path jenkinsHome, Jenkins jenkins) {
        this.jenkinsHome = jenkinsHome.toAbsolutePath().normalize();
        this.wsRoot = this.jenkinsHome.resolve("workspace");
        this.toolsRoot = this.jenkinsHome.resolve("tools");
        this.cachesRoot = this.jenkinsHome.resolve("caches");
        this.pluginsRoot = this.jenkinsHome.resolve("plugins");
        this.jenkins = jenkins;
        this.workspacesTxt = loadWorkspacesTxt(this.jenkinsHome);
        for (ExplorerItem.Category cat : ExplorerItem.Category.values()) {
            byCategory.put(cat, new ArrayList<>());
        }
    }

    @Override
    public void onDirectoryCompleted(Path dir, long usageBytes, long fileCount, long lastModifiedMillis) {
        Path normalized = dir.toAbsolutePath().normalize();
        if (!normalized.startsWith(jenkinsHome) || normalized.equals(jenkinsHome)) {
            return;
        }
        if (normalized.equals(wsRoot) || normalized.equals(toolsRoot) || normalized.equals(cachesRoot)) {
            return;
        }
        if (usageBytes <= 0 && fileCount <= 0) {
            return;
        }

        if (normalized.startsWith(wsRoot)) {
            handleWorkspaceDirectory(normalized, usageBytes, fileCount, lastModifiedMillis);
        } else if (normalized.startsWith(toolsRoot)) {
            handleBoundedGenericDirectory(
                    normalized, toolsRoot, MAX_TOOL_DEPTH, ExplorerItem.Category.TOOL, usageBytes, fileCount, lastModifiedMillis);
        } else if (normalized.startsWith(cachesRoot)) {
            handleBoundedGenericDirectory(
                    normalized, cachesRoot, MAX_CACHE_DEPTH, ExplorerItem.Category.CACHE, usageBytes, fileCount, lastModifiedMillis);
        }
    }

    @Override
    public void onFileVisited(Path file, long sizeBytes, long lastModifiedMillis) {
        Path normalized = file.toAbsolutePath().normalize();
        Path parent = normalized.getParent();
        if (parent == null || !parent.equals(pluginsRoot)) {
            return;
        }
        Path fileName = normalized.getFileName();
        if (fileName == null) {
            return;
        }
        String name = fileName.toString();
        if (name.toLowerCase(Locale.ROOT).endsWith(".bak")) {
            String rel = toRelativePath(jenkinsHome, normalized);
            record(new ExplorerItem(
                    rel,
                    name,
                    ExplorerItem.Category.PLUGIN_BACKUP,
                    sizeBytes,
                    1L,
                    lastModifiedMillis,
                    false,
                    null,
                    false,
                    false));
        }
    }

    private void handleWorkspaceDirectory(
            Path dir, long usageBytes, long fileCount, long lastModifiedMillis) {
        String relUnderWs = toRelativePath(wsRoot, dir);
        String name = getFileNameString(dir);
        String baseName = stripWorkspaceSuffix(relUnderWs);
        String mappedOwner = resolveWorkspaceOwner(relUnderWs, name, baseName, workspacesTxt);
        Item mappedItem = (jenkins != null && mappedOwner != null) ? jenkins.getItemByFullName(mappedOwner) : null;

        boolean hasNestedRef = !relUnderWs.contains("@") && hasNestedWorkspaceReference(relUnderWs);
        boolean isContainer = !relUnderWs.contains("@") && (mappedItem instanceof ItemGroup<?> || hasNestedRef);

        // Remember parent containers so deeper children know whether they live inside a folder
        if (isContainer) {
            workspaceContainers.add(relUnderWs);
            String rel = toRelativePath(jenkinsHome, dir);
            record(new ExplorerItem(
                    rel,
                    name,
                    ExplorerItem.Category.WORKSPACE,
                    usageBytes,
                    fileCount,
                    lastModifiedMillis,
                    false,
                    mappedItem != null ? mappedItem.getFullName() : null,
                    true,
                    true));
            return;
        }

        // Only emit leaf workspaces at depth 1 OR inside a recognized container folder
        int depth = countSegments(relUnderWs);
        if (depth > 1 && !isParentKnownContainer(relUnderWs)) {
            return;
        }

        boolean orphaned = mappedItem == null;
        String owningJob = mappedItem != null ? mappedItem.getFullName() : mappedOwner;
        String rel = toRelativePath(jenkinsHome, dir);
        record(new ExplorerItem(
                rel,
                name,
                ExplorerItem.Category.WORKSPACE,
                usageBytes,
                fileCount,
                lastModifiedMillis,
                orphaned,
                owningJob,
                true,
                false));
    }

    private boolean isParentKnownContainer(String relUnderWs) {
        int slash = relUnderWs.lastIndexOf('/');
        if (slash <= 0) {
            return false;
        }
        String parent = relUnderWs.substring(0, slash);
        if (workspaceContainers.contains(parent)) {
            return true;
        }
        if (hasNestedWorkspaceReference(parent)) {
            return true;
        }
        if (jenkins != null) {
            Item parentItem = jenkins.getItemByFullName(parent);
            return parentItem instanceof ItemGroup<?>;
        }
        return false;
    }

    private boolean hasNestedWorkspaceReference(String relUnderWs) {
        String prefix = relUnderWs + "/";
        for (String wsPath : workspacesTxt.keySet()) {
            if (wsPath.startsWith(prefix)) {
                return true;
            }
        }
        if (jenkins != null) {
            Item direct = jenkins.getItemByFullName(relUnderWs);
            return direct instanceof ItemGroup<?>;
        }
        return false;
    }

    private void handleBoundedGenericDirectory(
            Path dir,
            Path root,
            int maxDepth,
            ExplorerItem.Category category,
            long usageBytes,
            long fileCount,
            long lastModifiedMillis) {
        String relUnderRoot = toRelativePath(root, dir);
        int depth = countSegments(relUnderRoot);
        if (depth > maxDepth) {
            return;
        }
        String rel = toRelativePath(jenkinsHome, dir);
        boolean isContainer = depth < maxDepth;
        record(new ExplorerItem(
                rel,
                getFileNameString(dir),
                category,
                usageBytes,
                fileCount,
                lastModifiedMillis,
                false,
                null,
                true,
                isContainer));
    }

    private void record(ExplorerItem item) {
        List<ExplorerItem> list = byCategory.get(item.getCategoryEnum());
        list.add(item);
        // Keep bounded memory on massive controllers by trimming infrequently
        if (list.size() > MAX_ENTRIES_PER_CATEGORY * 2) {
            list.sort(Comparator.comparingLong(ExplorerItem::getSizeBytes).reversed());
            list.subList(MAX_ENTRIES_PER_CATEGORY, list.size()).clear();
        }
    }

    /**
     * Returns the bounded list of collected {@link ExplorerItem}s sorted by descending size.
     */
    public List<ExplorerItem> buildResult() {
        List<ExplorerItem> all = new ArrayList<>();
        for (List<ExplorerItem> list : byCategory.values()) {
            list.sort(Comparator.comparingLong(ExplorerItem::getSizeBytes).reversed());
            int limit = Math.min(list.size(), MAX_ENTRIES_PER_CATEGORY);
            all.addAll(list.subList(0, limit));
        }
        all.sort(Comparator.comparingLong(ExplorerItem::getSizeBytes).reversed());
        return all;
    }

    static String stripWorkspaceSuffix(String name) {
        Matcher matcher = WORKSPACE_SUFFIX_PATTERN.matcher(name);
        if (matcher.matches()) {
            return matcher.group(1);
        }
        return name;
    }

    static Map<String, String> loadWorkspacesTxt(Path jenkinsHome) {
        Map<String, String> map = new HashMap<>();
        Path wsTxt = jenkinsHome.resolve("workspace").resolve("workspaces.txt");
        if (!Files.isRegularFile(wsTxt)) {
            wsTxt = jenkinsHome.resolve("workspaces.txt");
        }
        if (!Files.isRegularFile(wsTxt) || Files.isSymbolicLink(wsTxt)) {
            return map;
        }
        try {
            List<String> lines = Files.readAllLines(wsTxt, StandardCharsets.UTF_8);
            List<String> nonCommentLines = new ArrayList<>();
            for (String rawLine : lines) {
                String line = rawLine.trim();
                if (!line.isEmpty() && !line.startsWith("#")) {
                    nonCommentLines.add(line);
                }
            }
            int i = 0;
            while (i < nonCommentLines.size()) {
                String line = nonCommentLines.get(i);
                int eqIdx = line.indexOf('=');
                if (eqIdx > 0 && eqIdx < line.length() - 1) {
                    String key = line.substring(0, eqIdx).trim().replace('\\', '/');
                    String val = line.substring(eqIdx + 1).trim();
                    if (!key.isEmpty() && !val.isEmpty()) {
                        map.put(key, val);
                    }
                    i++;
                    continue;
                }
                // branch-api WorkspaceLocatorImpl format: alternating pairs of lines
                // line 1 = TopLevelItem#getFullName, line 2 = workspace-relative path
                if (i + 1 < nonCommentLines.size()) {
                    String nextLine = nonCommentLines.get(i + 1).replace('\\', '/');
                    if (nextLine.indexOf('=') < 0) {
                        map.put(nextLine, line);
                        i += 2;
                        continue;
                    }
                }
                i++;
            }
        } catch (IOException e) {
            LOGGER.log(Level.FINE, "Failed to read workspaces.txt", e);
        }
        return map;
    }

    private static String resolveWorkspaceOwner(
            String relUnderWs, String dirName, String baseName, Map<String, String> workspacesTxt) {
        String mapped = workspacesTxt.get(relUnderWs);
        if (mapped != null) {
            return mapped;
        }
        mapped = workspacesTxt.get(dirName);
        if (mapped != null) {
            return mapped;
        }
        mapped = workspacesTxt.get(baseName);
        if (mapped != null) {
            return mapped;
        }
        return baseName.isEmpty() ? null : baseName;
    }

    private static int countSegments(String relPath) {
        if (relPath.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < relPath.length(); i++) {
            if (relPath.charAt(i) == '/') {
                count++;
            }
        }
        return count;
    }

    private static String getFileNameString(Path path) {
        Path fileName = path.getFileName();
        return fileName != null ? fileName.toString() : "";
    }

    private static String toRelativePath(Path base, Path target) {
        return base.relativize(target).toString().replace('\\', '/');
    }
}
