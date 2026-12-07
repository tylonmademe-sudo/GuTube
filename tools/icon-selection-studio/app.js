(() => {
  "use strict";

  const BATCH_SIZE = 24;
  const LOCAL_STORAGE_KEY = "gutube_icon_studio_selections_v1";

  const state = {
    meta: null,
    designs: [],
    phosphorCatalog: [],
    svgCache: new Map(),
    selections: {},
    dirty: false,
    activeNav: "ALL",
    filters: {
      search: "",
      module: "ALL",
      category: "ALL",
      status: "ALL",
      assetType: "ALL",
      duplicatesOnly: false,
      specialOnly: false,
      sort: "USAGE_DESC",
      density: "comfortable",
    },
    batchPage: 0,
    filteredDesigns: [],
    openDesignId: null,
    pendingCustomUpload: null,
    serverAvailable: true,
  };

  const els = {};

  function $(id) {
    return document.getElementById(id);
  }

  function initDomRefs() {
    [
      "sidebarToggleBtn", "studioSidebar", "sidebarNav",
      "metricUniqueDesigns", "metricTotalResources", "metricReviewed",
      "metricApproved", "metricKeep", "unsavedIndicator", "progressBarFill",
      "searchInput", "filterModule", "filterCategory", "filterStatus",
      "filterAssetType", "filterDuplicatesOnly", "filterSpecialOnly",
      "sortSelect", "densitySelect", "resultsCountLabel",
      "iconGrid", "galleryScroll", "prevBatchBtn", "nextBatchBtn", "batchPageLabel",
      "selectionDrawer", "closeDrawerBtn", "drawerEyebrow", "drawerTitle",
      "drawerBeforePreview", "drawerBeforeMeta", "drawerAfterPreview", "drawerAfterMeta",
      "drawerSpecialNotice", "drawerSharedNotice", "drawerIdentityMeta",
      "drawerUsageSummary", "drawerUsageList", "drawerRecommendedBox",
      "drawerVariationsBox", "drawerAlternativesBox", "phosphorSearchInput",
      "phosphorSearchResults", "keepOriginalBtn", "resetSelectionBtn",
      "uploadDropzone", "customFileInput", "uploadTriggerBtn", "uploadErrorBox",
      "uploadPreviewBox", "uploadPreviewCanvas", "uploadFileName", "uploadFileMeta",
      "selectCustomBtn", "cancelCustomBtn", "removeCustomBtn",
      "drawerPrevBtn", "drawerNextBtn",
      "footerSaveStatus", "importJsonInput", "importJsonBtn", "exportJsonBtn", "saveChangesBtn"
    ].forEach((id) => { els[id] = $(id); });
  }

  async function fetchSvgText(relPath) {
    if (!relPath) return null;
    if (state.svgCache.has(relPath)) return state.svgCache.get(relPath);
    try {
      const res = await fetch(relPath);
      if (!res.ok) return null;
      const text = await res.text();
      state.svgCache.set(relPath, text);
      return text;
    } catch {
      return null;
    }
  }

  function sanitizeSvgClientSide(svgText) {
    if (!svgText || /<\s*script\b|javascript\s*:|data\s*:\s*text\/html/i.test(svgText)) {
      return { ok: false, error: "Rejected: SVG contains script or unsafe URI." };
    }
    const parser = new DOMParser();
    const doc = parser.parseFromString(svgText, "image/svg+xml");
    if (doc.querySelector("parsererror")) {
      return { ok: false, error: "Invalid SVG XML syntax." };
    }
    const root = doc.documentElement;
    if (!root || root.localName.toLowerCase() !== "svg") {
      return { ok: false, error: "Root element must be <svg>." };
    }
    const badTags = ["script", "foreignobject", "iframe", "object", "embed", "applet"];
    const all = [root, ...root.querySelectorAll("*")];
    for (const node of all) {
      if (badTags.includes(node.localName.toLowerCase())) {
        return { ok: false, error: `Rejected unsafe element <${node.localName}>.` };
      }
      for (const attr of Array.from(node.attributes)) {
        const n = attr.name.toLowerCase();
        if (n.startsWith("on")) {
          return { ok: false, error: `Rejected event handler attribute '${attr.name}'.` };
        }
        if ((n === "href" || n === "xlink:href") && /^\s*(https?:|\/\/|javascript:|data:text\/html)/i.test(attr.value)) {
          return { ok: false, error: `Rejected unsafe external reference in '${attr.name}'.` };
        }
      }
    }
    return { ok: true, svg: new XMLSerializer().serializeToString(root) };
  }

  function getSelection(designId) {
    return state.selections[designId] || null;
  }

  function getStatus(designId) {
    const sel = getSelection(designId);
    return sel ? sel.status : "NOT_REVIEWED";
  }

  function setSelection(designId, entry) {
    if (!entry) {
      delete state.selections[designId];
    } else {
      state.selections[designId] = entry;
    }
    state.dirty = true;
    localStorage.setItem(LOCAL_STORAGE_KEY, JSON.stringify(buildExportPayload()));
    updateMetricsAndNav();
    renderGallery();
    if (state.openDesignId === designId) {
      renderDrawer(designId);
    }
  }

  function buildExportPayload() {
    return {
      schemaVersion: 1,
      project: "GuTube",
      lastSaved: new Date().toISOString(),
      selections: state.selections,
    };
  }

  function renderOriginalPreviewInto(container, design) {
    container.innerHTML = "";
    if (design.originalSvg) {
      container.innerHTML = design.originalSvg;
      return;
    }
    if (design.originalRasterPath) {
      const img = document.createElement("img");
      img.loading = "lazy";
      img.alt = design.primaryResource;
      img.src = `/api/android-asset?path=${encodeURIComponent(design.originalRasterPath)}`;
      container.appendChild(img);
      return;
    }
    const span = document.createElement("span");
    span.className = "special-thumb-badge";
    span.textContent = design.assetType === "LOTTIE" ? "LOTTIE JSON"
      : design.assetType === "CANVAS" ? "CANVAS DRAW" : "COMPOSITE";
    container.appendChild(span);
  }

  async function renderAfterPreviewInto(container, design, sel) {
    container.innerHTML = "";
    if (!sel || sel.status === "NOT_REVIEWED") {
      const span = document.createElement("span");
      span.className = "not-selected-text";
      span.textContent = "Not selected";
      container.appendChild(span);
      return;
    }
    if (sel.status === "KEEP_ORIGINAL") {
      renderOriginalPreviewInto(container, design);
      return;
    }
    const icon = sel.selectedIcon;
    if (!icon) return;
    if (icon.assetType === "SVG" && icon.assetPath) {
      const svgText = await fetchSvgText(icon.assetPath);
      if (svgText) {
        const check = sanitizeSvgClientSide(svgText);
        if (check.ok) {
          container.innerHTML = check.svg;
          return;
        }
      }
    }
    if (icon.assetPath) {
      const img = document.createElement("img");
      img.loading = "lazy";
      img.alt = icon.name || design.canonicalKey;
      img.src = icon.assetPath;
      container.appendChild(img);
    }
  }

  function computeNavCounts() {
    const counts = {
      ALL: state.designs.length,
      NEEDS_REVIEW: 0,
      APPROVED: 0,
      KEEP_ORIGINAL: 0,
      CUSTOM_UPLOADS: 0,
      SHARED: 0,
      VIDEO: 0,
      MUSIC: 0,
      SPECIAL: 0,
      UNUSED: 0,
    };
    for (const d of state.designs) {
      const st = getStatus(d.id);
      const sel = getSelection(d.id);
      if (st === "NOT_REVIEWED") counts.NEEDS_REVIEW++;
      if (st === "APPROVED_REPLACE") counts.APPROVED++;
      if (st === "KEEP_ORIGINAL") counts.KEEP_ORIGINAL++;
      if (sel && sel.decision === "CUSTOM_UPLOAD") counts.CUSTOM_UPLOADS++;
      if (d.moduleOwnership === "SHARED") counts.SHARED++;
      if (d.moduleOwnership === "VIDEO") counts.VIDEO++;
      if (d.moduleOwnership === "MUSIC") counts.MUSIC++;
      if (d.isSpecial) counts.SPECIAL++;
      if (d.unusedStatus === "UNUSED") counts.UNUSED++;
    }
    return counts;
  }

  function updateMetricsAndNav() {
    const counts = computeNavCounts();
    const reviewed = counts.APPROVED + counts.KEEP_ORIGINAL;
    const total = state.designs.length;
    els.metricUniqueDesigns.textContent = String(total);
    els.metricTotalResources.textContent = String(state.meta.totalInventoriedEntries);
    els.metricReviewed.textContent = `${reviewed} / ${total}`;
    els.metricApproved.textContent = String(counts.APPROVED);
    els.metricKeep.textContent = String(counts.KEEP_ORIGINAL);
    els.progressBarFill.style.width = total ? `${Math.round((reviewed / total) * 100)}%` : "0%";
    els.unsavedIndicator.classList.toggle("hidden", !state.dirty);

    const navItems = [
      ["ALL", "All Icons", counts.ALL],
      ["NEEDS_REVIEW", "Needs Review", counts.NEEDS_REVIEW],
      ["APPROVED", "Approved", counts.APPROVED],
      ["KEEP_ORIGINAL", "Keep Original", counts.KEEP_ORIGINAL],
      ["CUSTOM_UPLOADS", "Custom Uploads", counts.CUSTOM_UPLOADS],
      ["SHARED", "Shared Icons", counts.SHARED],
      ["VIDEO", "Video Icons", counts.VIDEO],
      ["MUSIC", "Music Icons", counts.MUSIC],
      ["SPECIAL", "Special / Animated", counts.SPECIAL],
      ["UNUSED", "Unused Resources", counts.UNUSED],
    ];
    els.sidebarNav.innerHTML = "";
    for (const [key, label, count] of navItems) {
      const btn = document.createElement("button");
      btn.className = `nav-item${state.activeNav === key ? " active" : ""}`;
      btn.innerHTML = `<span>${label}</span><span class="nav-count">${count}</span>`;
      btn.addEventListener("click", () => {
        state.activeNav = key;
        state.batchPage = 0;
        els.studioSidebar.classList.remove("open");
        updateMetricsAndNav();
        applyFiltersAndRender();
      });
      els.sidebarNav.appendChild(btn);
    }
  }

  function applyFiltersAndRender() {
    const q = state.filters.search.trim().toLowerCase();
    let list = state.designs.filter((d) => {
      const st = getStatus(d.id);
      const sel = getSelection(d.id);
      if (state.activeNav === "NEEDS_REVIEW" && st !== "NOT_REVIEWED") return false;
      if (state.activeNav === "APPROVED" && st !== "APPROVED_REPLACE") return false;
      if (state.activeNav === "KEEP_ORIGINAL" && st !== "KEEP_ORIGINAL") return false;
      if (state.activeNav === "CUSTOM_UPLOADS" && !(sel && sel.decision === "CUSTOM_UPLOAD")) return false;
      if (state.activeNav === "SHARED" && d.moduleOwnership !== "SHARED") return false;
      if (state.activeNav === "VIDEO" && d.moduleOwnership !== "VIDEO") return false;
      if (state.activeNav === "MUSIC" && d.moduleOwnership !== "MUSIC") return false;
      if (state.activeNav === "SPECIAL" && !d.isSpecial) return false;
      if (state.activeNav === "UNUSED" && d.unusedStatus !== "UNUSED") return false;

      if (state.filters.module !== "ALL" && d.moduleOwnership !== state.filters.module) return false;
      if (state.filters.category !== "ALL" && d.category !== state.filters.category) return false;
      if (state.filters.status !== "ALL" && st !== state.filters.status) return false;
      if (state.filters.assetType !== "ALL" && d.assetType !== state.filters.assetType) return false;
      if (state.filters.duplicatesOnly && !d.duplicateGroup) return false;
      if (state.filters.specialOnly && !d.isSpecial) return false;

      if (q) {
        const hay = [
          d.canonicalKey,
          d.primaryResource,
          d.duplicateGroup || "",
          d.category,
          ...d.originalResources,
          ...d.usages.map((u) => `${u.file} ${u.component} ${u.context}`),
        ].join(" ").toLowerCase();
        if (!hay.includes(q)) return false;
      }
      return true;
    });

    if (state.filters.sort === "NAME_ASC") {
      list.sort((a, b) => a.canonicalKey.localeCompare(b.canonicalKey) || a.primaryResource.localeCompare(b.primaryResource));
    } else if (state.filters.sort === "UNREVIEWED_FIRST") {
      list.sort((a, b) => {
        const ra = getStatus(a.id) === "NOT_REVIEWED" ? 0 : 1;
        const rb = getStatus(b.id) === "NOT_REVIEWED" ? 0 : 1;
        return ra - rb || b.usageCount - a.usageCount;
      });
    } else {
      list.sort((a, b) => b.usageCount - a.usageCount || a.primaryResource.localeCompare(b.primaryResource));
    }

    state.filteredDesigns = list;
    const totalPages = Math.max(1, Math.ceil(list.length / BATCH_SIZE));
    if (state.batchPage >= totalPages) state.batchPage = totalPages - 1;
    renderGallery();
  }

  function statusBadgeHtml(status) {
    if (status === "APPROVED_REPLACE") return '<span class="badge badge-approved">Approved</span>';
    if (status === "KEEP_ORIGINAL") return '<span class="badge badge-keep">Keep Original</span>';
    return '<span class="badge badge-unreviewed">Not Reviewed</span>';
  }

  function renderGallery() {
    const list = state.filteredDesigns;
    const totalPages = Math.max(1, Math.ceil(list.length / BATCH_SIZE));
    const start = state.batchPage * BATCH_SIZE;
    const slice = list.slice(start, start + BATCH_SIZE);

    els.resultsCountLabel.textContent = `${list.length} designs`;
    els.batchPageLabel.textContent = `Batch ${state.batchPage + 1} of ${totalPages}`;
    els.prevBatchBtn.disabled = state.batchPage <= 0;
    els.nextBatchBtn.disabled = state.batchPage >= totalPages - 1;

    els.iconGrid.className = `icon-grid density-${state.filters.density}`;
    els.iconGrid.innerHTML = "";

    for (const d of slice) {
      const card = document.createElement("article");
      card.className = `icon-card${state.openDesignId === d.id ? " selected" : ""}`;
      const st = getStatus(d.id);
      const sel = getSelection(d.id);

      const compare = document.createElement("div");
      compare.className = "card-compare";

      const beforeSlot = document.createElement("div");
      beforeSlot.className = "card-slot";
      beforeSlot.innerHTML = '<span class="slot-label">BEFORE</span>';
      const beforeCanvas = document.createElement("div");
      beforeCanvas.className = "preview-canvas checkerboard";
      renderOriginalPreviewInto(beforeCanvas, d);
      beforeSlot.appendChild(beforeCanvas);

      const arrow = document.createElement("div");
      arrow.className = "card-arrow";
      arrow.textContent = "→";

      const afterSlot = document.createElement("div");
      afterSlot.className = "card-slot";
      afterSlot.innerHTML = '<span class="slot-label">AFTER</span>';
      const afterCanvas = document.createElement("div");
      afterCanvas.className = "preview-canvas checkerboard";
      renderAfterPreviewInto(afterCanvas, d, sel);
      afterSlot.appendChild(afterCanvas);

      compare.append(beforeSlot, arrow, afterSlot);

      const meta = document.createElement("div");
      meta.className = "card-meta";
      const dupBadge = d.duplicateGroup ? `<span class="badge">${d.duplicateGroup} (${d.originalResources.length})</span>` : "";
      const modClass = d.moduleOwnership === "SHARED" ? "badge-shared" : "";
      const specBadge = d.isSpecial ? '<span class="badge badge-special">SPECIAL ASSET</span>' : "";
      meta.innerHTML = `
        <div class="card-title-row">
          <span class="card-key">${d.canonicalKey}</span>
          ${statusBadgeHtml(st)}
        </div>
        <div class="card-res-names" title="${d.originalResources.join(", ")}">${d.originalResources.join(", ")}</div>
        <div class="card-badges">
          <span class="badge ${modClass}">${d.moduleOwnership}</span>
          <span class="badge">${d.category}</span>
          <span class="badge">${d.assetType}</span>
          <span class="badge">${d.usageCount} uses</span>
          ${dupBadge}
          ${specBadge}
        </div>
      `;

      card.append(compare, meta);
      card.addEventListener("click", () => openDrawer(d.id));
      els.iconGrid.appendChild(card);
    }
  }

  function openDrawer(designId) {
    state.openDesignId = designId;
    state.pendingCustomUpload = null;
    els.uploadPreviewBox.classList.add("hidden");
    els.uploadErrorBox.classList.add("hidden");
    els.selectionDrawer.classList.remove("hidden");
    renderGallery();
    renderDrawer(designId);
  }

  function closeDrawer() {
    state.openDesignId = null;
    els.selectionDrawer.classList.add("hidden");
    renderGallery();
  }

  function selectPhosphorOption(design, libIcon, variation) {
    setSelection(design.id, {
      status: "APPROVED_REPLACE",
      decision: "REPLACE",
      canonicalKey: design.canonicalKey,
      originalResources: design.originalResources,
      duplicateGroup: design.duplicateGroup,
      moduleOwnership: design.moduleOwnership,
      assetType: design.assetType,
      originalPath: design.originalPath,
      sizeToken: design.sizeToken,
      selectedIcon: {
        library: "Phosphor Icons",
        license: "MIT",
        name: libIcon.name,
        variant: variation.weight,
        assetType: "SVG",
        assetPath: variation.path,
      },
    });
  }

  async function renderVariationTiles(design, baseIcon, selectedSel) {
    els.drawerVariationsBox.innerHTML = "";
    if (!baseIcon || !baseIcon.variations || !baseIcon.variations.length) {
      els.drawerVariationsBox.innerHTML = '<p class="section-desc">No variations available for this entry.</p>';
      return;
    }
    for (const v of baseIcon.variations) {
      const btn = document.createElement("button");
      const isCurrent = selectedSel && selectedSel.status === "APPROVED_REPLACE"
        && selectedSel.selectedIcon
        && selectedSel.selectedIcon.name === baseIcon.name
        && selectedSel.selectedIcon.variant === v.weight;
      btn.className = `option-tile${isCurrent ? " active" : ""}`;
      btn.innerHTML = `<div class="mini-preview"></div><span>${v.weight}</span>`;
      const svgText = await fetchSvgText(v.path);
      if (svgText) btn.querySelector(".mini-preview").innerHTML = svgText;
      btn.addEventListener("click", () => selectPhosphorOption(design, baseIcon, v));
      els.drawerVariationsBox.appendChild(btn);
    }
  }

  async function renderAlternativeGrid(container, design, altList) {
    container.innerHTML = "";
    for (const alt of altList) {
      const btn = document.createElement("button");
      const sel = getSelection(design.id);
      const isCurrent = sel && sel.status === "APPROVED_REPLACE"
        && sel.selectedIcon && sel.selectedIcon.name === alt.name;
      btn.className = `option-tile${isCurrent ? " active" : ""}`;
      btn.innerHTML = `<div class="mini-preview"></div><span>${alt.name}</span>`;
      const svgText = await fetchSvgText(alt.path);
      if (svgText) btn.querySelector(".mini-preview").innerHTML = svgText;
      btn.addEventListener("click", () => {
        const chosenWeight = (alt.variations && alt.variations.find((w) => w.weight === "regular")) || alt.variations[0];
        selectPhosphorOption(design, alt, chosenWeight);
      });
      container.appendChild(btn);
    }
  }

  async function renderDrawer(designId) {
    const d = state.designs.find((x) => x.id === designId);
    if (!d) return;
    const sel = getSelection(d.id);

    els.drawerEyebrow.textContent = `${d.category} · ${d.sizeToken}`;
    els.drawerTitle.textContent = d.canonicalKey;

    renderOriginalPreviewInto(els.drawerBeforePreview, d);
    els.drawerBeforeMeta.textContent = `${d.primaryResource} (${d.assetType})`;

    await renderAfterPreviewInto(els.drawerAfterPreview, d, sel);
    els.drawerAfterMeta.textContent = sel
      ? (sel.status === "KEEP_ORIGINAL" ? "Keep Original"
        : sel.selectedIcon ? `${sel.selectedIcon.library} · ${sel.selectedIcon.name} (${sel.selectedIcon.variant || sel.selectedIcon.assetType})` : "Selected")
      : "Not selected";

    if (d.isSpecial) {
      els.drawerSpecialNotice.textContent = `SPECIAL ASSET: ${d.specialReason} Do not replace with a static SVG blindly.`;
      els.drawerSpecialNotice.classList.remove("hidden");
    } else {
      els.drawerSpecialNotice.classList.add("hidden");
    }

    if (d.moduleOwnership === "SHARED") {
      els.drawerSharedNotice.textContent = "SHARED ICON: Changes affect both GuTube Video and GuTube Music.";
      els.drawerSharedNotice.classList.remove("hidden");
    } else {
      els.drawerSharedNotice.classList.add("hidden");
    }

    els.drawerIdentityMeta.innerHTML = `
      <dt>Resources</dt><dd><code>${d.originalResources.join(", ")}</code></dd>
      <dt>Canonical Key</dt><dd><code>${d.canonicalKey}</code></dd>
      <dt>Duplicate Group</dt><dd>${d.duplicateGroup || "None"}</dd>
      <dt>Module Scope</dt><dd>${d.moduleOwnership} (source: ${d.sourceModule})</dd>
      <dt>Original Path</dt><dd><code>${d.originalPath || "N/A"}</code></dd>
      <dt>Dimensions</dt><dd>${d.dimensions || "Unresolved / Dynamic"} → <strong>${d.sizeToken}</strong></dd>
      <dt>Status</dt><dd>${getStatus(d.id)}</dd>
    `;

    els.drawerUsageSummary.textContent = `Known usage locations (${d.usageCount})`;
    els.drawerUsageList.innerHTML = d.usages.length
      ? d.usages.map((u) => `<li><strong>${u.type}</strong> · <code>${u.component}</code> (${u.scope}): ${u.context} <em>[${u.notes}]</em></li>`).join("")
      : "<li>No runtime references found (unused resource).</li>";

    // Recommended
    els.drawerRecommendedBox.innerHTML = "";
    if (d.recommended) {
      const rec = d.recommended;
      const box = document.createElement("div");
      box.className = "recommended-card";
      box.innerHTML = `
        <div class="preview-canvas checkerboard" id="recPreviewCanvas"></div>
        <div class="recommended-info">
          <div><strong>${rec.name}</strong> (${rec.weight})</div>
          <div>${rec.library} · License: ${rec.license}</div>
          <div>Match: <strong>${rec.confidence === "exact" ? "Exact match" : "Suggested alternative"}</strong></div>
          <div><code>${rec.path}</code></div>
          <div class="action-row" style="margin-top:6px;">
            <button type="button" class="btn-primary" id="selectRecBtn">Select Replacement</button>
          </div>
        </div>
      `;
      els.drawerRecommendedBox.appendChild(box);
      const recSvg = await fetchSvgText(rec.path);
      if (recSvg) box.querySelector("#recPreviewCanvas").innerHTML = recSvg;
      box.querySelector("#selectRecBtn").addEventListener("click", () => {
        const w = rec.variations.find((x) => x.weight === rec.weight) || rec.variations[0];
        selectPhosphorOption(d, rec, w);
      });
    } else {
      els.drawerRecommendedBox.innerHTML = `<p class="section-desc">${d.isSpecial
        ? "Special asset — Keep Original is recommended."
        : "No automatic exact Phosphor mapping. Search Alternative Icons below or upload a custom icon."}</p>`;
    }

    // Variations for active Phosphor icon or recommended icon
    let activePhosphor = d.recommended;
    if (sel && sel.selectedIcon && sel.selectedIcon.library === "Phosphor Icons") {
      const catHit = state.phosphorCatalog.find((p) => p.name === sel.selectedIcon.name);
      if (catHit) activePhosphor = catHit;
    }
    await renderVariationTiles(d, activePhosphor, sel);
    await renderAlternativeGrid(els.drawerAlternativesBox, d, d.alternatives || []);
  }

  async function handleCustomFile(file) {
    els.uploadErrorBox.classList.add("hidden");
    els.uploadPreviewBox.classList.add("hidden");
    if (!file) return;
    const ext = file.name.split(".").pop().toLowerCase();
    if (!["svg", "png", "webp", "jpg", "jpeg"].includes(ext)) {
      els.uploadErrorBox.textContent = "Unsupported file type. Upload SVG, PNG, WebP, or JPG.";
      els.uploadErrorBox.classList.remove("hidden");
      return;
    }

    let payload;
    if (ext === "svg") {
      const text = await file.text();
      const check = sanitizeSvgClientSide(text);
      if (!check.ok) {
        els.uploadErrorBox.textContent = check.error;
        els.uploadErrorBox.classList.remove("hidden");
        return;
      }
      payload = { filename: file.name, isBase64: false, content: text };
    } else {
      const buf = await file.arrayBuffer();
      const bytes = new Uint8Array(buf);
      let bin = "";
      for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
      payload = { filename: file.name, isBase64: true, content: btoa(bin) };
    }

    try {
      const res = await fetch("/api/custom-upload", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const data = await res.json();
      if (!res.ok || !data.ok) {
        els.uploadErrorBox.textContent = data.error || "Upload validation failed.";
        els.uploadErrorBox.classList.remove("hidden");
        return;
      }
      state.pendingCustomUpload = data;
      els.uploadPreviewCanvas.innerHTML = "";
      if (data.assetType === "SVG" && data.svgText) {
        els.uploadPreviewCanvas.innerHTML = sanitizeSvgClientSide(data.svgText).svg;
      } else {
        const img = document.createElement("img");
        img.src = data.relativePath;
        img.alt = data.filename;
        els.uploadPreviewCanvas.appendChild(img);
      }
      els.uploadFileName.textContent = data.filename;
      els.uploadFileMeta.textContent = `${data.fileType} (${data.assetType}) · ${data.size} bytes · sha256:${data.hash.slice(0, 12)}`;
      els.uploadPreviewBox.classList.remove("hidden");
    } catch (err) {
      els.uploadErrorBox.textContent = `Server unavailable for disk upload: ${err.message}`;
      els.uploadErrorBox.classList.remove("hidden");
    }
  }

  async function saveChangesToDisk() {
    const payload = buildExportPayload();
    localStorage.setItem(LOCAL_STORAGE_KEY, JSON.stringify(payload));
    try {
      const res = await fetch("/api/selections", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(payload),
      });
      const data = await res.json();
      if (!res.ok || !data.ok) throw new Error(data.error || "Save failed");
      state.dirty = false;
      updateMetricsAndNav();
      els.footerSaveStatus.textContent = `Saved ${data.count} selections to icon-selection-data.json at ${new Date().toLocaleTimeString()}`;
    } catch (err) {
      els.footerSaveStatus.textContent = `Disk save unavailable (${err.message}). Use Export JSON to download.`;
    }
  }

  function exportJsonDownload() {
    const blob = new Blob([JSON.stringify(buildExportPayload(), null, 2)], { type: "application/json" });
    const a = document.createElement("a");
    a.href = URL.createObjectURL(blob);
    a.download = "icon-selection-data.json";
    a.click();
    URL.revokeObjectURL(a.href);
    els.footerSaveStatus.textContent = "Exported icon-selection-data.json";
  }

  function bindEvents() {
    els.sidebarToggleBtn.addEventListener("click", () => els.studioSidebar.classList.toggle("open"));
    els.closeDrawerBtn.addEventListener("click", closeDrawer);

    els.searchInput.addEventListener("input", (e) => { state.filters.search = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterModule.addEventListener("change", (e) => { state.filters.module = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterCategory.addEventListener("change", (e) => { state.filters.category = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterStatus.addEventListener("change", (e) => { state.filters.status = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterAssetType.addEventListener("change", (e) => { state.filters.assetType = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterDuplicatesOnly.addEventListener("change", (e) => { state.filters.duplicatesOnly = e.target.checked; state.batchPage = 0; applyFiltersAndRender(); });
    els.filterSpecialOnly.addEventListener("change", (e) => { state.filters.specialOnly = e.target.checked; state.batchPage = 0; applyFiltersAndRender(); });
    els.sortSelect.addEventListener("change", (e) => { state.filters.sort = e.target.value; state.batchPage = 0; applyFiltersAndRender(); });
    els.densitySelect.addEventListener("change", (e) => { state.filters.density = e.target.value; renderGallery(); });

    els.prevBatchBtn.addEventListener("click", () => { if (state.batchPage > 0) { state.batchPage--; renderGallery(); els.galleryScroll.scrollTop = 0; } });
    els.nextBatchBtn.addEventListener("click", () => {
      const total = Math.ceil(state.filteredDesigns.length / BATCH_SIZE);
      if (state.batchPage < total - 1) { state.batchPage++; renderGallery(); els.galleryScroll.scrollTop = 0; }
    });

    els.keepOriginalBtn.addEventListener("click", () => {
      const d = state.designs.find((x) => x.id === state.openDesignId);
      if (!d) return;
      setSelection(d.id, {
        status: "KEEP_ORIGINAL",
        decision: "KEEP_ORIGINAL",
        canonicalKey: d.canonicalKey,
        originalResources: d.originalResources,
        duplicateGroup: d.duplicateGroup,
        moduleOwnership: d.moduleOwnership,
        assetType: d.assetType,
        originalPath: d.originalPath,
        sizeToken: d.sizeToken,
      });
    });

    els.resetSelectionBtn.addEventListener("click", () => {
      if (state.openDesignId) setSelection(state.openDesignId, null);
    });

    els.drawerPrevBtn.addEventListener("click", () => stepDrawer(-1));
    els.drawerNextBtn.addEventListener("click", () => stepDrawer(1));

    els.phosphorSearchInput.addEventListener("input", (e) => {
      const d = state.designs.find((x) => x.id === state.openDesignId);
      if (!d) return;
      const q = e.target.value.trim().toLowerCase();
      if (!q) { els.phosphorSearchResults.innerHTML = ""; return; }
      const hits = state.phosphorCatalog.filter((p) => p.name.includes(q)).slice(0, 12);
      renderAlternativeGrid(els.phosphorSearchResults, d, hits);
    });

    els.uploadTriggerBtn.addEventListener("click", () => els.customFileInput.click());
    els.customFileInput.addEventListener("change", (e) => handleCustomFile(e.target.files[0]));
    els.uploadDropzone.addEventListener("dragover", (e) => { e.preventDefault(); els.uploadDropzone.classList.add("dragover"); });
    els.uploadDropzone.addEventListener("dragleave", () => els.uploadDropzone.classList.remove("dragover"));
    els.uploadDropzone.addEventListener("drop", (e) => {
      e.preventDefault();
      els.uploadDropzone.classList.remove("dragover");
      handleCustomFile(e.dataTransfer.files[0]);
    });

    els.selectCustomBtn.addEventListener("click", () => {
      const d = state.designs.find((x) => x.id === state.openDesignId);
      const up = state.pendingCustomUpload;
      if (!d || !up) return;
      setSelection(d.id, {
        status: "APPROVED_REPLACE",
        decision: "CUSTOM_UPLOAD",
        canonicalKey: d.canonicalKey,
        originalResources: d.originalResources,
        duplicateGroup: d.duplicateGroup,
        moduleOwnership: d.moduleOwnership,
        assetType: d.assetType,
        originalPath: d.originalPath,
        sizeToken: d.sizeToken,
        selectedIcon: {
          library: "Custom Upload",
          name: up.filename,
          variant: up.fileType,
          assetType: up.assetType,
          assetPath: up.relativePath,
          hash: up.hash,
        },
      });
      els.uploadPreviewBox.classList.add("hidden");
      state.pendingCustomUpload = null;
    });

    els.cancelCustomBtn.addEventListener("click", () => {
      els.uploadPreviewBox.classList.add("hidden");
      state.pendingCustomUpload = null;
    });

    els.removeCustomBtn.addEventListener("click", async () => {
      const up = state.pendingCustomUpload;
      if (up && up.relativePath) {
        await fetch(`/api/custom-upload?path=${encodeURIComponent(up.relativePath)}`, { method: "DELETE" }).catch(() => {});
      }
      els.uploadPreviewBox.classList.add("hidden");
      state.pendingCustomUpload = null;
    });

    els.saveChangesBtn.addEventListener("click", saveChangesToDisk);
    els.exportJsonBtn.addEventListener("click", exportJsonDownload);
    els.importJsonBtn.addEventListener("click", () => els.importJsonInput.click());
    els.importJsonInput.addEventListener("change", async (e) => {
      const file = e.target.files[0];
      if (!file) return;
      try {
        const parsed = JSON.parse(await file.text());
        if (!parsed || typeof parsed !== "object" || typeof parsed.selections !== "object") {
          throw new Error("Missing selections object.");
        }
        state.selections = parsed.selections;
        state.dirty = true;
        updateMetricsAndNav();
        applyFiltersAndRender();
        if (state.openDesignId) renderDrawer(state.openDesignId);
        els.footerSaveStatus.textContent = `Imported ${Object.keys(state.selections).length} selections (click Save Changes to persist to disk).`;
      } catch (err) {
        els.footerSaveStatus.textContent = `Import failed: ${err.message}`;
      }
    });

    document.addEventListener("keydown", (e) => {
      if (!state.openDesignId) return;
      if (e.target && ["INPUT", "SELECT", "TEXTAREA"].includes(e.target.tagName)) return;
      if (e.key === "Escape") closeDrawer();
      if (e.key === "ArrowLeft") stepDrawer(-1);
      if (e.key === "ArrowRight") stepDrawer(1);
    });

    window.addEventListener("beforeunload", (e) => {
      if (state.dirty) {
        e.preventDefault();
        e.returnValue = "";
      }
    });
  }

  function stepDrawer(delta) {
    const list = state.filteredDesigns;
    const idx = list.findIndex((d) => d.id === state.openDesignId);
    if (idx < 0) return;
    const next = list[idx + delta];
    if (next) openDrawer(next.id);
  }

  async function bootstrap() {
    initDomRefs();
    bindEvents();
    const [invRes, catRes, selRes] = await Promise.all([
      fetch("data/studio-inventory.json"),
      fetch("data/phosphor-catalog.json"),
      fetch("/api/selections").catch(() => null),
    ]);
    const inv = await invRes.json();
    state.meta = inv.meta;
    state.designs = inv.designs;
    state.phosphorCatalog = await catRes.json();

    if (selRes && selRes.ok) {
      const saved = await selRes.json();
      state.selections = saved.selections || {};
    } else {
      state.serverAvailable = false;
      const cached = localStorage.getItem(LOCAL_STORAGE_KEY);
      if (cached) state.selections = JSON.parse(cached).selections || {};
    }

    const cats = [...new Set(state.designs.map((d) => d.category))].sort();
    for (const c of cats) {
      const opt = document.createElement("option");
      opt.value = c;
      opt.textContent = c;
      els.filterCategory.appendChild(opt);
    }

    updateMetricsAndNav();
    applyFiltersAndRender();
  }

  bootstrap();
})();
