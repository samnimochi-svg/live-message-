package com.example.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.R

enum class MediaPickKind(val mimeType: String, val prefIdKey: String, val prefLabelKey: String) {
    PHOTO("image/*", "default_photo_picker_id", "default_photo_picker_label"),
    VIDEO("video/*", "default_video_picker_id", "default_video_picker_label");

    fun externalContentUri(): Uri = when (this) {
        PHOTO -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    }
}

enum class PickerLaunchMode(val priority: Int) {
    PICK_DATA_AND_TYPE(3),
    PICK_TYPE_ONLY(2),
    GET_CONTENT(1),
    SYSTEM_PHOTO_PICKER(0)
}

data class PickerAppOption(
    val id: String,
    val label: String,
    val subtitle: String? = null,
    val packageName: String,
    val activityName: String,
    val launchMode: PickerLaunchMode,
    val icon: ImageBitmap? = null,
    val isPreferredGallery: Boolean = false
)

/**
 * Pure-Kotlin filter that keeps gallery/album/photo/video apps while excluding
 * file managers, document pickers, cloud drives, icon packs, theme/wallpaper apps,
 * contacts, sound pickers, and cameras.
 */
object MediaPickerFilter {

    val PREFERRED_GALLERY_PACKAGES: List<String> = listOf(
        "com.sec.android.gallery3d",           // Samsung / Galaxy Gallery
        "com.google.android.apps.photos",      // Google Photos
        "com.google.android.apps.photosgo",    // Gallery by Google
        "org.fossify.gallery",                 // Fossify Gallery
        "com.simplemobiletools.gallery.pro",   // Simple Gallery Pro
        "com.simplemobiletools.gallery",       // Simple Gallery
        "com.alensw.PicFolder",                // QuickPic
        "deckers.thibault.aves",               // Aves Gallery
        "com.miui.gallery",                    // Xiaomi Gallery
        "com.oneplus.gallery",                 // OnePlus Gallery
        "com.coloros.gallery3d",               // OPPO / ColorOS Gallery
        "com.oplus.gallery",                   // Oplus / Realme Gallery
        "com.heytap.gallery",                  // HeyTap Gallery
        "com.sonyericsson.album",              // Sony Album
        "com.huawei.photos",                   // Huawei Gallery
        "com.vivo.gallery",                    // vivo Gallery
        "com.motorola.MotGallery2",            // Motorola Gallery
        "com.asus.gallery",                    // ASUS Gallery
        "com.android.gallery3d",               // AOSP / OEM Gallery
        "com.amazon.clouddrive.photos",        // Amazon Photos
        "com.diune.pictures",                  // Piktures
        "org.horaapps.leafpic",                // LeafPic
        "com.fstop.photo",                     // F-Stop Gallery
        "com.memoria.photos.gallery"           // Memoria Gallery
    )

    private val preferredPackageSet: Set<String> = PREFERRED_GALLERY_PACKAGES
        .map { it.lowercase() }
        .toSet()

    val BLOCKED_PACKAGES: Set<String> = setOf(
        // File managers & document pickers
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.sec.android.app.myfiles",
        "com.google.android.apps.nbu.files",
        "com.alphainventor.filemanager",
        "com.estrongs.android.pop",
        "com.cxinventor.file.explorer",
        "pl.solidexplorer2",
        "com.ghisler.android.TotalCommander",
        "com.lonelycatgames.Xplore",
        "com.mobisystems.fileman",
        "ru.zdevs.zarchiver",
        "me.zhanghai.android.files",
        "com.amaze.filemanager",
        "com.mi.android.globalFileexplorer",
        "com.coloros.filemanager",
        "com.oneplus.filemanager",
        "com.asus.filemanager",
        // Cloud drives & storage
        "com.google.android.apps.docs",
        "com.dropbox.android",
        "com.microsoft.skydrive",
        "com.box.android",
        "com.mega.privacy.android.app",
        "com.nextcloud.client",
        "com.owncloud.android",
        // Themes, icon customizers, wallpapers, launchers
        "com.samsung.android.themestore",
        "com.samsung.android.themedesigner",
        "com.samsung.android.app.dressroom",
        "com.teslacoilsw.launcher",
        "com.anddoes.launcher",
        "org.adw.launcher",
        "com.android.wallpaper.livepicker",
        "com.android.wallpapercropper",
        // Contacts, sound pickers, cameras
        "com.android.contacts",
        "com.google.android.contacts",
        "com.samsung.android.app.contacts",
        "com.android.providers.media",
        "com.android.soundpicker",
        "com.samsung.android.app.soundpicker",
        "com.sec.android.app.camera",
        "com.google.android.GoogleCamera",
        "com.android.camera",
        "com.android.camera2"
    ).map { it.lowercase() }.toSet()

    private val BLOCKED_PACKAGE_KEYWORDS: List<String> = listOf(
        "iconpack", "icon_pack", "iconchanger", "icon_changer",
        "iconmaker", "icon_maker", "iconstudio", "iconcreator",
        "adaptiveicon", ".icons", "icons.", "_icons",
        "myfiles", "filemanager", "file_manager", "fileexplorer", "file_explorer",
        "filebrowser", "file_browser", "filecommander", "filepicker", "file_picker",
        "documentsui", "documentpicker", "document_picker", "docpicker",
        "zarchiver", "solidexplorer", "totalcmd", "xplore", "archiv",
        "themestore", "themepark", "dressroom",
        "novalauncher", "apexlauncher", "adwlauncher",
        "wallpapercropper", "livewallpaper", "wallpaperpicker",
        "soundpicker", "ringtone", "contactpicker", ".contacts",
        "pdfviewer", "pdfreader", "docviewer", "wpsoffice"
    )

    private val BLOCKED_LABEL_KEYWORDS: List<String> = listOf(
        // Icon packs & customizers
        "icon pack", "iconpack", "icon changer", "icon maker", "icon studio",
        "icon creator", "adaptive icon", "アイコン", "아이콘",
        // File managers & document pickers
        "my files", "files by google", "file manager", "file explorer", "file browser",
        "file commander", "file picker", "documents", "zarchiver", "total commander",
        "ファイル", "マイファイル", "エクスプローラー", "ドキュメント",
        "파일 관리자", "내 파일", "파일 탐색기", "문서",
        // Cloud drives
        "google drive", "googleドライブ", "onedrive", "dropbox", "icloud", "mega",
        "ドライブ", "드라이브",
        // Themes / wallpapers / contacts / sounds / cameras
        "theme store", "theme park", "themes", "テーマ", "테마",
        "wallpaper", "壁紙", "배경화면",
        "contacts", "連絡先", "연락처",
        "ringtone", "sound picker", "着信音", "벨소리",
        "camera", "カメラ", "카메라"
    )

    private val GALLERY_ALLOW_KEYWORDS: List<String> = listOf(
        "gallery", "photos", "photo", "album", "picture", "picfolder", "aves",
        "piktures", "leafpic", "fstop", "video", "movie", "media",
        "ギャラリー", "フォト", "写真", "アルバム", "画像", "動画", "ムービー",
        "갤러리", "사진", "앨범", "포토", "동영상", "비디오"
    )

    fun isPreferredGallery(packageName: String): Boolean {
        return packageName.lowercase() in preferredPackageSet
    }

    fun preferredRank(packageName: String): Int {
        val lower = packageName.lowercase()
        val idx = PREFERRED_GALLERY_PACKAGES.indexOfFirst { it.lowercase() == lower }
        return if (idx >= 0) idx else Int.MAX_VALUE
    }

    fun isAllowed(
        packageName: String,
        activityName: String,
        label: String,
        isGetContent: Boolean,
        selfPackageName: String
    ): Boolean {
        val pkg = packageName.lowercase()
        val act = activityName.lowercase()
        val lbl = label.lowercase().trim()

        if (pkg.isBlank() || pkg == selfPackageName.lowercase()) return false
        if (pkg in BLOCKED_PACKAGES) return false

        // Always allow known gallery apps (unless explicitly blocked above)
        if (pkg in preferredPackageSet) return true

        // Exclude blocked package / activity patterns
        val combinedComponent = "$pkg/$act"
        if (BLOCKED_PACKAGE_KEYWORDS.any { combinedComponent.contains(it) }) return false

        // Exclude exact ambiguous labels and blocked label keywords
        if (lbl == "files" || lbl == "file" || lbl == "box" || lbl == "drive" || lbl == "icons" || lbl == "icon") {
            return false
        }
        if (BLOCKED_LABEL_KEYWORDS.any { lbl.contains(it) }) return false

        // For ACTION_GET_CONTENT, require a clear gallery/photo/album/video signal
        // so unrelated apps (e.g., generic pickers, audio tools, utilities) never slip in.
        if (isGetContent) {
            val haystack = "$pkg $act $lbl"
            if (GALLERY_ALLOW_KEYWORDS.none { haystack.contains(it) }) return false
        }

        return true
    }
}

object MediaPickerHelper {
    const val SYSTEM_PHOTO_PICKER_ID = "__photo_picker__"
    private const val PREFS_NAME = "media_picker_prefs"
    private const val ICON_PX = 128

    private data class Candidate(
        val resolveInfo: ResolveInfo,
        val mode: PickerLaunchMode
    )

    fun loadOptions(context: Context, kind: MediaPickKind): List<PickerAppOption> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val candidatesByPackage = LinkedHashMap<String, Candidate>()

        val queries = listOf(
            Intent(Intent.ACTION_PICK).apply {
                setDataAndType(kind.externalContentUri(), kind.mimeType)
            } to PickerLaunchMode.PICK_DATA_AND_TYPE,
            Intent(Intent.ACTION_PICK).apply {
                type = kind.mimeType
            } to PickerLaunchMode.PICK_TYPE_ONLY,
            Intent(Intent.ACTION_GET_CONTENT).apply {
                type = kind.mimeType
            } to PickerLaunchMode.GET_CONTENT
        )

        for ((intent, mode) in queries) {
            val resolved = queryActivitiesCompat(pm, intent)
            for (info in resolved) {
                val ai = info.activityInfo ?: continue
                if (!ai.exported || ai.packageName == null || ai.name == null) continue

                val label = runCatching { info.loadLabel(pm).toString() }
                    .getOrDefault(ai.packageName)
                val allowed = MediaPickerFilter.isAllowed(
                    packageName = ai.packageName,
                    activityName = ai.name,
                    label = label,
                    isGetContent = (mode == PickerLaunchMode.GET_CONTENT),
                    selfPackageName = selfPkg
                )
                if (!allowed) continue

                val existing = candidatesByPackage[ai.packageName]
                if (existing == null || mode.priority > existing.mode.priority) {
                    candidatesByPackage[ai.packageName] = Candidate(info, mode)
                }
            }
        }

        val appOptions = candidatesByPackage.values.mapNotNull { candidate ->
            val ai = candidate.resolveInfo.activityInfo ?: return@mapNotNull null
            val pkg = ai.packageName ?: return@mapNotNull null
            val cls = ai.name ?: return@mapNotNull null
            val label = runCatching { candidate.resolveInfo.loadLabel(pm).toString() }
                .getOrDefault(pkg)
                .ifBlank { pkg }
            val iconBitmap = runCatching {
                candidate.resolveInfo.loadIcon(pm)?.toSafeImageBitmap(ICON_PX)
            }.getOrNull()
            PickerAppOption(
                id = "$pkg/$cls",
                label = label,
                packageName = pkg,
                activityName = cls,
                launchMode = candidate.mode,
                icon = iconBitmap,
                isPreferredGallery = MediaPickerFilter.isPreferredGallery(pkg)
            )
        }

        val preferred = appOptions
            .filter { it.isPreferredGallery }
            .sortedWith(
                compareBy<PickerAppOption> { MediaPickerFilter.preferredRank(it.packageName) }
                    .thenBy { it.label.lowercase() }
            )

        val others = appOptions
            .filterNot { it.isPreferredGallery }
            .sortedBy { it.label.lowercase() }

        val systemOption = PickerAppOption(
            id = SYSTEM_PHOTO_PICKER_ID,
            label = context.getString(R.string.media_picker_system_name),
            subtitle = context.getString(R.string.media_picker_system_subtitle),
            packageName = "",
            activityName = "",
            launchMode = PickerLaunchMode.SYSTEM_PHOTO_PICKER,
            icon = null,
            isPreferredGallery = false
        )

        return preferred + systemOption + others
    }

    fun buildLaunchIntent(option: PickerAppOption, kind: MediaPickKind): Intent {
        val intent = when (option.launchMode) {
            PickerLaunchMode.PICK_DATA_AND_TYPE -> Intent(Intent.ACTION_PICK).apply {
                setDataAndType(kind.externalContentUri(), kind.mimeType)
            }
            PickerLaunchMode.PICK_TYPE_ONLY -> Intent(Intent.ACTION_PICK).apply {
                type = kind.mimeType
            }
            PickerLaunchMode.GET_CONTENT -> Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = kind.mimeType
            }
            PickerLaunchMode.SYSTEM_PHOTO_PICKER -> Intent(Intent.ACTION_PICK).apply {
                setDataAndType(kind.externalContentUri(), kind.mimeType)
            }
        }
        intent.component = ComponentName(option.packageName, option.activityName)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return intent
    }

    fun getDefaultAppId(context: Context, kind: MediaPickKind): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(kind.prefIdKey, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun getDefaultAppLabel(context: Context, kind: MediaPickKind): String? {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(kind.prefLabelKey, null)
            ?.takeIf { it.isNotBlank() }
    }

    fun saveDefaultApp(context: Context, kind: MediaPickKind, option: PickerAppOption) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(kind.prefIdKey, option.id)
            .putString(kind.prefLabelKey, option.label)
            .apply()
    }

    fun clearDefaultApp(context: Context, kind: MediaPickKind) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(kind.prefIdKey)
            .remove(kind.prefLabelKey)
            .apply()
    }

    fun findOptionById(options: List<PickerAppOption>, id: String?): PickerAppOption? {
        if (id.isNullOrBlank()) return null
        return options.firstOrNull { it.id == id }
            ?: run {
                val pkg = id.substringBefore('/', "")
                if (pkg.isNotEmpty() && id != SYSTEM_PHOTO_PICKER_ID) {
                    options.firstOrNull { it.packageName == pkg }
                } else {
                    null
                }
            }
    }

    private fun queryActivitiesCompat(pm: PackageManager, intent: Intent): List<ResolveInfo> {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList())
    }

    private fun Drawable.toSafeImageBitmap(sizePx: Int): ImageBitmap {
        if (this is BitmapDrawable && bitmap != null && !bitmap.isRecycled) {
            val scaled = if (bitmap.width > sizePx || bitmap.height > sizePx) {
                Bitmap.createScaledBitmap(bitmap, sizePx, sizePx, true)
            } else {
                bitmap
            }
            return scaled.asImageBitmap()
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        setBounds(0, 0, canvas.width, canvas.height)
        draw(canvas)
        return bmp.asImageBitmap()
    }
}

@Composable
fun MediaAppChooserDialog(
    kind: MediaPickKind,
    options: List<PickerAppOption>,
    onDismiss: () -> Unit,
    onSelectJustOnce: (PickerAppOption) -> Unit,
    onSelectAlways: (PickerAppOption) -> Unit
) {
    var selectedId by remember(options) { mutableStateOf(options.firstOrNull()?.id) }
    val selectedOption = options.firstOrNull { it.id == selectedId }
    val titleRes = if (kind == MediaPickKind.PHOTO) {
        R.string.media_picker_photo_title
    } else {
        R.string.media_picker_video_title
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = true)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xFF1E1C2B),
            contentColor = Color.White,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(24.dp))
                .testTag("media_app_chooser_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(titleRes),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("close_media_chooser")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.cd_close),
                            tint = Color.LightGray
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    items(options, key = { it.id }) { option ->
                        val isSelected = option.id == selectedId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isSelected) Color(0xFF00F0FF).copy(alpha = 0.14f)
                                    else Color(0xFF28253B)
                                )
                                .border(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) Color(0xFF00F0FF)
                                    else Color.White.copy(alpha = 0.08f),
                                    shape = RoundedCornerShape(14.dp)
                                )
                                .clickable { selectedId = option.id }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                                .testTag("picker_option_${option.packageName.ifEmpty { "system" }}"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (option.icon != null) {
                                Image(
                                    bitmap = option.icon,
                                    contentDescription = null,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            } else {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (kind == MediaPickKind.PHOTO) {
                                                Color(0xFF3B82F6).copy(alpha = 0.22f)
                                            } else {
                                                Color(0xFFEC4899).copy(alpha = 0.22f)
                                            }
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = if (kind == MediaPickKind.PHOTO) {
                                            Icons.Default.PhotoLibrary
                                        } else {
                                            Icons.Default.VideoLibrary
                                        },
                                        contentDescription = null,
                                        tint = if (kind == MediaPickKind.PHOTO) {
                                            Color(0xFF60A5FA)
                                        } else {
                                            Color(0xFFF472B6)
                                        },
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = option.label,
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (!option.subtitle.isNullOrBlank()) {
                                    Text(
                                        text = option.subtitle,
                                        color = Color(0xFFA0A0B8),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (isSelected) {
                                Spacer(modifier = Modifier.width(8.dp))
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = Color(0xFF00F0FF),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { selectedOption?.let(onSelectJustOnce) },
                        enabled = selectedOption != null,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = Color.White
                        ),
                        border = androidx.compose.foundation.BorderStroke(
                            width = 1.dp,
                            color = if (selectedOption != null) {
                                Color.White.copy(alpha = 0.28f)
                            } else {
                                Color.White.copy(alpha = 0.12f)
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("media_picker_just_once")
                    ) {
                        Text(
                            text = stringResource(R.string.media_picker_just_once),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        onClick = { selectedOption?.let(onSelectAlways) },
                        enabled = selectedOption != null,
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00F0FF),
                            contentColor = Color(0xFF0B0E17)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("media_picker_always")
                    ) {
                        Text(
                            text = stringResource(R.string.media_picker_always),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
