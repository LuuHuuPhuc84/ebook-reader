package com.example.ebookreader.data

import android.content.Context
import java.io.File
import java.security.MessageDigest

/**
 * Manages isolated local storage profiles so multiple Google accounts
 * on the same Android device never mix books, progress, shelves, or bookmarks.
 *
 * - Default ("local") maps directly to context.filesDir (100% backwards compatible).
 * - Signed-in Google accounts map to context.filesDir/profiles/<sha256-16>/
 */
object AccountStore {
    private const val PREFS_NAME = "account_store_prefs"
    private const val KEY_PROFILE_ID = "active_profile_id"
    private const val KEY_EMAIL = "active_email"
    private const val KEY_DISPLAY_NAME = "active_display_name"
    const val LOCAL_PROFILE_ID = "local"

    fun activeProfileId(context: Context): String {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PROFILE_ID, LOCAL_PROFILE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: LOCAL_PROFILE_ID
    }

    fun activeEmail(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_EMAIL, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun activeDisplayName(context: Context): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_DISPLAY_NAME, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun isSignedIn(context: Context): Boolean = activeProfileId(context) != LOCAL_PROFILE_ID

    fun profileDir(context: Context): File {
        val id = activeProfileId(context)
        return profileDirForId(context, id)
    }

    fun profileDirForId(context: Context, profileId: String): File {
        return if (profileId == LOCAL_PROFILE_ID) {
            context.filesDir
        } else {
            File(context.filesDir, "profiles/$profileId").apply { mkdirs() }
        }
    }

    fun shelvesPrefsName(context: Context): String {
        val id = activeProfileId(context)
        return if (id == LOCAL_PROFILE_ID) "shelves_prefs" else "shelves_prefs_$id"
    }

    fun syncPrefsName(context: Context): String {
        val id = activeProfileId(context)
        return if (id == LOCAL_PROFILE_ID) "sync_prefs" else "sync_prefs_$id"
    }

    fun setGoogleAccount(context: Context, email: String, displayName: String?): String {
        val cleanEmail = email.trim().lowercase()
        val id = hashEmail(cleanEmail)
        profileDirForId(context, id)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PROFILE_ID, id)
            .putString(KEY_EMAIL, cleanEmail)
            .putString(KEY_DISPLAY_NAME, displayName?.trim() ?: cleanEmail)
            .apply()
        return id
    }

    fun switchToLocal(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PROFILE_ID, LOCAL_PROFILE_ID)
            .remove(KEY_EMAIL)
            .remove(KEY_DISPLAY_NAME)
            .apply()
    }

    /** Copies books/covers/library/bookmarks from local profile into the current Google profile if it is empty. */
    fun migrateLocalToActiveIfEmpty(context: Context): Int {
        val activeId = activeProfileId(context)
        if (activeId == LOCAL_PROFILE_ID) return 0
        val srcDir = context.filesDir
        val dstDir = profileDirForId(context, activeId)
        val dstLib = File(dstDir, "library.json")
        if (dstLib.exists() && dstLib.length() > 4) return 0

        val srcLib = File(srcDir, "library.json")
        if (!srcLib.exists()) return 0

        var copied = 0
        srcLib.copyTo(dstLib, overwrite = true)
        File(srcDir, "books").listFiles()?.forEach { f ->
            if (f.isFile) {
                val target = File(File(dstDir, "books").apply { mkdirs() }, f.name)
                if (!target.exists()) {
                    f.copyTo(target, overwrite = false)
                    copied++
                }
            }
        }
        File(srcDir, "covers").listFiles()?.forEach { f ->
            if (f.isFile) {
                val target = File(File(dstDir, "covers").apply { mkdirs() }, f.name)
                if (!target.exists()) f.copyTo(target, overwrite = false)
            }
        }
        srcDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("bookmarks_") && f.name.endsWith(".json")) {
                val target = File(dstDir, f.name)
                if (!target.exists()) f.copyTo(target, overwrite = false)
            }
        }
        // Copy custom shelves too
        val localShelves = context.getSharedPreferences("shelves_prefs", Context.MODE_PRIVATE)
            .getString("custom_shelves", "[]")
        context.getSharedPreferences(shelvesPrefsName(context), Context.MODE_PRIVATE)
            .edit()
            .putString("custom_shelves", localShelves)
            .apply()

        // Rewrite book/cover file paths inside dst library.json to point to dstDir
        val text = dstLib.readText(Charsets.UTF_8)
        val updated = text.replace(srcDir.absolutePath, dstDir.absolutePath)
        dstLib.writeText(updated, Charsets.UTF_8)
        return copied
    }

    private fun hashEmail(email: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(email.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }
}
