(function () {
    "use strict";

    function init() {
        var root = document.getElementById("sdu-explorer-root");
        if (!root) {
            return;
        }

    var dataUrl = root.getAttribute("data-data-url") || "./explorerData";
    var state = {
        items: [],
        mode: "culprits",
        currentPrefix: "",
        search: "",
        category: "ALL",
        minSizeBytes: 0,
        minAgeDays: 0,
        orphanedOnly: false,
        sortKey: "sizeBytes",
        sortDir: "desc"
    };

    var els = {
        kpiWs: document.getElementById("sdu-kpi-ws"),
        kpiWsMeta: document.getElementById("sdu-kpi-ws-meta"),
        kpiTools: document.getElementById("sdu-kpi-tools"),
        kpiToolsMeta: document.getElementById("sdu-kpi-tools-meta"),
        kpiCaches: document.getElementById("sdu-kpi-caches"),
        kpiCachesMeta: document.getElementById("sdu-kpi-caches-meta"),
        kpiBak: document.getElementById("sdu-kpi-bak"),
        kpiBakMeta: document.getElementById("sdu-kpi-bak-meta"),
        kpiJobs: document.getElementById("sdu-kpi-jobs"),
        kpiJobsMeta: document.getElementById("sdu-kpi-jobs-meta"),
        kpiOrphaned: document.getElementById("sdu-kpi-orphaned"),
        kpiOrphanedMeta: document.getElementById("sdu-kpi-orphaned-meta"),
        modeCulprits: document.getElementById("sdu-mode-culprits"),
        modeTree: document.getElementById("sdu-mode-tree"),
        search: document.getElementById("sdu-search"),
        filterSize: document.getElementById("sdu-filter-size"),
        filterAge: document.getElementById("sdu-filter-age"),
        toggleOrphaned: document.getElementById("sdu-toggle-orphaned"),
        categoryPills: document.getElementById("sdu-category-pills"),
        resultCount: document.getElementById("sdu-result-count"),
        breadcrumbs: document.getElementById("sdu-breadcrumbs"),
        tableBody: document.getElementById("sdu-table-body"),
        emptyState: document.getElementById("sdu-empty-state")
    };

    function formatBytes(bytes) {
        var val = Number(bytes) || 0;
        if (val < 1024) {
            return val + " B";
        }
        var units = ["KiB", "MiB", "GiB", "TiB"];
        var idx = -1;
        do {
            val /= 1024;
            idx++;
        } while (val >= 1024 && idx < units.length - 1);
        return val.toFixed(val >= 100 ? 0 : val >= 10 ? 1 : 2) + " " + units[idx];
    }

    function formatCount(num, singular, plural) {
        var n = Number(num) || 0;
        return n.toLocaleString() + " " + (n === 1 ? singular : plural);
    }

    function formatAge(millis) {
        if (!millis || millis <= 0) {
            return "-";
        }
        var diff = Date.now() - millis;
        if (diff < 0) {
            return "just now";
        }
        var days = Math.floor(diff / 86400000);
        if (days > 0) {
            return days + "d ago";
        }
        var hours = Math.floor(diff / 3600000);
        if (hours > 0) {
            return hours + "h ago";
        }
        var mins = Math.floor(diff / 60000);
        return mins > 0 ? mins + "m ago" : "just now";
    }

    function parentOf(relPath) {
        var idx = relPath.lastIndexOf("/");
        return idx > 0 ? relPath.substring(0, idx) : "";
    }

    function renderKpis() {
        var stats = {
            WORKSPACE: { bytes: 0, files: 0 },
            TOOL: { bytes: 0, files: 0 },
            CACHE: { bytes: 0, files: 0 },
            PLUGIN_BACKUP: { bytes: 0, files: 0 },
            JOB: { bytes: 0, files: 0 }
        };
        var orphBytes = 0;
        var orphCount = 0;

        state.items.forEach(function (item) {
            if (item.container) {
                return;
            }
            var cat = stats[item.category];
            if (cat) {
                cat.bytes += Number(item.sizeBytes) || 0;
                cat.files += Number(item.fileCount) || 0;
            }
            if (item.orphaned) {
                orphBytes += Number(item.sizeBytes) || 0;
                orphCount++;
            }
        });

        els.kpiWs.textContent = formatBytes(stats.WORKSPACE.bytes);
        els.kpiWsMeta.textContent = formatCount(stats.WORKSPACE.files, "file", "files");
        els.kpiTools.textContent = formatBytes(stats.TOOL.bytes);
        els.kpiToolsMeta.textContent = formatCount(stats.TOOL.files, "file", "files");
        els.kpiCaches.textContent = formatBytes(stats.CACHE.bytes);
        els.kpiCachesMeta.textContent = formatCount(stats.CACHE.files, "file", "files");
        els.kpiBak.textContent = formatBytes(stats.PLUGIN_BACKUP.bytes);
        els.kpiBakMeta.textContent = formatCount(stats.PLUGIN_BACKUP.files, "file", "files");
        els.kpiJobs.textContent = formatBytes(stats.JOB.bytes);
        els.kpiJobsMeta.textContent = formatCount(stats.JOB.files, "file", "files");
        els.kpiOrphaned.textContent = formatBytes(orphBytes);
        els.kpiOrphanedMeta.textContent = formatCount(orphCount, "orphaned entry", "orphaned entries");
    }

    function renderBreadcrumbs() {
        while (els.breadcrumbs.firstChild) {
            els.breadcrumbs.removeChild(els.breadcrumbs.firstChild);
        }
        if (state.mode !== "tree") {
            els.breadcrumbs.classList.add("sdu-exp-hidden");
            return;
        }
        els.breadcrumbs.classList.remove("sdu-exp-hidden");

        var homeBtn = document.createElement("button");
        homeBtn.type = "button";
        homeBtn.className = "sdu-exp-crumb-btn";
        homeBtn.textContent = "JENKINS_HOME";
        homeBtn.addEventListener("click", function () {
            state.currentPrefix = "";
            renderTable();
            renderBreadcrumbs();
        });
        els.breadcrumbs.appendChild(homeBtn);

        if (!state.currentPrefix) {
            return;
        }
        var parts = state.currentPrefix.split("/");
        var accum = "";
        parts.forEach(function (part, idx) {
            var sep = document.createElement("span");
            sep.className = "sdu-exp-crumb-sep";
            sep.textContent = "/";
            els.breadcrumbs.appendChild(sep);

            accum = accum ? accum + "/" + part : part;
            if (idx === parts.length - 1) {
                var cur = document.createElement("span");
                cur.className = "sdu-exp-crumb-current";
                cur.textContent = part;
                els.breadcrumbs.appendChild(cur);
            } else {
                (function (targetPrefix) {
                    var btn = document.createElement("button");
                    btn.type = "button";
                    btn.className = "sdu-exp-crumb-btn";
                    btn.textContent = part;
                    btn.addEventListener("click", function () {
                        state.currentPrefix = targetPrefix;
                        renderTable();
                        renderBreadcrumbs();
                    });
                    els.breadcrumbs.appendChild(btn);
                })(accum);
            }
        });
    }

    function getTreeChildren(prefix) {
        var directMap = {};
        var childPrefix = prefix ? prefix + "/" : "";

        state.items.forEach(function (item) {
            if (prefix && !item.relativePath.startsWith(childPrefix)) {
                return;
            }
            var rest = prefix ? item.relativePath.substring(childPrefix.length) : item.relativePath;
            var slash = rest.indexOf("/");
            if (slash < 0) {
                directMap[item.relativePath] = item;
            } else {
                var seg = rest.substring(0, slash);
                var folderPath = childPrefix + seg;
                if (!directMap[folderPath]) {
                    directMap[folderPath] = {
                        relativePath: folderPath,
                        name: seg,
                        category: item.category,
                        categoryDisplayName: item.categoryDisplayName,
                        sizeBytes: 0,
                        fileCount: 0,
                        lastModifiedMillis: 0,
                        orphaned: false,
                        owningJobFullName: null,
                        directory: true,
                        container: true
                    };
                }
                if (!item.container) {
                    directMap[folderPath].sizeBytes += Number(item.sizeBytes) || 0;
                    directMap[folderPath].fileCount += Number(item.fileCount) || 0;
                    directMap[folderPath].lastModifiedMillis = Math.max(
                        directMap[folderPath].lastModifiedMillis,
                        Number(item.lastModifiedMillis) || 0
                    );
                }
            }
        });

        return Object.keys(directMap).map(function (k) {
            return directMap[k];
        });
    }

    function getFilteredSortedEntries() {
        var source = state.mode === "tree"
            ? getTreeChildren(state.currentPrefix)
            : state.items.filter(function (item) {
                return !item.container;
            });

        var q = state.search.trim().toLowerCase();
        var now = Date.now();
        var minAgeMs = state.minAgeDays * 86400000;

        var filtered = source.filter(function (item) {
            if (state.category !== "ALL" && item.category !== state.category) {
                return false;
            }
            if (state.orphanedOnly && !item.orphaned) {
                return false;
            }
            if ((Number(item.sizeBytes) || 0) < state.minSizeBytes) {
                return false;
            }
            if (minAgeMs > 0) {
                var mod = Number(item.lastModifiedMillis) || 0;
                if (mod <= 0 || now - mod < minAgeMs) {
                    return false;
                }
            }
            if (q) {
                var hay = ((item.relativePath || "") + " " + (item.name || "") + " " + (item.owningJobFullName || "")).toLowerCase();
                if (hay.indexOf(q) < 0) {
                    return false;
                }
            }
            return true;
        });

        var key = state.sortKey;
        var dir = state.sortDir === "asc" ? 1 : -1;
        filtered.sort(function (a, b) {
            var va = a[key];
            var vb = b[key];
            if (typeof va === "string" || typeof vb === "string") {
                return String(va || "").localeCompare(String(vb || "")) * dir;
            }
            return ((Number(va) || 0) - (Number(vb) || 0)) * dir;
        });

        return filtered;
    }

    function renderTable() {
        var entries = getFilteredSortedEntries();
        els.resultCount.textContent = formatCount(entries.length, "entry", "entries");

        document.querySelectorAll(".sdu-exp-sortable").forEach(function (th) {
            var ind = th.querySelector(".sdu-exp-sort-indicator");
            if (!ind) {
                return;
            }
            ind.textContent = th.getAttribute("data-sort") === state.sortKey
                ? (state.sortDir === "asc" ? "ASC" : "DESC")
                : "";
        });

        while (els.tableBody.firstChild) {
            els.tableBody.removeChild(els.tableBody.firstChild);
        }

        if (entries.length === 0) {
            els.emptyState.classList.remove("sdu-exp-hidden");
            return;
        }
        els.emptyState.classList.add("sdu-exp-hidden");

        var maxBytes = 1;
        entries.forEach(function (item) {
            if ((Number(item.sizeBytes) || 0) > maxBytes) {
                maxBytes = Number(item.sizeBytes);
            }
        });

        entries.forEach(function (item) {
            var tr = document.createElement("tr");

            var tdName = document.createElement("td");
            var wrap = document.createElement("div");
            wrap.className = "sdu-exp-name-wrap";

            if (item.container) {
                var btn = document.createElement("button");
                btn.type = "button";
                btn.className = "sdu-exp-entry-link";
                btn.textContent = item.name;
                btn.addEventListener("click", function () {
                    state.mode = "tree";
                    state.currentPrefix = item.relativePath;
                    updateModeButtons();
                    renderBreadcrumbs();
                    renderTable();
                });
                wrap.appendChild(btn);
            } else {
                var nameSpan = document.createElement("span");
                nameSpan.className = "sdu-exp-entry-name";
                nameSpan.textContent = item.name;
                wrap.appendChild(nameSpan);
            }

            var pathDiv = document.createElement("div");
            pathDiv.className = "sdu-exp-entry-path";
            pathDiv.textContent = item.relativePath;
            wrap.appendChild(pathDiv);

            if (item.owningJobFullName) {
                var ownerDiv = document.createElement("div");
                ownerDiv.className = "sdu-exp-entry-owner";
                ownerDiv.textContent = "Job: " + item.owningJobFullName;
                wrap.appendChild(ownerDiv);
            }
            tdName.appendChild(wrap);
            tr.appendChild(tdName);

            var tdCat = document.createElement("td");
            var catBadge = document.createElement("span");
            catBadge.className = "sdu-exp-badge sdu-exp-badge--cat";
            catBadge.textContent = item.categoryDisplayName || item.category;
            tdCat.appendChild(catBadge);
            tr.appendChild(tdCat);

            var tdSize = document.createElement("td");
            tdSize.className = "sdu-exp-col-num";
            var sizeCell = document.createElement("div");
            sizeCell.className = "sdu-exp-size-cell";
            var sizeText = document.createElement("span");
            sizeText.textContent = formatBytes(item.sizeBytes);
            sizeCell.appendChild(sizeText);
            var track = document.createElement("div");
            track.className = "sdu-exp-size-bar-track";
            var fill = document.createElement("div");
            fill.className = "sdu-exp-size-bar-fill";
            fill.style.width = Math.max(2, Math.round(((Number(item.sizeBytes) || 0) / maxBytes) * 100)) + "%";
            track.appendChild(fill);
            sizeCell.appendChild(track);
            tdSize.appendChild(sizeCell);
            tr.appendChild(tdSize);

            var tdFiles = document.createElement("td");
            tdFiles.className = "sdu-exp-col-num";
            tdFiles.textContent = (Number(item.fileCount) || 0).toLocaleString();
            tr.appendChild(tdFiles);

            var tdMod = document.createElement("td");
            tdMod.textContent = formatAge(item.lastModifiedMillis);
            if (item.lastModifiedMillis > 0) {
                tdMod.title = new Date(item.lastModifiedMillis).toLocaleString();
            }
            tr.appendChild(tdMod);

            var tdStatus = document.createElement("td");
            var statusBadge = document.createElement("span");
            if (item.orphaned) {
                statusBadge.className = "sdu-exp-badge sdu-exp-badge--orphaned";
                statusBadge.textContent = "Orphaned";
            } else {
                statusBadge.className = "sdu-exp-badge sdu-exp-badge--ok";
                statusBadge.textContent = item.container ? "Folder" : "Managed";
            }
            tdStatus.appendChild(statusBadge);
            tr.appendChild(tdStatus);

            els.tableBody.appendChild(tr);
        });
    }

    function updateModeButtons() {
        els.modeCulprits.classList.toggle("is-active", state.mode === "culprits");
        els.modeTree.classList.toggle("is-active", state.mode === "tree");
    }

    function loadData() {
        fetch(dataUrl, { credentials: "same-origin" })
            .then(function (resp) {
                if (!resp.ok) {
                    throw new Error("HTTP " + resp.status);
                }
                return resp.json();
            })
            .then(function (data) {
                state.items = data.items || [];
                renderKpis();
                renderBreadcrumbs();
                renderTable();
            })
            .catch(function () {
                els.emptyState.classList.remove("sdu-exp-hidden");
            });
    }

    els.modeCulprits.addEventListener("click", function () {
        state.mode = "culprits";
        updateModeButtons();
        renderBreadcrumbs();
        renderTable();
    });

    els.modeTree.addEventListener("click", function () {
        state.mode = "tree";
        updateModeButtons();
        renderBreadcrumbs();
        renderTable();
    });

    els.search.addEventListener("input", function () {
        state.search = els.search.value || "";
        renderTable();
    });

    els.filterSize.addEventListener("change", function () {
        state.minSizeBytes = Number(els.filterSize.value) || 0;
        renderTable();
    });

    els.filterAge.addEventListener("change", function () {
        state.minAgeDays = Number(els.filterAge.value) || 0;
        renderTable();
    });

    els.toggleOrphaned.addEventListener("change", function () {
        state.orphanedOnly = Boolean(els.toggleOrphaned.checked);
        renderTable();
    });

    els.categoryPills.addEventListener("click", function (evt) {
        var btn = evt.target.closest(".sdu-exp-pill");
        if (!btn) {
            return;
        }
        state.category = btn.getAttribute("data-category") || "ALL";
        els.categoryPills.querySelectorAll(".sdu-exp-pill").forEach(function (pill) {
            pill.classList.toggle("is-active", pill === btn);
        });
        renderTable();
    });

    document.querySelectorAll(".sdu-exp-sortable").forEach(function (th) {
        th.addEventListener("click", function () {
            var key = th.getAttribute("data-sort");
            if (!key) {
                return;
            }
            if (state.sortKey === key) {
                state.sortDir = state.sortDir === "asc" ? "desc" : "asc";
            } else {
                state.sortKey = key;
                state.sortDir = key === "relativePath" || key === "category" ? "asc" : "desc";
            }
            renderTable();
        });
    });

        loadData();
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", init);
    } else {
        init();
    }
})();
