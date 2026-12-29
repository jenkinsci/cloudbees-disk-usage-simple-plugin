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

import java.util.Objects;
import org.kohsuke.stapler.export.Exported;
import org.kohsuke.stapler.export.ExportedBean;

/**
 * Immutable disk usage entry for a subdirectory or file under {@code JENKINS_HOME}
 * (workspaces, tools, caches, plugin backups, or jobs), collected during the existing
 * single-pass {@link UsageComputation} walk.
 */
@ExportedBean
public class ExplorerItem {

    public enum Category {
        WORKSPACE("Workspace"),
        TOOL("Tool"),
        CACHE("Cache"),
        PLUGIN_BACKUP("Plugin Backup"),
        JOB("Job");

        private final String displayName;

        Category(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private final String relativePath;
    private final String name;
    private final Category category;
    private final long sizeBytes;
    private final long fileCount;
    private final long lastModifiedMillis;
    private final boolean orphaned;
    private final String owningJobFullName;
    private final boolean directory;
    private final boolean container;

    public ExplorerItem(
            String relativePath,
            String name,
            Category category,
            long sizeBytes,
            long fileCount,
            long lastModifiedMillis,
            boolean orphaned,
            String owningJobFullName,
            boolean directory,
            boolean container) {
        this.relativePath = relativePath;
        this.name = name;
        this.category = category;
        this.sizeBytes = sizeBytes;
        this.fileCount = fileCount;
        this.lastModifiedMillis = lastModifiedMillis;
        this.orphaned = orphaned;
        this.owningJobFullName = owningJobFullName;
        this.directory = directory;
        this.container = container;
    }

    @Exported
    public String getRelativePath() {
        return relativePath;
    }

    @Exported
    public String getName() {
        return name;
    }

    @Exported
    public String getCategory() {
        return category.name();
    }

    public Category getCategoryEnum() {
        return category;
    }

    @Exported
    public String getCategoryDisplayName() {
        return category.getDisplayName();
    }

    @Exported
    public long getSizeBytes() {
        return sizeBytes;
    }

    @Exported
    public long getFileCount() {
        return fileCount;
    }

    @Exported
    public long getLastModifiedMillis() {
        return lastModifiedMillis;
    }

    @Exported
    public boolean isOrphaned() {
        return orphaned;
    }

    @Exported
    public String getOwningJobFullName() {
        return owningJobFullName;
    }

    @Exported
    public boolean isDirectory() {
        return directory;
    }

    @Exported
    public boolean isContainer() {
        return container;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        ExplorerItem that = (ExplorerItem) o;
        return Objects.equals(relativePath, that.relativePath);
    }

    @Override
    public int hashCode() {
        return Objects.hash(relativePath);
    }
}
