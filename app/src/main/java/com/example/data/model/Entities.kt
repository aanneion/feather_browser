package com.example.data.model

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "browser_profiles")
data class BrowserProfile(
    @PrimaryKey val id: String,
    val displayName: String,
    val iconName: String = "person",
    val colorHex: String = "#3B82F6",
    val createdAt: Long = System.currentTimeMillis(),
    val isPrivate: Boolean = false,
    val fingerprintPreset: String = "DEFAULT",
    val customUserAgent: String = "",
    // Per-profile privacy defaults. These seed the profile's WebViews and the settings
    // screen shows/updates the active profile's values.
    @ColumnInfo(defaultValue = "1")
    val adBlockEnabled: Boolean = true,
    @ColumnInfo(defaultValue = "1")
    val blockThirdPartyCookies: Boolean = true,
    @ColumnInfo(defaultValue = "1")
    val backgroundPlayEnabled: Boolean = true,
    // Per-profile isolation & anti-fingerprinting extensions (schema v6)
    @ColumnInfo(defaultValue = "0")
    val fingerprintSeed: Long = 0L,
    @ColumnInfo(defaultValue = "1")
    val webRtcProtectionEnabled: Boolean = true,
    @ColumnInfo(defaultValue = "")
    val proxyUrl: String = "",
    @ColumnInfo(defaultValue = "0")
    val requireDeviceAuth: Boolean = false
)

@Entity(tableName = "browser_tabs")
data class BrowserTab(
    @PrimaryKey val id: String,
    val profileId: String,
    val url: String = "",
    val title: String = "New Tab",
    val faviconUrl: String? = null,
    val lastAccessedAt: Long = System.currentTimeMillis(),
    val isPrivate: Boolean = false,
    val isDesktopMode: Boolean = false
)

@Entity(tableName = "bookmarks")
data class Bookmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: String,
    val folderName: String = "Mobile Bookmarks",
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "history_entries")
data class HistoryItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: String,
    val url: String,
    val title: String,
    val visitedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "downloads")
data class DownloadItem(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val profileId: String,
    val url: String,
    val filename: String,
    val mimeType: String,
    val status: String = "COMPLETED", // DOWNLOADING, COMPLETED, FAILED
    val fileUri: String? = null,
    val fileSizeBytes: Long = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "site_adblock_exceptions")
data class SiteException(
    @PrimaryKey val domain: String,
    val isAdBlockDisabled: Boolean = true,
    val addedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "custom_shortcuts")
data class CustomShortcut(
    @PrimaryKey val id: String,
    val profileId: String,
    val title: String,
    val url: String,
    val position: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "dismissed_shortcuts")
data class DismissedShortcut(
    @PrimaryKey val id: String,
    val profileId: String,
    val url: String,
    val dismissedAt: Long = System.currentTimeMillis()
)

data class TopSiteDto(
    val url: String,
    val title: String,
    val visitCount: Int
)

/** An installed userscript. Scripts are global across profiles in v1. */
@Entity(tableName = "user_scripts")
data class UserScriptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val code: String,
    val enabled: Boolean = true,
    /** URL the script was installed from, empty for locally written scripts. */
    val sourceUrl: String = "",
    /**
     * Cached @require sources and @resource payloads, fetched at install /
     * update time so page loads never hit the network. JSON object:
     * {"requires":[source,...],"resources":{name:{"mime":..,"base64":..,"url":..}}}
     */
    val dependencyCache: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/** One GM_setValue entry, scoped to its script. Value is JSON-encoded. */
@Entity(tableName = "user_script_values", primaryKeys = ["scriptId", "key"])
data class UserScriptValueEntity(
    val scriptId: Long,
    val key: String,
    val jsonValue: String
)
