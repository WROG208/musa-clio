package app.musaclio

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Profile(
    val id: String,
    val name: String,
    val url: String,
    /** Stored photo file name inside profile_photos/, or null for the initial-letter orb. */
    val photo: String? = null
) {
    /** Name of this profile's isolated WebView data store (AndroidX WebKit profile). */
    val webProfileName: String
        get() = "mc_" + id.replace("-", "").take(20)

    companion object {
        const val DEFAULT_URL = "https://muse.ai"

        fun create(name: String, url: String): Profile =
            Profile(UUID.randomUUID().toString(), name, url)
    }
}

/** Tiny JSON-file-backed store for user-created profiles. Nothing is hard-coded. */
class ProfileBook(context: Context) {
    private val file = File(context.filesDir, "profiles.json")
    private val photosDir = File(context.filesDir, "profile_photos")

    fun load(): MutableList<Profile> {
        val out = mutableListOf<Profile>()
        try {
            if (file.exists()) {
                val arr = JSONArray(file.readText())
                for (i in 0 until arr.length()) {
                    val o: JSONObject = arr.getJSONObject(i)
                    out.add(
                        Profile(
                            o.optString("id"),
                            o.optString("name"),
                            o.optString("url", Profile.DEFAULT_URL),
                            o.optString("photo").takeIf { it.isNotEmpty() }
                        )
                    )
                }
            }
        } catch (e: Exception) {
            // Corrupt store: start clean rather than crash the disk.
        }
        return out
    }

    fun save(profiles: List<Profile>) {
        val arr = JSONArray()
        for (p in profiles) {
            val o = JSONObject()
            o.put("id", p.id)
            o.put("name", p.name)
            o.put("url", p.url)
            if (p.photo != null) o.put("photo", p.photo)
            arr.put(o)
        }
        try {
            file.writeText(arr.toString())
        } catch (e: Exception) {
            // Best effort; the in-memory list still works for this session.
        }
    }

    /** The file holding this profile's stored photo, or null if it has none. */
    fun photoFile(profile: Profile): File? {
        val name = profile.photo ?: return null
        return File(photosDir, name)
    }

    /** Where a profile's photo lives, named by profile id. Creates the folder. */
    fun photoFileFor(id: String): File {
        if (!photosDir.exists()) photosDir.mkdirs()
        return File(photosDir, "$id.jpg")
    }

    /** Staging slot for a photo picked in the dialog, before Save commits it. */
    fun pendingPhotoFile(): File {
        if (!photosDir.exists()) photosDir.mkdirs()
        return File(photosDir, "pending.jpg")
    }

    fun deletePhoto(profile: Profile) {
        try {
            photoFile(profile)?.delete()
        } catch (e: Exception) {
            // Already gone: nothing to clean up.
        }
    }
}
