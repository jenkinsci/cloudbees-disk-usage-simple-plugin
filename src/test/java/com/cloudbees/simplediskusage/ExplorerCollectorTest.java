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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import hudson.model.FreeStyleProject;
import hudson.model.User;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import jenkins.model.Jenkins;
import org.htmlunit.FailingHttpStatusCodeException;
import org.junit.jupiter.api.Test;
import org.jvnet.hudson.test.JenkinsRule;
import org.jvnet.hudson.test.MockAuthorizationStrategy;
import org.jvnet.hudson.test.MockFolder;
import org.jvnet.hudson.test.junit.jupiter.WithJenkins;

@WithJenkins
class ExplorerCollectorTest {

    @Test
    void collectsSinglePassSubdirectoriesAndOrphans(JenkinsRule j) throws Exception {
        Path jenkinsHome = j.jenkins.getRootDir().toPath().toAbsolutePath().normalize();

        j.createFreeStyleProject("active-job");
        MockFolder team = j.createFolder("team-a");
        team.createProject(FreeStyleProject.class, "svc");

        writeFile(jenkinsHome.resolve("workspace/active-job/out.bin"), 1024);
        writeFile(jenkinsHome.resolve("workspace/active-job@libs/lib.jar"), 512);
        writeFile(jenkinsHome.resolve("workspace/deleted-job/stale.bin"), 4096);
        writeFile(jenkinsHome.resolve("workspace/team-a/svc/feature_one/code.bin"), 640);
        writeFile(jenkinsHome.resolve("workspace/team-a/svc/old_branch/old.bin"), 320);

        // branch-api WorkspaceLocatorImpl alternating line-pair format
        Path wsTxt = jenkinsHome.resolve("workspace/workspaces.txt");
        Files.writeString(
                wsTxt,
                "team-a/svc\nteam-a/svc/feature_one\n" + "team-a/deleted-repo\nteam-a/svc/old_branch\n",
                StandardCharsets.UTF_8);

        writeFile(jenkinsHome.resolve("tools/jdk-21/modules"), 2048);
        writeFile(jenkinsHome.resolve("caches/git-cache/pack.idx"), 768);
        writeFile(jenkinsHome.resolve("plugins/old.bak"), 256);
        writeFile(jenkinsHome.resolve("plugins/live.jpi"), 9999);

        UsageComputation uc = new UsageComputation(List.of(jenkinsHome));
        ExplorerCollector collector = new ExplorerCollector(jenkinsHome, j.jenkins);
        uc.setSubtreeObserver(collector);
        uc.compute();

        List<ExplorerItem> items = collector.buildResult();
        Map<String, ExplorerItem> byPath =
                items.stream().collect(Collectors.toMap(ExplorerItem::getRelativePath, Function.identity()));

        ExplorerItem activeWs = byPath.get("workspace/active-job");
        assertNotNull(activeWs);
        assertFalse(activeWs.isOrphaned());
        assertEquals(1024L, activeWs.getSizeBytes());

        ExplorerItem libsWs = byPath.get("workspace/active-job@libs");
        assertNotNull(libsWs);
        assertFalse(libsWs.isOrphaned());
        assertEquals("active-job", libsWs.getOwningJobFullName());

        ExplorerItem deletedWs = byPath.get("workspace/deleted-job");
        assertNotNull(deletedWs);
        assertTrue(deletedWs.isOrphaned());
        assertEquals(4096L, deletedWs.getSizeBytes());

        // Nested PRESERVE_FOLDERS container & children
        ExplorerItem teamDir = byPath.get("workspace/team-a");
        assertNotNull(teamDir);
        assertTrue(teamDir.isContainer());
        assertFalse(teamDir.isOrphaned());

        ExplorerItem activeBranch = byPath.get("workspace/team-a/svc/feature_one");
        assertNotNull(activeBranch);
        assertFalse(activeBranch.isOrphaned());
        assertEquals("team-a/svc", activeBranch.getOwningJobFullName());

        ExplorerItem oldBranch = byPath.get("workspace/team-a/svc/old_branch");
        assertNotNull(oldBranch);
        assertTrue(oldBranch.isOrphaned());
        assertEquals("team-a/deleted-repo", oldBranch.getOwningJobFullName());

        // Tools, caches, and plugin backups (only .bak, not .jpi)
        ExplorerItem tool = byPath.get("tools/jdk-21");
        assertNotNull(tool);
        assertEquals(ExplorerItem.Category.TOOL, tool.getCategoryEnum());
        assertEquals(2048L, tool.getSizeBytes());

        ExplorerItem cache = byPath.get("caches/git-cache");
        assertNotNull(cache);
        assertEquals(ExplorerItem.Category.CACHE, cache.getCategoryEnum());
        assertEquals(768L, cache.getSizeBytes());

        ExplorerItem bak = byPath.get("plugins/old.bak");
        assertNotNull(bak);
        assertEquals(ExplorerItem.Category.PLUGIN_BACKUP, bak.getCategoryEnum());
        assertEquals(256L, bak.getSizeBytes());
        assertFalse(byPath.containsKey("plugins/live.jpi"));
    }

    @Test
    void explorerPageAndJsonEndpointAccessible(JenkinsRule j) throws Exception {
        j.createFreeStyleProject("sample-job");
        QuickDiskUsagePlugin plugin = j.jenkins.getPlugin(QuickDiskUsagePlugin.class);
        assertNotNull(plugin);

        try (JenkinsRule.WebClient wc = j.createWebClient()) {
            String html = wc.goTo("manage/disk-usage-simple/explorer").getWebResponse().getContentAsString();
            assertTrue(html.contains("sdu-explorer-root"));

            String json = wc.goTo("manage/disk-usage-simple/explorerData", "application/json")
                    .getWebResponse()
                    .getContentAsString();
            assertTrue(json.contains("\"items\""));
        }
    }

    @Test
    void explorerRequiresSystemReadPermission(JenkinsRule j) throws Exception {
        j.jenkins.setSecurityRealm(j.createDummySecurityRealm());
        MockAuthorizationStrategy auth = new MockAuthorizationStrategy();
        auth.grant(Jenkins.READ).everywhere().to("reader");
        auth.grant(Jenkins.READ, Jenkins.SYSTEM_READ).everywhere().to("sysreader");
        j.jenkins.setAuthorizationStrategy(auth);

        // User with only READ must be denied access to both the view and JSON endpoint
        try (JenkinsRule.WebClient wc = j.createWebClient().login("reader")) {
            try {
                wc.goTo("manage/disk-usage-simple/explorer");
                throw new AssertionError("Expected 403 for user without SYSTEM_READ");
            } catch (FailingHttpStatusCodeException e) {
                assertEquals(403, e.getStatusCode());
            }
            try {
                wc.goTo("manage/disk-usage-simple/explorerData", "application/json");
                throw new AssertionError("Expected 403 for explorerData without SYSTEM_READ");
            } catch (FailingHttpStatusCodeException e) {
                assertEquals(403, e.getStatusCode());
            }
        }

        // User with SYSTEM_READ must be allowed
        User.getById("sysreader", true);
        try (JenkinsRule.WebClient wc = j.createWebClient().login("sysreader")) {
            assertEquals(200, wc.goTo("manage/disk-usage-simple/explorer").getWebResponse().getStatusCode());
            assertEquals(
                    200,
                    wc.goTo("manage/disk-usage-simple/explorerData", "application/json")
                            .getWebResponse()
                            .getStatusCode());
        }
    }

    private static void writeFile(Path path, int sizeBytes) throws IOException {
        Path parent = path.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(path, new byte[sizeBytes]);
    }
}
