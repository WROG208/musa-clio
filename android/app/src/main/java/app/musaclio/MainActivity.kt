package app.musaclio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Musa Clio — Phase 1, step 3.
 * One activity, two faces: the Disk (home) and a full-screen per-profile WebView.
 * Each profile runs in its own isolated AndroidX WebKit profile store, so
 * cookies and sessions never mix and survive app restarts.
 * Step 2: the in-profile top bar drops below the status bar with real tap
 * targets, new profiles start at muse.ai, and a profile can carry a photo
 * (picked by the user) that becomes its orb face on the disk.
 * Step 3: in-app updates. The user can point Settings at an update source
 * (empty by default — nothing is baked in); the app fetches its version.json
 * feed, and when a newer build is on offer it downloads the APK and hands it
 * to Android's own installer, which updates in place over the same signature
 * — profiles and sign-ins carry over, nothing is ever uninstalled or wiped.
 */
class MainActivity : Activity() {

    private lateinit var book: ProfileBook
    private lateinit var prefs: SharedPreferences
    private var profiles: MutableList<Profile> = mutableListOf()
    private var selected: Int = 0
    private var dark: Boolean = true
    private lateinit var palette: Palette

    private var webView: WebView? = null
    private var currentProfile: Profile? = null
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var splashShown: Boolean = false

    // The launch-time update check runs at most once per process, and only
    // when the user has set an update source.
    private var autoUpdateChecked: Boolean = false

    // Photo picking (create/edit dialog): the picked image is staged to a
    // pending file and only committed to the profile when Save is tapped.
    private var pendingPhotoFile: File? = null
    private var pendingPhotoRemoved: Boolean = false
    private var dialogPreview: ImageView? = null
    private val bitmapCache = HashMap<String, Bitmap>()

    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        dark = resolveDark()
        setTheme(if (dark) R.style.Theme_MusaClio else R.style.Theme_MusaClioLight)
        palette = if (dark) Palette.dark() else Palette.light()

        book = ProfileBook(this)
        profiles = book.load()
        val savedId = prefs.getString("selected_id", null)
        val idx = profiles.indexOfFirst { it.id == savedId }
        selected = if (idx >= 0) idx else 0

        if (savedInstanceState == null) {
            showSplash()
        } else {
            splashShown = true
            showDisk()
        }
    }

    // ---------- theme ----------

    private fun themeMode(): String = prefs.getString("theme_mode", "system") ?: "system"

    private fun resolveDark(): Boolean = when (themeMode()) {
        "dark" -> true
        "light" -> false
        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
    }

    private fun setThemeMode(mode: String) {
        prefs.edit().putString("theme_mode", mode).apply()
        recreate()
    }

    /** Height of the system status bar; targetSdk 36 draws edge-to-edge, so
     *  screens must clear it themselves. */
    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(24)
    }

    // ---------- splash ----------

    private fun showSplash() {
        val frame = FrameLayout(this)
        frame.setBackgroundColor(palette.bg)
        val iv = ImageView(this)
        iv.setImageResource(R.drawable.emblem)
        iv.scaleType = ImageView.ScaleType.CENTER_CROP
        frame.addView(iv, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val title = TextView(this)
        title.text = "M U S A   C L I O"
        title.setTextColor(Color.parseColor("#F5C542"))
        title.textSize = 22f
        title.typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        title.gravity = Gravity.CENTER
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        lp.bottomMargin = dp(48)
        frame.addView(title, lp)
        setContentView(frame)

        val go = Runnable {
            if (!splashShown) {
                splashShown = true
                showDisk()
            }
        }
        handler.postDelayed(go, 1400)
        frame.setOnClickListener {
            handler.removeCallbacks(go)
            if (!splashShown) {
                splashShown = true
                showDisk()
            }
        }
    }

    // ---------- the disk ----------

    private fun showDisk() {
        destroyWeb()
        window.setBackgroundDrawableResource(
            if (dark) android.R.color.black else android.R.color.white)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(palette.bg)
        root.setPadding(dp(18), statusBarHeight() + dp(14), dp(18), dp(14))
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(dp(18), insets.systemWindowInsetTop + dp(14), dp(18), dp(14))
            insets
        }

        val title = TextView(this)
        title.text = "MUSA CLIO"
        title.setTextColor(palette.title)
        title.textSize = 19f
        title.letterSpacing = 0.32f
        title.gravity = Gravity.CENTER
        title.typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        root.addView(title)

        val tagline = TextView(this)
        tagline.text = "SHE REMEMBERS EVERYONE"
        tagline.setTextColor(palette.sub)
        tagline.textSize = 10.5f
        tagline.letterSpacing = 0.22f
        tagline.gravity = Gravity.CENTER
        tagline.setPadding(0, dp(4), 0, dp(2))
        root.addView(tagline)

        val emblem = try {
            BitmapFactory.decodeResource(resources, R.drawable.ic_launcher_fg)
        } catch (e: Exception) {
            null
        }
        val disk = DiskView(this, palette, emblem)
        disk.profiles = profiles
        val photoMap = HashMap<String, Bitmap>()
        for (p in profiles) {
            loadProfileBitmap(p)?.let { photoMap[p.id] = it }
        }
        disk.photos = photoMap
        disk.selected = selected
        disk.onSelect = { i ->
            selected = i
            disk.selected = i
            rememberSelection()
            refreshLabels()
        }
        disk.onOpen = { i ->
            selected = i
            rememberSelection()
            openProfile(profiles[i])
        }
        disk.onLongPress = { i -> showProfileOptions(i) }
        disk.onAdd = { showProfileDialog(null) }
        val diskLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        diskLp.gravity = Gravity.CENTER_HORIZONTAL
        root.addView(disk, diskLp)

        nameLabel = TextView(this)
        nameLabel.gravity = Gravity.CENTER
        nameLabel.textSize = 17f
        nameLabel.letterSpacing = 0.28f
        nameLabel.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        root.addView(nameLabel)

        statusLabel = TextView(this)
        statusLabel.gravity = Gravity.CENTER
        statusLabel.textSize = 11f
        statusLabel.letterSpacing = 0.10f
        statusLabel.setPadding(0, dp(4), 0, 0)
        root.addView(statusLabel)

        enterButton = Button(this)
        enterButton.text = "ENTER"
        enterButton.letterSpacing = 0.24f
        enterButton.textSize = 13.5f
        enterButton.setTextColor(if (dark) Color.parseColor("#FFE9AD") else Color.parseColor("#7A5606"))
        val enterBg = GradientDrawable()
        enterBg.shape = GradientDrawable.RECTANGLE
        enterBg.cornerRadius = dp(26).toFloat()
        enterBg.setColor(if (dark) 0x223A2C07.toInt() else 0x18B0841E.toInt())
        enterBg.setStroke(dp(2), palette.gold)
        enterButton.background = enterBg
        val enterLp = LinearLayout.LayoutParams(dp(190), dp(50))
        enterLp.gravity = Gravity.CENTER_HORIZONTAL
        enterLp.topMargin = dp(14)
        enterButton.setOnClickListener {
            if (profiles.isNotEmpty()) {
                openProfile(profiles[selected.coerceIn(0, profiles.size - 1)])
            } else {
                showProfileDialog(null)
            }
        }
        root.addView(enterButton, enterLp)

        val hint = TextView(this)
        hint.text = if (profiles.isEmpty())
            "Tap + on the ring to add your first profile"
        else
            "Tap an orb to choose · tap again to enter · long-press for options"
        hint.setTextColor(palette.sub)
        hint.textSize = 10.5f
        hint.gravity = Gravity.CENTER
        hint.setPadding(0, dp(10), 0, 0)
        root.addView(hint)

        // Theme choice row.
        val themeRow = LinearLayout(this)
        themeRow.orientation = LinearLayout.HORIZONTAL
        themeRow.gravity = Gravity.CENTER
        val themeLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        themeLp.gravity = Gravity.CENTER_HORIZONTAL
        themeLp.topMargin = dp(16)
        val segBg = GradientDrawable()
        segBg.shape = GradientDrawable.RECTANGLE
        segBg.cornerRadius = dp(22).toFloat()
        segBg.setColor(Color.TRANSPARENT)
        segBg.setStroke(dp(1), palette.gold)
        themeRow.background = segBg
        themeRow.setPadding(dp(3), dp(3), dp(3), dp(3))
        val modes = listOf("system" to "MATCH PHONE", "light" to "LIGHT", "dark" to "DARK")
        for ((mode, label) in modes) {
            val tv = TextView(this)
            tv.text = label
            tv.textSize = 11f
            tv.letterSpacing = 0.08f
            tv.setPadding(dp(13), dp(8), dp(13), dp(8))
            if (mode == themeMode()) {
                val on = GradientDrawable()
                on.shape = GradientDrawable.RECTANGLE
                on.cornerRadius = dp(19).toFloat()
                on.setColor(Color.parseColor("#F5C542"))
                tv.background = on
                tv.setTextColor(Color.parseColor("#241A02"))
                tv.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            } else {
                tv.setTextColor(palette.sub)
            }
            tv.setOnClickListener { if (mode != themeMode()) setThemeMode(mode) }
            themeRow.addView(tv)
        }
        root.addView(themeRow, themeLp)

        val count = TextView(this)
        count.text = "${profiles.size} OF ${DiskView.MAX_PROFILES} PROFILES"
        count.setTextColor(palette.sub)
        count.textSize = 10f
        count.letterSpacing = 0.14f
        count.gravity = Gravity.CENTER
        count.setPadding(0, dp(10), 0, 0)
        root.addView(count)

        val settingsLink = TextView(this)
        settingsLink.text = "SETTINGS"
        settingsLink.setTextColor(palette.gold)
        settingsLink.textSize = 11.5f
        settingsLink.letterSpacing = 0.18f
        settingsLink.gravity = Gravity.CENTER
        settingsLink.setPadding(0, dp(16), 0, dp(6))
        settingsLink.setOnClickListener { showSettingsDialog() }
        root.addView(settingsLink)

        setContentView(root)
        refreshLabels()

        // Quiet launch-time update check: once per process, only when the
        // user has set an update source, and silent if anything goes wrong.
        if (!autoUpdateChecked) {
            autoUpdateChecked = true
            val src = prefs.getString("update_source", "") ?: ""
            if (src.isNotBlank()) {
                handler.postDelayed({ checkForUpdates(manual = false) }, 1800)
            }
        }
    }

    private lateinit var nameLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var enterButton: Button

    private fun refreshLabels() {
        if (!::nameLabel.isInitialized) return
        if (profiles.isEmpty()) {
            nameLabel.text = "NO PROFILES YET"
            nameLabel.setTextColor(palette.sub)
            statusLabel.text = "YOUR MUSAS LIVE HERE, ONE DOOR EACH"
            statusLabel.setTextColor(palette.sub)
            enterButton.text = "ADD A PROFILE"
        } else {
            val p = profiles[selected.coerceIn(0, profiles.size - 1)]
            nameLabel.text = p.name.uppercase()
            nameLabel.setTextColor(palette.gold)
            statusLabel.text = p.url.uppercase()
            statusLabel.setTextColor(palette.sub)
            enterButton.text = "ENTER"
        }
    }

    private fun rememberSelection() {
        if (profiles.isNotEmpty()) {
            prefs.edit()
                .putString("selected_id", profiles[selected.coerceIn(0, profiles.size - 1)].id)
                .apply()
        }
    }

    // ---------- profile management ----------

    private fun showProfileOptions(index: Int) {
        val p = profiles[index]
        val items = arrayOf("Open", "Rename / edit", "Delete")
        AlertDialog.Builder(this)
            .setTitle(p.name)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        selected = index
                        rememberSelection()
                        openProfile(p)
                    }
                    1 -> showProfileDialog(p)
                    2 -> confirmDelete(index)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmDelete(index: Int) {
        val p = profiles[index]
        AlertDialog.Builder(this)
            .setTitle("Delete profile")
            .setMessage("Delete \"${p.name}\" and its saved sign-in on this device?")
            .setPositiveButton("Delete") { _, _ ->
                profiles.removeAt(index)
                try {
                    if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                        ProfileStore.getInstance().deleteProfile(p.webProfileName)
                    }
                } catch (e: Exception) {
                    // Store already gone or busy: the profile entry is removed regardless.
                }
                book.deletePhoto(p)
                book.save(profiles)
                if (selected >= profiles.size) selected = maxOf(0, profiles.size - 1)
                rememberSelection()
                showDisk()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showProfileDialog(existing: Profile?) {
        if (existing == null && profiles.size >= DiskView.MAX_PROFILES) {
            Toast.makeText(this, "All ${DiskView.MAX_PROFILES} profile slots are full", Toast.LENGTH_SHORT).show()
            return
        }
        pendingPhotoFile = null
        pendingPhotoRemoved = false

        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)
        val nameEt = EditText(this)
        nameEt.hint = "Name"
        nameEt.setText(existing?.name ?: "")
        val urlEt = EditText(this)
        urlEt.hint = "Start page"
        urlEt.setText(existing?.url ?: Profile.DEFAULT_URL)
        box.addView(nameEt)
        box.addView(urlEt)

        // Photo row: round preview + pick/remove. The pick is staged and only
        // becomes the profile's photo when Save is tapped.
        val photoRow = LinearLayout(this)
        photoRow.orientation = LinearLayout.HORIZONTAL
        photoRow.gravity = Gravity.CENTER_VERTICAL
        photoRow.setPadding(0, dp(16), 0, 0)
        val preview = ImageView(this)
        preview.scaleType = ImageView.ScaleType.CENTER_CROP
        val prevBg = GradientDrawable()
        prevBg.shape = GradientDrawable.OVAL
        prevBg.setColor(palette.orbBg)
        prevBg.setStroke(dp(1), palette.gold)
        preview.background = prevBg
        preview.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width, view.height)
            }
        }
        preview.clipToOutline = true
        val prevLp = LinearLayout.LayoutParams(dp(56), dp(56))
        prevLp.rightMargin = dp(14)
        preview.layoutParams = prevLp
        if (existing != null) {
            loadProfileBitmap(existing)?.let { preview.setImageBitmap(it) }
        }
        dialogPreview = preview
        photoRow.addView(preview)

        val chooseBtn = Button(this)
        chooseBtn.text = "CHOOSE PHOTO"
        chooseBtn.textSize = 12f
        chooseBtn.setOnClickListener { launchPhotoPicker() }
        photoRow.addView(chooseBtn)

        val removeBtn = Button(this)
        removeBtn.text = "REMOVE"
        removeBtn.textSize = 12f
        removeBtn.setOnClickListener {
            pendingPhotoRemoved = true
            discardPendingPhoto()
            dialogPreview?.setImageBitmap(null)
        }
        photoRow.addView(removeBtn)
        box.addView(photoRow)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add profile" else "Edit profile")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val name = nameEt.text.toString().trim()
                var url = urlEt.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(this, "A profile needs a name", Toast.LENGTH_SHORT).show()
                    discardPendingPhoto()
                } else {
                    if (url.isEmpty()) url = Profile.DEFAULT_URL
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        url = "https://$url"
                    }
                    if (existing == null) {
                        val np = consumePendingPhoto(Profile.create(name, url))
                        profiles.add(np)
                        selected = profiles.size - 1
                    } else {
                        val i = profiles.indexOfFirst { it.id == existing.id }
                        if (i >= 0) {
                            var updated = Profile(existing.id, name, url, existing.photo)
                            if (pendingPhotoRemoved) {
                                book.deletePhoto(existing)
                                updated = updated.copy(photo = null)
                            } else if (pendingPhotoFile != null) {
                                book.deletePhoto(existing)
                                updated = consumePendingPhoto(updated)
                            }
                            profiles[i] = updated
                            selected = i
                        }
                    }
                    book.save(profiles)
                    rememberSelection()
                    showDisk()
                }
            }
            .setNegativeButton("Cancel") { _, _ -> discardPendingPhoto() }
            .create()
        dialog.setOnDismissListener {
            dialogPreview = null
            discardPendingPhoto()
        }
        dialog.show()
    }

    // ---------- profile photos ----------

    /** Launches the system photo picker (API 33+), falling back to the
     *  document picker on older devices or if the picker is unavailable. */
    private fun launchPhotoPicker() {
        val pickerIntent: Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Intent(MediaStore.ACTION_PICK_IMAGES).apply { type = "image/*" }
            } else {
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "image/*"
                }
            }
        try {
            startActivityForResult(pickerIntent, PHOTO_PICK)
        } catch (e: Exception) {
            try {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "image/*"
                    },
                    PHOTO_PICK
                )
            } catch (e2: Exception) {
                Toast.makeText(this, "No photo picker available", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Copies the picked image into the app's private staging slot: decoded
     *  with sampling, EXIF-rotated, center-cropped square, stored as JPEG.
     *  Copying in (rather than holding the gallery URI) keeps the photo
     *  ours even if the original is deleted or its permission lapses. */
    private fun stagePhoto(uri: Uri): File? {
        return try {
            var bmp = decodeSampled(uri, PHOTO_SIZE) ?: return null
            val rotation = readExifRotation(uri)
            if (rotation != 0) {
                val m = Matrix()
                m.postRotate(rotation.toFloat())
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            val side = minOf(bmp.width, bmp.height)
            val square = Bitmap.createBitmap(
                bmp, (bmp.width - side) / 2, (bmp.height - side) / 2, side, side)
            val scaled = if (square.width > PHOTO_SIZE)
                Bitmap.createScaledBitmap(square, PHOTO_SIZE, PHOTO_SIZE, true) else square
            val out = book.pendingPhotoFile()
            FileOutputStream(out).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            out
        } catch (e: Exception) {
            null
        }
    }

    private fun decodeSampled(uri: Uri, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDim * 2 ||
            bounds.outHeight / sample > maxDim * 2) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    }

    private fun readExifRotation(uri: Uri): Int {
        return try {
            contentResolver.openInputStream(uri)?.use { ins ->
                when (ExifInterface(ins).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            } ?: 0
        } catch (e: Exception) {
            0
        }
    }

    /** Moves the staged photo into the profile's own slot and returns the
     *  profile with its photo name set. No staged photo: profile unchanged. */
    private fun consumePendingPhoto(profile: Profile): Profile {
        val staged = pendingPhotoFile ?: return profile
        pendingPhotoFile = null
        val dest = book.photoFileFor(profile.id)
        try {
            if (dest.exists()) dest.delete()
            if (!staged.renameTo(dest)) {
                staged.copyTo(dest, overwrite = true)
                staged.delete()
            }
        } catch (e: Exception) {
            // The profile still saves; it just keeps the letter orb.
        }
        return if (dest.exists()) profile.copy(photo = dest.name) else profile
    }

    private fun discardPendingPhoto() {
        try {
            pendingPhotoFile?.delete()
        } catch (e: Exception) {
            // Nothing staged, or already gone.
        }
        pendingPhotoFile = null
    }

    private fun loadProfileBitmap(profile: Profile): Bitmap? {
        val f = book.photoFile(profile) ?: return null
        if (!f.exists()) return null
        val key = profile.id + ":" + f.lastModified()
        bitmapCache[key]?.let { return it }
        val bmp = try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Exception) {
            null
        }
        if (bmp != null) bitmapCache[key] = bmp
        return bmp
    }

    // ---------- the web session ----------

    private fun openProfile(profile: Profile) {
        currentProfile = profile

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA), 7)
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(palette.bg)

        // Top bar: solid, tall, and dropped clear of the status bar so the
        // DISK button is impossible to miss or fat-finger into the clock.
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(
            if (dark) Color.parseColor("#171208") else Color.parseColor("#FFFDF6"))
        bar.minimumHeight = dp(56)
        bar.setPadding(dp(10), statusBarHeight() + dp(10), dp(10), dp(10))
        bar.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(dp(10), insets.systemWindowInsetTop + dp(10), dp(10), dp(10))
            insets
        }

        val diskBtn = Button(this)
        diskBtn.text = "‹ DISK"
        diskBtn.textSize = 13.5f
        diskBtn.letterSpacing = 0.12f
        diskBtn.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        diskBtn.setTextColor(palette.gold)
        val pill = GradientDrawable()
        pill.shape = GradientDrawable.RECTANGLE
        pill.cornerRadius = dp(24).toFloat()
        pill.setColor(if (dark) 0x333A2C07.toInt() else 0x22B0841E.toInt())
        pill.setStroke(dp(2), palette.gold)
        diskBtn.background = pill
        diskBtn.setPadding(dp(16), 0, dp(16), 0)
        diskBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48))
        diskBtn.setOnClickListener { showDisk() }
        bar.addView(diskBtn)

        // The profile's photo rides beside its name when it has one.
        val avatarBmp = loadProfileBitmap(profile)
        if (avatarBmp != null) {
            val avatar = ImageView(this)
            avatar.setImageBitmap(avatarBmp)
            avatar.scaleType = ImageView.ScaleType.CENTER_CROP
            avatar.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            avatar.clipToOutline = true
            val avLp = LinearLayout.LayoutParams(dp(36), dp(36))
            avLp.leftMargin = dp(12)
            avatar.layoutParams = avLp
            bar.addView(avatar)
        }

        val nameTv = TextView(this)
        nameTv.text = profile.name.uppercase()
        nameTv.setTextColor(palette.title)
        nameTv.textSize = 14f
        nameTv.letterSpacing = 0.2f
        nameTv.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        val nameLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        nameLp.leftMargin = dp(12)
        nameTv.layoutParams = nameLp
        bar.addView(nameTv)

        val reloadBtn = Button(this)
        reloadBtn.text = "RELOAD"
        reloadBtn.textSize = 13.5f
        reloadBtn.letterSpacing = 0.12f
        reloadBtn.setTextColor(palette.gold)
        reloadBtn.setBackgroundColor(Color.TRANSPARENT)
        reloadBtn.setPadding(dp(14), 0, dp(14), 0)
        reloadBtn.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48))
        reloadBtn.setOnClickListener { webView?.reload() }
        bar.addView(reloadBtn)
        root.addView(bar)

        val hairline = View(this)
        hairline.setBackgroundColor(palette.gold)
        hairline.alpha = 0.85f
        root.addView(hairline, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(2)))

        val wv = WebView(this)
        webView = wv

        // Bind this WebView to the profile's own isolated store BEFORE anything loads.
        var boundProfile: androidx.webkit.Profile? = null
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                boundProfile = ProfileStore.getInstance().getOrCreateProfile(profile.webProfileName)
                WebViewCompat.setProfile(wv, profile.webProfileName)
            } catch (e: Exception) {
                boundProfile = null
            }
        }

        val s: WebSettings = wv.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.databaseEnabled = true
        s.mediaPlaybackRequiresUserGesture = false
        s.loadWithOverviewMode = true
        s.useWideViewPort = true

        if (boundProfile != null) {
            try {
                boundProfile.cookieManager.setAcceptCookie(true)
                boundProfile.cookieManager.setAcceptThirdPartyCookies(wv, true)
            } catch (e: Exception) {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(wv, true)
            }
        } else {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(wv, true)
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView, request: WebResourceRequest
            ): Boolean {
                val scheme = request.url.scheme ?: return false
                if (scheme == "http" || scheme == "https") return false
                try {
                    view.context.startActivity(Intent(Intent.ACTION_VIEW, request.url))
                } catch (e: Exception) {
                    // No handler for the scheme: swallow it quietly.
                }
                return true
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                request.grant(request.resources)
            }

            override fun onShowFileChooser(
                view: WebView, callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean {
                fileCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        wv.setDownloadListener { url, _, _, _, _ ->
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (e: Exception) {
                // Nothing to hand it to: ignore.
            }
        }

        root.addView(wv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        wv.loadUrl(profile.url)
    }

    private fun destroyWeb() {
        val wv = webView ?: return
        webView = null
        currentProfile = null
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.stopLoading()
        wv.destroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == PHOTO_PICK) {
            val uri = data?.data
            if (resultCode == RESULT_OK && uri != null) {
                val staged = stagePhoto(uri)
                if (staged != null) {
                    pendingPhotoFile = staged
                    pendingPhotoRemoved = false
                    dialogPreview?.setImageBitmap(
                        BitmapFactory.decodeFile(staged.absolutePath))
                } else {
                    Toast.makeText(this, "Could not read that photo", Toast.LENGTH_SHORT).show()
                }
            }
            return
        }
        if (requestCode == FILE_CHOOSER && fileCallback != null) {
            fileCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    @Deprecated("Legacy back handling kept so in-page history works like the spike proved")
    override fun onBackPressed() {
        val wv = webView
        if (wv != null) {
            if (wv.canGoBack()) {
                wv.goBack()
                return
            }
            showDisk()
            return
        }
        super.onBackPressed()
    }

    // ---------- settings & in-app updates ----------

    private fun showSettingsDialog() {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(24), dp(8), dp(24), 0)

        val label = TextView(this)
        label.text = "UPDATE SOURCE"
        label.textSize = 11f
        label.letterSpacing = 0.14f
        label.setTextColor(palette.sub)
        box.addView(label)

        val sourceEt = EditText(this)
        sourceEt.hint = "https://example.com/clio/  or a version.json link"
        sourceEt.setText(prefs.getString("update_source", "") ?: "")
        sourceEt.setSingleLine(true)
        sourceEt.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        box.addView(sourceEt)

        val help = TextView(this)
        help.text = "Where Musa Clio looks for new versions — a folder address " +
            "or a direct link to its version.json. Leave empty to keep update " +
            "checks off. Nothing is sent anywhere else."
        help.textSize = 11f
        help.setTextColor(palette.sub)
        help.setPadding(0, dp(6), 0, 0)
        box.addView(help)

        val ver = TextView(this)
        ver.text = "Installed: Musa Clio ${installedVersionName()} (${installedVersionCode()})"
        ver.textSize = 11f
        ver.setTextColor(palette.sub)
        ver.setPadding(0, dp(12), 0, 0)
        box.addView(ver)

        val checkBtn = Button(this)
        checkBtn.text = "CHECK FOR UPDATES"
        checkBtn.textSize = 12.5f
        val checkLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        checkLp.topMargin = dp(14)
        checkBtn.layoutParams = checkLp
        box.addView(checkBtn)

        val dialog = AlertDialog.Builder(this)
            .setTitle("Settings")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit()
                    .putString("update_source", sourceEt.text.toString().trim())
                    .apply()
                Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()
        checkBtn.setOnClickListener {
            prefs.edit()
                .putString("update_source", sourceEt.text.toString().trim())
                .apply()
            dialog.dismiss()
            checkForUpdates(manual = true)
        }
        dialog.show()
    }

    private fun packageInfo(): PackageInfo? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
    } catch (e: Exception) {
        null
    }

    private fun installedVersionCode(): Int =
        packageInfo()?.longVersionCode?.toInt() ?: 0

    private fun installedVersionName(): String =
        packageInfo()?.versionName ?: ""

    /**
     * Fetches the feed from the user's update source on a background thread.
     * A newer versionCode on offer raises the update dialog (for the quiet
     * launch check, only while the disk is on screen). Manual checks report
     * every outcome; the launch check fails silently, by design.
     */
    private fun checkForUpdates(manual: Boolean) {
        val feedUrl = Updater.feedUrl(prefs.getString("update_source", "") ?: "")
        if (feedUrl == null) {
            if (manual) {
                Toast.makeText(this, "Set an update source first", Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (manual) {
            Toast.makeText(this, "Checking for updates…", Toast.LENGTH_SHORT).show()
        }
        Thread {
            try {
                val feed = Updater.fetchFeed(feedUrl)
                handler.post {
                    if (isFinishing || isDestroyed) return@post
                    if (feed.versionCode > installedVersionCode()) {
                        if (manual || webView == null) showUpdateAvailable(feed)
                    } else if (manual) {
                        Toast.makeText(
                            this,
                            "Musa Clio is up to date (${installedVersionName()})",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (e: Exception) {
                if (manual) {
                    handler.post {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(
                                this,
                                "Update check failed: ${e.message ?: "network error"}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                // The launch check stays silent on any failure — no nag dialogs.
            }
        }.start()
    }

    private fun showUpdateAvailable(feed: UpdateFeed) {
        val msg = StringBuilder(
            "A new version installs right over this one — your profiles " +
                "and sign-ins carry over. Nothing is uninstalled."
        )
        if (feed.notes.isNotBlank()) msg.append("\n\n").append(feed.notes)
        AlertDialog.Builder(this)
            .setTitle("Musa Clio ${feed.versionName} is available")
            .setMessage(msg.toString())
            .setPositiveButton("Update") { _, _ -> startUpdateDownload(feed) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun startUpdateDownload(feed: UpdateFeed) {
        // Android gates sideloaded installs per-app; if this app is not yet
        // allowed, send the user to the exact settings page first.
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("Allow installs")
                .setMessage(
                    "Android needs your OK before Musa Clio can install its own " +
                        "updates. In the settings page that opens, turn on " +
                        "\"Allow from this source\", then come back and tap " +
                        "Update again."
                )
                .setPositiveButton("Open settings") { _, _ ->
                    openInstallPermissionSettings()
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val dir = File(cacheDir, "updates").apply { mkdirs() }
        val dest = File(dir, "musaclio-update.apk")
        val cancelled = AtomicBoolean(false)

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        bar.max = 100
        bar.progress = 0
        val barBox = LinearLayout(this)
        barBox.orientation = LinearLayout.VERTICAL
        barBox.setPadding(dp(24), dp(16), dp(24), dp(4))
        barBox.addView(bar)
        val dlg = AlertDialog.Builder(this)
            .setTitle("Downloading Musa Clio ${feed.versionName}")
            .setView(barBox)
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .setCancelable(false)
            .show()

        Thread {
            try {
                Updater.downloadApk(
                    feed.apkUrl, dest,
                    { pct -> handler.post { if (dlg.isShowing) bar.progress = pct } },
                    { cancelled.get() }
                )
                handler.post {
                    if (dlg.isShowing) dlg.dismiss()
                    if (!cancelled.get() && !isFinishing && !isDestroyed) installApk(dest)
                }
            } catch (e: Exception) {
                handler.post {
                    if (dlg.isShowing) dlg.dismiss()
                    if (!cancelled.get() && !isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            "Download failed: ${e.message ?: "network error"}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }.start()
    }

    /** Hands the downloaded APK to Android's own installer. Same signature +
     *  higher versionCode means an in-place update: data carries over. */
    private fun installApk(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(
                this,
                "Couldn't open the installer: ${e.message ?: "unknown error"}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun openInstallPermissionSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            } catch (e2: Exception) {
                Toast.makeText(this, "Couldn't open install settings", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val PREFS = "musaclio_settings"
        private const val FILE_CHOOSER = 1001
        private const val PHOTO_PICK = 1002
        private const val PHOTO_SIZE = 512
    }
}
