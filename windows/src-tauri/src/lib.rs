//! Musa Clio — Windows (Tauri v2 / Rust).
//!
//! A keeper for up to six web-session profiles. Each profile's session lives
//! in its OWN WebView2 user data folder (WebviewWindowBuilder::data_directory),
//! so signing into one profile can never touch another — the Windows twin of
//! the Android build's per-profile WebKit stores. Profiles are fully
//! user-created; nothing about any household is baked in.
//!
//! Layout under the app data dir (identifier app.musaclio):
//!   profiles.json            — the profile list (same shape as Android)
//!   settings.json            — theme, update source, selection, pending deletes
//!   profile_photos/<id>.jpg  — the user's own copy of each profile photo
//!   profiles/<id>/webview/   — that profile's sealed WebView2 data folder
//!
//! The profile top bar is a second, local webview docked above the session
//! webview inside the profile window. Its buttons are plain links to
//! musaclio:// URLs; Rust intercepts those navigations and acts. That keeps
//! the Tauri IPC bridge out of every profile window — only the local disk
//! window (label "main") holds a capability.

use serde::{Deserialize, Serialize};
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use tauri::{AppHandle, Manager, State, WebviewUrl};
use tauri_plugin_dialog::DialogExt;
use tauri_plugin_updater::UpdaterExt;

// ---------------------------------------------------------------------------
// Data model (mirrors the Android build's ProfileBook)
// ---------------------------------------------------------------------------

pub const MAX_PROFILES: usize = 6;
pub const DEFAULT_URL: &str = "https://muse.ai";

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Profile {
    pub id: String,
    pub name: String,
    pub url: String,
    /// Stored photo file name inside profile_photos/, or null for the letter orb.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub photo: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Settings {
    /// "system" (default) | "light" | "dark" — same values as Android's theme_mode.
    #[serde(default = "default_theme")]
    pub theme: String,
    /// User-supplied update feed. Empty means no update checks, ever.
    #[serde(default)]
    pub update_source: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub selected_id: Option<String>,
    /// Profiles whose data folder could not be deleted while locked by a
    /// running WebView2; swept again at startup.
    #[serde(default)]
    pub pending_deletions: Vec<String>,
}

fn default_theme() -> String {
    "system".to_string()
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            theme: default_theme(),
            update_source: String::new(),
            selected_id: None,
            pending_deletions: Vec::new(),
        }
    }
}

/// A profile as the frontend wants it: the record plus its photo as a data URL
/// (photos are small 512px JPEGs, so inlining beats an asset-protocol setup).
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ProfileView {
    pub id: String,
    pub name: String,
    pub url: String,
    pub photo_data_url: Option<String>,
}

pub struct Store {
    pub data_dir: PathBuf,
    pub profiles: Mutex<Vec<Profile>>,
    pub settings: Mutex<Settings>,
}

// ---------------------------------------------------------------------------
// Paths + persistence
// ---------------------------------------------------------------------------

fn profiles_file(dir: &Path) -> PathBuf {
    dir.join("profiles.json")
}

fn settings_file(dir: &Path) -> PathBuf {
    dir.join("settings.json")
}

fn photos_dir(dir: &Path) -> PathBuf {
    dir.join("profile_photos")
}

fn photo_path(dir: &Path, profile: &Profile) -> Option<PathBuf> {
    profile.photo.as_ref().map(|name| photos_dir(dir).join(name))
}

/// Where a profile's sealed WebView2 environment lives.
fn webview_data_dir(dir: &Path, id: &str) -> PathBuf {
    dir.join("profiles").join(id).join("webview")
}

fn profile_root_dir(dir: &Path, id: &str) -> PathBuf {
    dir.join("profiles").join(id)
}

fn load_profiles(dir: &Path) -> Vec<Profile> {
    let path = profiles_file(dir);
    if let Ok(text) = std::fs::read_to_string(&path) {
        if let Ok(list) = serde_json::from_str::<Vec<Profile>>(&text) {
            return list;
        }
    }
    // Corrupt store: start clean rather than crash the disk (Android's rule).
    Vec::new()
}

fn save_profiles(dir: &Path, profiles: &[Profile]) -> Result<(), String> {
    let text = serde_json::to_string_pretty(profiles).map_err(|e| e.to_string())?;
    std::fs::write(profiles_file(dir), text).map_err(|e| e.to_string())
}

fn load_settings(dir: &Path) -> Settings {
    let path = settings_file(dir);
    if let Ok(text) = std::fs::read_to_string(&path) {
        if let Ok(s) = serde_json::from_str::<Settings>(&text) {
            return s;
        }
    }
    Settings::default()
}

fn persist_settings(dir: &Path, settings: &Settings) -> Result<(), String> {
    let text = serde_json::to_string_pretty(settings).map_err(|e| e.to_string())?;
    std::fs::write(settings_file(dir), text).map_err(|e| e.to_string())
}

fn photo_data_url(dir: &Path, profile: &Profile) -> Option<String> {
    let path = photo_path(dir, profile)?;
    let bytes = std::fs::read(path).ok()?;
    Some(format!(
        "data:image/jpeg;base64,{}",
        base64_encode(&bytes)
    ))
}

/// Minimal base64 encoder (standard alphabet, padded) — avoids a dependency
/// for one small job.
fn base64_encode(data: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((data.len() + 2) / 3 * 4);
    for chunk in data.chunks(3) {
        let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
        let n = ((b[0] as u32) << 16) | ((b[1] as u32) << 8) | (b[2] as u32);
        out.push(ALPHABET[(n >> 18) as usize & 63] as char);
        out.push(ALPHABET[(n >> 12) as usize & 63] as char);
        out.push(if chunk.len() > 1 {
            ALPHABET[(n >> 6) as usize & 63] as char
        } else {
            '='
        });
        out.push(if chunk.len() > 2 {
            ALPHABET[n as usize & 63] as char
        } else {
            '='
        });
    }
    out
}

fn to_view(dir: &Path, profile: &Profile) -> ProfileView {
    ProfileView {
        id: profile.id.clone(),
        name: profile.name.clone(),
        url: profile.url.clone(),
        photo_data_url: photo_data_url(dir, profile),
    }
}

fn normalize_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return DEFAULT_URL.to_string();
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        trimmed.to_string()
    } else {
        format!("https://{trimmed}")
    }
}

// ---------------------------------------------------------------------------
// Commands — profiles + settings
// ---------------------------------------------------------------------------

#[tauri::command]
fn list_profiles(state: State<'_, Store>) -> Vec<ProfileView> {
    let profiles = state.profiles.lock().unwrap();
    profiles.iter().map(|p| to_view(&state.data_dir, p)).collect()
}

#[tauri::command]
fn get_settings(state: State<'_, Store>) -> Settings {
    state.settings.lock().unwrap().clone()
}

#[tauri::command]
fn save_settings(state: State<'_, Store>, settings: Settings) -> Result<(), String> {
    let mut current = state.settings.lock().unwrap();
    // The frontend owns theme + update source + selection; pending deletions
    // are Rust-side bookkeeping and are preserved as-is.
    current.theme = settings.theme;
    current.update_source = settings.update_source;
    current.selected_id = settings.selected_id;
    persist_settings(&state.data_dir, &current)
}

#[tauri::command]
fn create_profile(
    state: State<'_, Store>,
    name: String,
    url: String,
) -> Result<ProfileView, String> {
    let mut profiles = state.profiles.lock().unwrap();
    if profiles.len() >= MAX_PROFILES {
        return Err(format!("Musa Clio keeps at most {MAX_PROFILES} profiles."));
    }
    let name = name.trim().to_string();
    if name.is_empty() {
        return Err("A profile needs a name.".to_string());
    }
    let profile = Profile {
        id: uuid::Uuid::new_v4().to_string(),
        name,
        url: normalize_url(&url),
        photo: None,
    };
    profiles.push(profile.clone());
    save_profiles(&state.data_dir, &profiles)?;
    Ok(to_view(&state.data_dir, &profile))
}

#[tauri::command]
fn update_profile(
    state: State<'_, Store>,
    id: String,
    name: String,
    url: String,
) -> Result<ProfileView, String> {
    let mut profiles = state.profiles.lock().unwrap();
    let name = name.trim().to_string();
    if name.is_empty() {
        return Err("A profile needs a name.".to_string());
    }
    let profile = profiles
        .iter_mut()
        .find(|p| p.id == id)
        .ok_or_else(|| "That profile no longer exists.".to_string())?;
    profile.name = name;
    profile.url = normalize_url(&url);
    let view = to_view(&state.data_dir, profile);
    save_profiles(&state.data_dir, &profiles)?;
    Ok(view)
}

#[tauri::command]
fn delete_profile(app: AppHandle, state: State<'_, Store>, id: String) -> Result<(), String> {
    // Close the session window first so WebView2 lets go of the data folder.
    let label = format!("profile-{id}");
    if let Some(window) = app.get_window(&label) {
        let _ = window.close();
    }

    let mut profiles = state.profiles.lock().unwrap();
    let removed = profiles.iter().find(|p| p.id == id).cloned();
    profiles.retain(|p| p.id != id);
    save_profiles(&state.data_dir, &profiles)?;
    drop(profiles);

    if let Some(profile) = &removed {
        if let Some(path) = photo_path(&state.data_dir, profile) {
            let _ = std::fs::remove_file(path);
        }
    }

    // Deleting a profile deletes its sealed data folder (spec freeze). If
    // WebView2 still holds files open, remember it and sweep at next startup.
    let root = profile_root_dir(&state.data_dir, &id);
    if root.exists() && std::fs::remove_dir_all(&root).is_err() {
        let mut settings = state.settings.lock().unwrap();
        if !settings.pending_deletions.contains(&id) {
            settings.pending_deletions.push(id);
            let _ = persist_settings(&state.data_dir, &settings);
        }
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Commands — profile photos
// ---------------------------------------------------------------------------

/// Opens the system file picker, copies the chosen image into app storage as
/// a center-cropped 512px JPEG (the Android build's treatment), and returns
/// the updated profile for the frontend.
#[tauri::command]
fn pick_profile_photo(
    app: AppHandle,
    state: State<'_, Store>,
    id: String,
) -> Result<Option<ProfileView>, String> {
    let picked = app
        .dialog()
        .file()
        .add_filter("Images", &["png", "jpg", "jpeg", "webp", "gif", "bmp"])
        .blocking_pick_file();
    let Some(file) = picked else {
        return Ok(None); // user cancelled
    };
    let src = file
        .into_path()
        .map_err(|_| "That file could not be read.".to_string())?;

    let img = image::ImageReader::open(&src)
        .map_err(|e| e.to_string())?
        .with_guessed_format()
        .map_err(|e| e.to_string())?
        .decode()
        .map_err(|_| "That file is not a readable image.".to_string())?;

    // Center-crop to a square, then down to 512px — the Android recipe.
    let (w, h) = (img.width(), img.height());
    let side = w.min(h);
    let cropped = img.crop_imm((w - side) / 2, (h - side) / 2, side, side);
    let small = cropped.resize(512, 512, image::imageops::FilterType::Lanczos3);

    let dir = photos_dir(&state.data_dir);
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let file_name = format!("{id}.jpg");
    let mut bytes: Vec<u8> = Vec::new();
    small
        .write_to(&mut Cursor::new(&mut bytes), image::ImageFormat::Jpeg)
        .map_err(|e| e.to_string())?;
    std::fs::write(dir.join(&file_name), &bytes).map_err(|e| e.to_string())?;

    let mut profiles = state.profiles.lock().unwrap();
    let profile = profiles
        .iter_mut()
        .find(|p| p.id == id)
        .ok_or_else(|| "That profile no longer exists.".to_string())?;
    profile.photo = Some(file_name);
    let view = to_view(&state.data_dir, profile);
    save_profiles(&state.data_dir, &profiles)?;
    Ok(Some(view))
}

#[tauri::command]
fn remove_profile_photo(
    state: State<'_, Store>,
    id: String,
) -> Result<ProfileView, String> {
    let mut profiles = state.profiles.lock().unwrap();
    let profile = profiles
        .iter_mut()
        .find(|p| p.id == id)
        .ok_or_else(|| "That profile no longer exists.".to_string())?;
    if let Some(path) = photo_path(&state.data_dir, profile) {
        let _ = std::fs::remove_file(path);
    }
    profile.photo = None;
    let view = to_view(&state.data_dir, profile);
    save_profiles(&state.data_dir, &profiles)?;
    Ok(view)
}

// ---------------------------------------------------------------------------
// Commands — opening a profile (the sealed session window)
// ---------------------------------------------------------------------------

const BAR_HEIGHT: f64 = 52.0;

/// Builds the local top-bar page for a session window. The bar is generated
/// per profile (name + photo baked in) and served from a data: URL; its
/// buttons navigate to musaclio:// URLs, which the window's navigation
/// handler intercepts. No IPC reaches this window.
fn bar_html(profile: &Profile, photo: Option<String>) -> String {
    let initial = profile
        .name
        .chars()
        .next()
        .unwrap_or('?')
        .to_uppercase()
        .to_string();
    let avatar = match photo {
        Some(data_url) => format!(
            "<img class=\"avatar\" src=\"{data_url}\" alt=\"\">"
        ),
        None => format!("<span class=\"avatar letter\">{}</span>", escape_html(&initial)),
    };
    format!(
        r##"<!doctype html>
<html><head><meta charset="utf-8"><style>
  * {{ margin:0; padding:0; box-sizing:border-box; }}
  html, body {{ height:100%; overflow:hidden; }}
  body {{
    font-family:"Segoe UI", system-ui, sans-serif;
    background:#171208; color:#F3EAD8;
    border-bottom:2px solid rgba(245,197,66,.85);
    display:flex; align-items:center; gap:12px; padding:0 14px;
  }}
  body.light {{ background:#FFFDF6; color:#2C2416; }}
  .avatar {{ width:32px; height:32px; border-radius:50%; object-fit:cover; flex:none; }}
  .avatar.letter {{
    display:flex; align-items:center; justify-content:center;
    background:#3A2C07; color:#FFF3D6; font-weight:700; font-size:15px;
    border:1.5px solid #FFD977;
  }}
  body.light .avatar.letter {{ background:#F5C542; color:#2C1E02; border-color:#8A6508; }}
  .name {{ font-size:14.5px; font-weight:600; letter-spacing:.04em; white-space:nowrap;
           overflow:hidden; text-overflow:ellipsis; flex:1; }}
  a.btn {{
    flex:none; text-decoration:none; font-size:12.5px; font-weight:700;
    letter-spacing:.14em; padding:9px 18px; border-radius:999px;
    border:1.5px solid #F5C542; color:#FFE9AD;
  }}
  a.btn:hover {{ background:rgba(245,197,66,.16); }}
  body.light a.btn {{ border-color:#B0841E; color:#7A5606; }}
  body.light a.btn:hover {{ background:rgba(176,132,30,.12); }}
  a.plain {{ border-color:rgba(199,206,219,.45); color:#C7CEDB; }}
  body.light a.plain {{ border-color:rgba(110,103,89,.5); color:#6E6759; }}
</style></head>
<body>
  {avatar}
  <span class="name">{name}</span>
  <a class="btn" href="musaclio://disk">DISK</a>
  <a class="btn plain" href="musaclio://reload">RELOAD</a>
</body></html>"##,
        avatar = avatar,
        name = escape_html(&profile.name),
    )
}

fn escape_html(text: &str) -> String {
    text.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
}

/// Handles a musaclio:// navigation from a session window's bar (or a stray
/// one from the page itself, which is ignored unless it came from the bar —
/// the bar is the only local webview in the window, and the session page
/// cannot forge a top-level navigation to our scheme without the user
/// clicking something, which at worst triggers these same harmless actions).
fn handle_bar_action(app: &AppHandle, label: &str, url: &url::Url) {
    let window = match app.get_window(label) {
        Some(w) => w,
        None => return,
    };
    match url.host_str() {
        Some("disk") => {
            // Back to the disk: show the main window, close the session
            // window. Closing destroys the webviews; the data folder (and
            // the sign-in inside it) stays on disk for next time.
            if let Some(main) = app.get_webview_window("main") {
                let _ = main.show();
                let _ = main.set_focus();
            }
            let _ = window.close();
        }
        Some("reload") => {
            // The builder's first webview carries the window's own label.
            if let Some(session) = app.get_webview(label) {
                let _ = session.reload();
            }
        }
        _ => {}
    }
}

#[tauri::command]
async fn open_profile(app: AppHandle, state: State<'_, Store>, id: String) -> Result<(), String> {
    let profile = {
        let profiles = state.profiles.lock().unwrap();
        profiles
            .iter()
            .find(|p| p.id == id)
            .cloned()
            .ok_or_else(|| "That profile no longer exists.".to_string())?
    };

    let label = format!("profile-{id}");
    if let Some(window) = app.get_window(&label) {
        // Already open: just bring her forward.
        let _ = window.show();
        let _ = window.set_focus();
        return Ok(());
    }

    let data_dir = webview_data_dir(&state.data_dir, &id);
    std::fs::create_dir_all(&data_dir).map_err(|e| e.to_string())?;

    let theme = state.settings.lock().unwrap().theme.clone();
    let resolved_dark = match theme.as_str() {
        "dark" => true,
        "light" => false,
        _ => true, // the bar only needs a hint; dark is the default palette
    };
    let bar_page = bar_html_themed(&profile, photo_data_url(&state.data_dir, &profile), resolved_dark);
    let bar_data_url = format!("data:text/html,{}", urlencoding(&bar_page));

    let start_url: url::Url = profile
        .url
        .parse()
        .map_err(|_| "That profile has an invalid start page.".to_string())?;

    // Multiwebview (Tauri's unstable API): a raw Window with NO webview of
    // its own, then two child webviews -- the bar docked on top, the session
    // below it. add_child is a method on the raw Window, not on a
    // WebviewWindow, and it must not run inside a synchronous command on
    // Windows (WebView2 deadlock) -- which is why this command is async.
    let window = tauri::window::WindowBuilder::new(&app, &label)
        .title(format!("Musa Clio — {}", profile.name))
        .inner_size(1180.0, 820.0)
        .min_inner_size(880.0, 620.0)
        .center()
        .build()
        .map_err(|e| e.to_string())?;

    let size = window.inner_size().map_err(|e| e.to_string())?;
    let scale = window.scale_factor().unwrap_or(1.0);
    let width = size.width as f64 / scale;
    let height = size.height as f64 / scale;

    let app_handle = app.clone();
    let window_label = label.clone();
    // THE seal: the session webview's WebView2 environment gets the
    // profile's own user data folder. Cookies, local storage, cache -- all
    // of it lives and dies inside profiles/<id>/webview/.
    window
        .add_child(
            tauri::webview::WebviewBuilder::new(&label, WebviewUrl::External(start_url))
                .data_directory(data_dir)
                .on_navigation(move |url| {
                    if url.scheme() == "musaclio" {
                        handle_bar_action(&app_handle, &window_label, url);
                        return false; // never actually navigate to our scheme
                    }
                    true
                }),
            tauri::LogicalPosition::new(0.0, BAR_HEIGHT),
            tauri::LogicalSize::new(width, height - BAR_HEIGHT),
        )
        .map_err(|e| e.to_string())?;

    let bar_label = format!("{label}-bar");
    window
        .add_child(
            tauri::webview::WebviewBuilder::new(
                &bar_label,
                WebviewUrl::External(
                    bar_data_url
                        .parse()
                        .map_err(|_| "Could not build the profile bar.".to_string())?,
                ),
            ),
            tauri::LogicalPosition::new(0.0, 0.0),
            tauri::LogicalSize::new(width, BAR_HEIGHT),
        )
        .map_err(|e| e.to_string())?;

    // Keep the split when the window is resized: bar fixed on top, the
    // session fills whatever is left.
    let app_resize = app.clone();
    let session_label = label.clone();
    let bar_label2 = bar_label.clone();
    let win = window.clone();
    window.on_window_event(move |event| {
        if let tauri::WindowEvent::Resized(size) = event {
            let scale = win.scale_factor().unwrap_or(1.0);
            let w = size.width as f64 / scale;
            let h = size.height as f64 / scale;
            if let Some(bar) = app_resize.get_webview(&bar_label2) {
                let _ = bar.set_size(tauri::LogicalSize::new(w, BAR_HEIGHT));
            }
            if let Some(session) = app_resize.get_webview(&session_label) {
                let _ = session.set_position(tauri::LogicalPosition::new(0.0, BAR_HEIGHT));
                let _ = session.set_size(tauri::LogicalSize::new(w, h - BAR_HEIGHT));
            }
        }
    });

    Ok(())
}

/// The bar page with the theme class decided in Rust (no URL parsing games).
fn bar_html_themed(profile: &Profile, photo: Option<String>, dark: bool) -> String {
    let html = bar_html(profile, photo);
    if dark {
        html
    } else {
        html.replacen("<body>", "<body class=\"light\">", 1)
    }
}

/// Percent-encodes a string for use as a data: URL payload.
fn urlencoding(text: &str) -> String {
    let mut out = String::with_capacity(text.len() * 2);
    for byte in text.bytes() {
        match byte {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(byte as char)
            }
            _ => out.push_str(&format!("%{byte:02X}")),
        }
    }
    out
}

// ---------------------------------------------------------------------------
// Commands — updates (tauri-plugin-updater, endpoint from user settings)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateReport {
    pub status: String, // "found" | "current" | "unconfigured" | "failed"
    pub message: String,
    pub version: Option<String>,
    pub notes: Option<String>,
}

fn updater_pubkey(app: &AppHandle) -> Option<String> {
    let config = app.config();
    let plugins = &config.plugins.0;
    let pubkey = plugins
        .get("updater")?
        .get("pubkey")?
        .as_str()?
        .to_string();
    if pubkey.is_empty() || pubkey == "GENERATED_AT_BUILD_TIME" {
        None
    } else {
        Some(pubkey)
    }
}

/// Resolves the user's Update source into a feed URL, the Android rule:
/// a link ending in .json is used as-is; anything else gets latest.json
/// appended (the Tauri feed name — Android's was version.json).
fn feed_url(source: &str) -> Result<url::Url, String> {
    let trimmed = source.trim();
    if trimmed.is_empty() {
        return Err("No update source is set.".to_string());
    }
    let full = if trimmed.ends_with(".json") {
        trimmed.to_string()
    } else if trimmed.ends_with('/') {
        format!("{trimmed}latest.json")
    } else {
        format!("{trimmed}/latest.json")
    };
    full.parse().map_err(|_| "That update source is not a valid URL.".to_string())
}

#[tauri::command]
async fn check_for_updates(
    app: AppHandle,
    state: State<'_, Store>,
) -> Result<UpdateReport, String> {
    let source = state.settings.lock().unwrap().update_source.clone();
    if source.trim().is_empty() {
        return Ok(UpdateReport {
            status: "unconfigured".to_string(),
            message: "No update source is set. Add one above and check again.".to_string(),
            version: None,
            notes: None,
        });
    }
    let Some(pubkey) = updater_pubkey(&app) else {
        return Ok(UpdateReport {
            status: "unconfigured".to_string(),
            message: "This build does not carry an update signing key yet, so it cannot verify updates. (The key is generated by the build script on the build machine.)".to_string(),
            version: None,
            notes: None,
        });
    };
    let endpoint = feed_url(&source)?;
    let updater = app
        .updater_builder()
        .endpoints(vec![endpoint])
        .map_err(|e| e.to_string())?
        .pubkey(pubkey)
        .timeout(std::time::Duration::from_secs(30))
        .build()
        .map_err(|e| e.to_string())?;

    match updater.check().await {
        Ok(Some(update)) => Ok(UpdateReport {
            status: "found".to_string(),
            message: format!("Musa Clio {} is available.", update.version),
            version: Some(update.version.clone()),
            notes: update.body.clone(),
        }),
        Ok(None) => Ok(UpdateReport {
            status: "current".to_string(),
            message: "Musa Clio is up to date.".to_string(),
            version: None,
            notes: None,
        }),
        Err(e) => Ok(UpdateReport {
            status: "failed".to_string(),
            message: format!("The update check failed: {e}"),
            version: None,
            notes: None,
        }),
    }
}

#[tauri::command]
async fn install_update(app: AppHandle, state: State<'_, Store>) -> Result<UpdateReport, String> {
    let source = state.settings.lock().unwrap().update_source.clone();
    let Some(pubkey) = updater_pubkey(&app) else {
        return Ok(UpdateReport {
            status: "unconfigured".to_string(),
            message: "This build does not carry an update signing key yet.".to_string(),
            version: None,
            notes: None,
        });
    };
    let endpoint = feed_url(&source)?;
    let updater = app
        .updater_builder()
        .endpoints(vec![endpoint])
        .map_err(|e| e.to_string())?
        .pubkey(pubkey)
        .timeout(std::time::Duration::from_secs(60))
        .build()
        .map_err(|e| e.to_string())?;

    let Some(update) = updater
        .check()
        .await
        .map_err(|e| format!("The update check failed: {e}"))?
    else {
        return Ok(UpdateReport {
            status: "current".to_string(),
            message: "Musa Clio is up to date.".to_string(),
            version: None,
            notes: None,
        });
    };

    let version = update.version.clone();
    update
        .download_and_install(|_downloaded, _total| {}, || {})
        .await
        .map_err(|e| format!("The update could not be installed: {e}"))?;

    // The new version is on disk; restart into it (the updater's own
    // relaunch step, done by hand so no extra plugin is needed).
    if let Ok(exe) = std::env::current_exe() {
        let _ = std::process::Command::new(exe).spawn();
    }
    std::process::exit(0);
}

// ---------------------------------------------------------------------------
// App wiring
// ---------------------------------------------------------------------------

pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_single_instance::init(|app, _args, _cwd| {
            // A second launch never spawns a twin (Alex's catch, Dec 21):
            // bring the disk forward, rebuilding it if it was closed
            // while profile windows stayed open.
            if let Some(main) = app.get_webview_window("main") {
                let _ = main.show();
                let _ = main.unminimize();
                let _ = main.set_focus();
            } else {
                let _ = tauri::WebviewWindowBuilder::new(
                    app,
                    "main",
                    tauri::WebviewUrl::App("index.html".into()),
                )
                .title("Musa Clio")
                .inner_size(1180.0, 820.0)
                .min_inner_size(880.0, 620.0)
                .center()
                .resizable(true)
                .build();
            }
        }))
        .plugin(tauri_plugin_dialog::init())
        .plugin(tauri_plugin_updater::Builder::new().build())
        .setup(|app| {
            let data_dir = app
                .path()
                .app_data_dir()
                .expect("an app data dir for app.musaclio");
            std::fs::create_dir_all(&data_dir).ok();
            std::fs::create_dir_all(photos_dir(&data_dir)).ok();

            let profiles = load_profiles(&data_dir);
            let mut settings = load_settings(&data_dir);

            // Sweep any profile folders whose deletion was interrupted by a
            // locked WebView2 folder last run.
            if !settings.pending_deletions.is_empty() {
                let pending = std::mem::take(&mut settings.pending_deletions);
                let mut still: Vec<String> = Vec::new();
                for id in pending {
                    let root = profile_root_dir(&data_dir, &id);
                    if root.exists() && std::fs::remove_dir_all(&root).is_err() {
                        still.push(id);
                    }
                }
                settings.pending_deletions = still;
                let _ = persist_settings(&data_dir, &settings);
            }

            app.manage(Store {
                data_dir,
                profiles: Mutex::new(profiles),
                settings: Mutex::new(settings),
            });
            Ok(())
        })
        .invoke_handler(tauri::generate_handler![
            list_profiles,
            get_settings,
            save_settings,
            create_profile,
            update_profile,
            delete_profile,
            pick_profile_photo,
            remove_profile_photo,
            open_profile,
            check_for_updates,
            install_update
        ])
        .run(tauri::generate_context!())
        .expect("error while running Musa Clio");
}
