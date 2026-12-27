package com.example

import com.example.ui.MediaPickerFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaPickerFilterTest {

    private val selfPkg = "com.aistudio.livemessage.test"

    @Test
    fun preferredGalleriesAreAllowedForPickAndGetContent() {
        val preferredSamples = listOf(
            Triple("com.sec.android.gallery3d", "com.samsung.android.gallery.app.activity.GalleryActivity", "ギャラリー"),
            Triple("com.google.android.apps.photos", "com.google.android.apps.photos.picker.external.ExternalPickerActivity", "フォト"),
            Triple("com.google.android.apps.photosgo", "com.google.android.apps.photosgo.home.HomeActivity", "Gallery"),
            Triple("org.fossify.gallery", "org.fossify.gallery.activities.MainActivity", "Fossify Gallery"),
            Triple("com.alensw.PicFolder", "com.alensw.PicFolder.GalleryActivity", "QuickPic"),
            Triple("com.amazon.clouddrive.photos", "com.amazon.gallery.thor.app.activity.ThorViewActivity", "Amazon Photos"),
            Triple("deckers.thibault.aves", "deckers.thibault.aves.MainActivity", "Aves")
        )

        for ((pkg, act, label) in preferredSamples) {
            assertTrue("Expected $pkg to be allowed for ACTION_PICK", MediaPickerFilter.isAllowed(pkg, act, label, isGetContent = false, selfPackageName = selfPkg))
            assertTrue("Expected $pkg to be allowed for GET_CONTENT", MediaPickerFilter.isAllowed(pkg, act, label, isGetContent = true, selfPackageName = selfPkg))
            assertTrue("Expected $pkg to be recognized as preferred", MediaPickerFilter.isPreferredGallery(pkg))
        }
    }

    @Test
    fun preferredOrderPlacesSamsungGalleryAndGooglePhotosFirst() {
        assertTrue(
            MediaPickerFilter.preferredRank("com.sec.android.gallery3d") <
                MediaPickerFilter.preferredRank("com.google.android.apps.photos")
        )
        assertTrue(
            MediaPickerFilter.preferredRank("com.google.android.apps.photos") <
                MediaPickerFilter.preferredRank("com.example.unknown.gallery")
        )
        assertEquals(Int.MAX_VALUE, MediaPickerFilter.preferredRank("com.example.unknown.gallery"))
    }

    @Test
    fun fileManagersDocumentPickersAndCloudDrivesAreBlocked() {
        val blockedSamples = listOf(
            Triple("com.sec.android.app.myfiles", "com.sec.android.app.myfiles.external.ui.MainActivity", "マイファイル"),
            Triple("com.google.android.apps.nbu.files", "com.google.android.apps.nbu.files.home.HomeActivity", "Files"),
            Triple("com.android.documentsui", "com.android.documentsui.picker.PickActivity", "ファイル"),
            Triple("com.google.android.documentsui", "com.android.documentsui.picker.PickActivity", "Files"),
            Triple("com.google.android.apps.docs", "com.google.android.apps.docs.app.PickEntryActivity", "Googleドライブ"),
            Triple("com.dropbox.android", "com.dropbox.android.activity.DropboxBrowser", "Dropbox"),
            Triple("com.microsoft.skydrive", "com.microsoft.skydrive.MainActivity", "OneDrive"),
            Triple("com.alphainventor.filemanager", "com.alphainventor.filemanager.activity.MainActivity", "File Manager"),
            Triple("ru.zdevs.zarchiver", "ru.zdevs.zarchiver.ZArchiver", "ZArchiver"),
            Triple("com.vendor.custom", "com.vendor.custom.FileExplorerActivity", "Custom App"),
            Triple("com.vendor.util", "com.vendor.util.MainActivity", "ファイル管理")
        )

        for ((pkg, act, label) in blockedSamples) {
            assertFalse("Expected $pkg ($label) to be blocked for ACTION_PICK", MediaPickerFilter.isAllowed(pkg, act, label, isGetContent = false, selfPackageName = selfPkg))
            assertFalse("Expected $pkg ($label) to be blocked for GET_CONTENT", MediaPickerFilter.isAllowed(pkg, act, label, isGetContent = true, selfPackageName = selfPkg))
        }
    }

    @Test
    fun iconPacksThemesWallpapersContactsCamerasAndSelfAreBlocked() {
        val blockedSamples = listOf(
            Triple(selfPkg, "com.example.MainActivity", "LIVE MESSAGE β"),
            Triple("com.example.minimal.iconpack", "com.example.minimal.MainActivity", "Minimal"),
            Triple("com.example.customizer", "com.example.customizer.IconChangerActivity", "Home"),
            Triple("com.example.app", "com.example.app.PickerActivity", "アイコンパック"),
            Triple("com.example.app", "com.example.app.PickerActivity", "Icon Pack Studio"),
            Triple("com.example.app", "com.example.app.PickerActivity", "아이콘 팩"),
            Triple("com.example.app.icons", "com.example.app.icons.Main", "Candy"),
            Triple("com.samsung.android.themestore", "com.samsung.android.themestore.Main", "Galaxy Themes"),
            Triple("com.samsung.android.app.dressroom", "com.samsung.android.app.dressroom.Main", "Wallpaper"),
            Triple("com.android.contacts", "com.android.contacts.Picker", "連絡先"),
            Triple("com.sec.android.app.camera", "com.sec.android.app.camera.Camera", "カメラ"),
            Triple("com.android.soundpicker", "com.android.soundpicker.SoundPicker", "Sound Picker")
        )

        for ((pkg, act, label) in blockedSamples) {
            assertFalse("Expected $pkg ($label) to be blocked", MediaPickerFilter.isAllowed(pkg, act, label, isGetContent = false, selfPackageName = selfPkg))
        }
    }

    @Test
    fun getContentRequiresGallerySignalForUnknownPackages() {
        // Generic unknown utility allowed by ACTION_PICK should be filtered out for GET_CONTENT
        assertFalse(
            MediaPickerFilter.isAllowed(
                packageName = "com.example.randomtool",
                activityName = "com.example.randomtool.SelectActivity",
                label = "Random Tool",
                isGetContent = true,
                selfPackageName = selfPkg
            )
        )
        // Unknown third-party gallery app IS allowed for GET_CONTENT
        assertTrue(
            MediaPickerFilter.isAllowed(
                packageName = "com.example.simpleviewer",
                activityName = "com.example.simpleviewer.PickActivity",
                label = "My Photo Gallery",
                isGetContent = true,
                selfPackageName = selfPkg
            )
        )
        assertTrue(
            MediaPickerFilter.isAllowed(
                packageName = "jp.example.viewer",
                activityName = "jp.example.viewer.PickActivity",
                label = "シンプルアルバム",
                isGetContent = true,
                selfPackageName = selfPkg
            )
        )
    }
}
