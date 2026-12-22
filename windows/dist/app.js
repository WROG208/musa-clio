"use strict";
/* Musa Clio — the Disk (Windows build).
   Mirrors the Android build: up to 6 user-created profiles on a ring around
   Clio's hub; tap selects, double-tap or ENTER opens, right-click (or a
   long press) offers Open / Edit / Delete; the dashed orb adds a profile. */

const invoke = window.__TAURI__.core.invoke;
const MAX_PROFILES = 6;
const DEFAULT_URL = "https://muse.ai";

let profiles = [];
let settings = { theme: "system", updateSource: "", selectedId: null };
let selectedIndex = 0;
let editingId = null;      // profile id in the dialog, null when creating
let menuForIndex = -1;     // orb the context menu belongs to

const $ = (id) => document.getElementById(id);
const diskEl = $("disk");

/* ---------------- theme ---------------- */

function resolvedTheme() {
  if (settings.theme === "light" || settings.theme === "dark") return settings.theme;
  return window.matchMedia("(prefers-color-scheme: light)").matches ? "light" : "dark";
}

function applyTheme() {
  document.documentElement.dataset.theme = resolvedTheme();
  document.querySelectorAll("#theme-seg button").forEach((b) => {
    b.classList.toggle("on", b.dataset.themeMode === settings.theme);
  });
}

window.matchMedia("(prefers-color-scheme: light)").addEventListener("change", () => {
  if (settings.theme === "system") applyTheme();
});

/* ---------------- data ---------------- */

async function refresh() {
  profiles = await invoke("list_profiles");
  settings = await invoke("get_settings");
  if (settings.selectedId) {
    const idx = profiles.findIndex((p) => p.id === settings.selectedId);
    if (idx >= 0) selectedIndex = idx;
  }
  if (selectedIndex >= profiles.length) selectedIndex = Math.max(0, profiles.length - 1);
  applyTheme();
  renderDisk();
}

async function persistSelection() {
  const sel = profiles[selectedIndex];
  settings.selectedId = sel ? sel.id : null;
  await invoke("save_settings", { settings: settingsForSave() });
}

function settingsForSave() {
  // Rust preserves its own bookkeeping fields; send only what the UI owns.
  return {
    theme: settings.theme,
    updateSource: settings.updateSource,
    selectedId: settings.selectedId,
    pendingDeletions: settings.pendingDeletions || [],
  };
}

/* ---------------- the disk ---------------- */

function layoutDisk() {
  const wrap = document.querySelector(".disk-wrap");
  const size = Math.max(300, Math.min(wrap.clientWidth - 30, wrap.clientHeight - 8, 560));
  diskEl.style.width = size + "px";
  diskEl.style.height = size + "px";
  const hub = diskEl.querySelector(".hub");
  const hubSize = size * 0.34;
  hub.style.width = hubSize + "px";
  hub.style.height = hubSize + "px";

  const count = profiles.length + (profiles.length < MAX_PROFILES ? 1 : 0);
  const ringR = size * 0.365; // the Android DiskView ratio
  const orbR = Math.max(30, size * 0.105);
  diskEl.querySelectorAll(".orb").forEach((orb, i) => {
    const angle = -Math.PI / 2 + (i * 2 * Math.PI) / count;
    orb.style.left = size / 2 + ringR * Math.cos(angle) + "px";
    orb.style.top = size / 2 + ringR * Math.sin(angle) + "px";
    orb.style.width = orbR * 2 + "px";
    orb.style.height = orbR * 2 + "px";
    orb.style.fontSize = Math.round(orbR * 0.72) + "px";
  });
}

function renderDisk() {
  diskEl.querySelectorAll(".orb").forEach((o) => o.remove());

  profiles.forEach((p, i) => {
    const orb = document.createElement("div");
    orb.className = "orb" + (i === selectedIndex ? " selected" : "");
    orb.title = p.name;
    if (p.photoDataUrl) {
      const img = document.createElement("img");
      img.src = p.photoDataUrl;
      img.alt = "";
      orb.appendChild(img);
    } else {
      orb.textContent = (p.name.trim().charAt(0) || "?").toUpperCase();
    }
    const label = document.createElement("span");
    label.className = "orb-name";
    label.textContent = p.name.toUpperCase();
    orb.appendChild(label);

    orb.addEventListener("click", () => {
      if (selectedIndex === i) return;
      selectedIndex = i;
      renderDisk();
      persistSelection();
    });
    orb.addEventListener("dblclick", () => openSelected());
    orb.addEventListener("contextmenu", (ev) => {
      ev.preventDefault();
      selectedIndex = i;
      renderDisk();
      persistSelection();
      showOrbMenu(i, ev.clientX, ev.clientY);
    });
    let pressTimer = null;
    orb.addEventListener("pointerdown", (ev) => {
      pressTimer = setTimeout(() => showOrbMenu(i, ev.clientX, ev.clientY), 600);
    });
    ["pointerup", "pointerleave", "pointercancel"].forEach((t) =>
      orb.addEventListener(t, () => clearTimeout(pressTimer))
    );
    diskEl.appendChild(orb);
  });

  if (profiles.length < MAX_PROFILES) {
    const add = document.createElement("div");
    add.className = "orb add";
    add.textContent = "+";
    add.title = "New profile";
    add.addEventListener("click", () => openProfileDialog(null));
    diskEl.appendChild(add);
  }

  const sel = profiles[selectedIndex];
  $("sel-name").textContent = sel ? sel.name.toUpperCase() : "NO PROFILES YET";
  $("sel-url").textContent = sel ? sel.url : "Use the + orb to create your first profile";
  $("enter-btn").disabled = !sel;
  $("profile-count").textContent =
    profiles.length + " OF " + MAX_PROFILES + " SLOTS · RIGHT-CLICK AN ORB FOR OPTIONS";
  layoutDisk();
}

async function openSelected() {
  const sel = profiles[selectedIndex];
  if (!sel) return;
  try {
    await invoke("open_profile", { id: sel.id });
  } catch (e) {
    toast(String(e));
  }
}

$("enter-btn").addEventListener("click", openSelected);
window.addEventListener("resize", layoutDisk);

/* ---------------- orb menu ---------------- */

function showOrbMenu(index, x, y) {
  menuForIndex = index;
  const menu = $("orb-menu");
  menu.classList.remove("hidden");
  menu.style.left = Math.min(x, window.innerWidth - 160) + "px";
  menu.style.top = Math.min(y, window.innerHeight - 140) + "px";
}
function hideOrbMenu() {
  $("orb-menu").classList.add("hidden");
  menuForIndex = -1;
}
document.addEventListener("click", (ev) => {
  if (!$("orb-menu").contains(ev.target)) hideOrbMenu();
});
$("orb-menu").querySelectorAll("button").forEach((b) => {
  b.addEventListener("click", async () => {
    const p = profiles[menuForIndex];
    const act = b.dataset.act;
    hideOrbMenu();
    if (!p) return;
    if (act === "open") {
      selectedIndex = profiles.indexOf(p);
      openSelected();
    } else if (act === "edit") {
      openProfileDialog(p);
    } else if (act === "delete") {
      if (confirm("Delete " + p.name + "? Her sign-in and saved session go with her profile.")) {
        try {
          await invoke("delete_profile", { id: p.id });
          await refresh();
        } catch (e) {
          toast(String(e));
        }
      }
    }
  });
});

/* ---------------- profile dialog ---------------- */

function openProfileDialog(profile) {
  editingId = profile ? profile.id : null;
  $("pd-title").textContent = profile ? "Edit profile" : "New profile";
  $("pd-name").value = profile ? profile.name : "";
  $("pd-url").value = profile ? profile.url : DEFAULT_URL;
  $("pd-error").classList.add("hidden");
  setDialogPhoto(profile);
  $("profile-dialog").classList.remove("hidden");
  $("pd-name").focus();
}

function setDialogPhoto(profile) {
  const has = profile && profile.photoDataUrl;
  $("pd-photo-preview").classList.toggle("hidden", !has);
  $("pd-photo-letter").classList.toggle("hidden", !!has);
  if (has) $("pd-photo-preview").src = profile.photoDataUrl;
  $("pd-photo-letter").textContent =
    (($("pd-name").value || "?").trim().charAt(0) || "?").toUpperCase();
  const showPhotoBtns = !!profile; // photos attach to a saved profile
  $("pd-photo-pick").style.display = showPhotoBtns ? "" : "none";
  $("pd-photo-remove").style.display = showPhotoBtns && has ? "" : "none";
}

$("pd-name").addEventListener("input", () => {
  if (!editingId) setDialogPhoto(null);
});
$("pd-cancel").addEventListener("click", () => $("profile-dialog").classList.add("hidden"));

$("pd-save").addEventListener("click", async () => {
  const name = $("pd-name").value.trim();
  const url = $("pd-url").value.trim() || DEFAULT_URL;
  const err = $("pd-error");
  try {
    if (editingId) {
      await invoke("update_profile", { id: editingId, name: name, url: url });
    } else {
      await invoke("create_profile", { name: name, url: url });
    }
    $("profile-dialog").classList.add("hidden");
    await refresh();
  } catch (e) {
    err.textContent = String(e);
    err.classList.remove("hidden");
  }
});

$("pd-photo-pick").addEventListener("click", async () => {
  if (!editingId) return;
  try {
    const view = await invoke("pick_profile_photo", { id: editingId });
    if (view) {
      const idx = profiles.findIndex((p) => p.id === editingId);
      if (idx >= 0) profiles[idx] = view;
      setDialogPhoto(view);
      renderDisk();
    }
  } catch (e) {
    toast(String(e));
  }
});

$("pd-photo-remove").addEventListener("click", async () => {
  if (!editingId) return;
  try {
    const view = await invoke("remove_profile_photo", { id: editingId });
    const idx = profiles.findIndex((p) => p.id === editingId);
    if (idx >= 0) profiles[idx] = view;
    setDialogPhoto(view);
    renderDisk();
  } catch (e) {
    toast(String(e));
  }
});

/* ---------------- settings + updates ---------------- */

$("settings-btn").addEventListener("click", () => {
  $("set-update-source").value = settings.updateSource || "";
  $("set-version").textContent = "Musa Clio 1.2 — Windows";
  $("set-update-status").classList.add("hidden");
  $("set-install").classList.add("hidden");
  $("settings-dialog").classList.remove("hidden");
});
$("set-close").addEventListener("click", async () => {
  settings.updateSource = $("set-update-source").value.trim();
  await invoke("save_settings", { settings: settingsForSave() });
  $("settings-dialog").classList.add("hidden");
});

function showUpdateStatus(text) {
  const el = $("set-update-status");
  el.textContent = text;
  el.classList.remove("hidden");
}

$("set-check").addEventListener("click", async () => {
  settings.updateSource = $("set-update-source").value.trim();
  await invoke("save_settings", { settings: settingsForSave() });
  showUpdateStatus("Checking…");
  $("set-install").classList.add("hidden");
  try {
    const report = await invoke("check_for_updates");
    let text = report.message;
    if (report.notes) text += "\n" + report.notes;
    showUpdateStatus(text);
    if (report.status === "found") $("set-install").classList.remove("hidden");
  } catch (e) {
    showUpdateStatus("The update check failed: " + String(e));
  }
});

$("set-install").addEventListener("click", async () => {
  showUpdateStatus("Downloading and installing the update… Musa Clio will restart.");
  try {
    const report = await invoke("install_update");
    showUpdateStatus(report.message);
    $("set-install").classList.add("hidden");
  } catch (e) {
    showUpdateStatus("The update could not be installed: " + String(e));
  }
});

/* ---------------- theme segmented control ---------------- */

$("theme-seg").querySelectorAll("button").forEach((b) => {
  b.addEventListener("click", async () => {
    settings.theme = b.dataset.themeMode;
    applyTheme();
    await invoke("save_settings", { settings: settingsForSave() });
  });
});

/* ---------------- splash + toast ---------------- */

let toastTimer = null;
function toast(text) {
  const el = $("toast");
  el.textContent = text;
  el.classList.remove("hidden");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.add("hidden"), 4200);
}

function leaveSplash() {
  const splash = $("splash");
  if (!splash || splash.classList.contains("leaving")) return;
  splash.classList.add("leaving");
  setTimeout(() => {
    splash.classList.add("hidden");
    $("disk-view").classList.remove("hidden");
    layoutDisk();
  }, 360);
}
$("splash").addEventListener("click", leaveSplash);
setTimeout(leaveSplash, 1500); // the Android splash timing, near enough

refresh().catch((e) => toast(String(e)));
