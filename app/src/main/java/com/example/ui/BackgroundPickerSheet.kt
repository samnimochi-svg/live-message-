package com.example.ui

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Photo
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.model.BackgroundOption

private fun extractPickedUri(data: Intent?): Uri? {
    if (data == null) return null
    return data.data ?: data.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackgroundPickerSheet(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    currentBg: BackgroundOption,
    presetDrawables: List<BackgroundOption.PresetDrawable>,
    presetGradients: List<BackgroundOption.Gradient>,
    presetSolids: List<BackgroundOption.Solid>,
    onSelectOption: (BackgroundOption) -> Unit,
    onSelectPhoto: (Uri) -> Unit,
    onSelectVideo: (Uri) -> Unit
) {
    if (!isOpen) return

    val context = LocalContext.current
    val sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var defaultPhotoLabel by remember { mutableStateOf<String?>(null) }
    var defaultVideoLabel by remember { mutableStateOf<String?>(null) }
    var activeChooserKind by remember { mutableStateOf<MediaPickKind?>(null) }
    var chooserOptions by remember { mutableStateOf<List<PickerAppOption>>(emptyList()) }

    LaunchedEffect(isOpen) {
        defaultPhotoLabel = MediaPickerHelper.getDefaultAppLabel(context, MediaPickKind.PHOTO)
        defaultVideoLabel = MediaPickerHelper.getDefaultAppLabel(context, MediaPickKind.VIDEO)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            onSelectPhoto(uri)
        }
    }

    val videoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            onSelectVideo(uri)
        }
    }

    val photoGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            extractPickedUri(result.data)?.let(onSelectPhoto)
        }
    }

    val videoGalleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            extractPickedUri(result.data)?.let(onSelectVideo)
        }
    }

    fun launchOption(
        kind: MediaPickKind,
        option: PickerAppOption,
        isSavedDefault: Boolean,
        fallbackOptions: List<PickerAppOption>
    ) {
        val launched = runCatching {
            if (option.launchMode == PickerLaunchMode.SYSTEM_PHOTO_PICKER) {
                val request = PickVisualMediaRequest(
                    if (kind == MediaPickKind.PHOTO) {
                        ActivityResultContracts.PickVisualMedia.ImageOnly
                    } else {
                        ActivityResultContracts.PickVisualMedia.VideoOnly
                    }
                )
                if (kind == MediaPickKind.PHOTO) {
                    photoPickerLauncher.launch(request)
                } else {
                    videoPickerLauncher.launch(request)
                }
            } else {
                val intent = MediaPickerHelper.buildLaunchIntent(option, kind)
                if (kind == MediaPickKind.PHOTO) {
                    photoGalleryLauncher.launch(intent)
                } else {
                    videoGalleryLauncher.launch(intent)
                }
            }
        }.isSuccess

        if (!launched) {
            if (isSavedDefault) {
                MediaPickerHelper.clearDefaultApp(context, kind)
                if (kind == MediaPickKind.PHOTO) {
                    defaultPhotoLabel = null
                } else {
                    defaultVideoLabel = null
                }
                if (fallbackOptions.isNotEmpty()) {
                    chooserOptions = fallbackOptions
                    activeChooserKind = kind
                    return
                }
            }
            Toast.makeText(
                context,
                context.getString(R.string.media_picker_launch_failed),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun onMediaButtonClicked(kind: MediaPickKind) {
        val options = MediaPickerHelper.loadOptions(context, kind)
        val savedId = MediaPickerHelper.getDefaultAppId(context, kind)
        val savedOption = MediaPickerHelper.findOptionById(options, savedId)

        if (savedOption != null) {
            launchOption(kind, savedOption, isSavedDefault = true, fallbackOptions = options)
            return
        }

        if (!savedId.isNullOrBlank()) {
            // Previously saved app was uninstalled or is no longer available
            MediaPickerHelper.clearDefaultApp(context, kind)
            if (kind == MediaPickKind.PHOTO) {
                defaultPhotoLabel = null
            } else {
                defaultVideoLabel = null
            }
        }

        if (options.size == 1) {
            launchOption(kind, options.first(), isSavedDefault = false, fallbackOptions = emptyList())
        } else {
            chooserOptions = options
            activeChooserKind = kind
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = Color(0xFF1E1C2B),
        contentColor = Color.White,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 36.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.bg_customize),
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("close_bg_picker")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = Color.LightGray
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 1. Media Upload Buttons (Photo / Video)
            Text(
                text = stringResource(R.string.bg_load_media),
                style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFF93C5FD)),
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Photo button
                OutlinedCard(
                    modifier = Modifier
                        .weight(1f)
                        .height(84.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            onMediaButtonClicked(MediaPickKind.PHOTO)
                        }
                        .testTag("btn_pick_photo"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF28253B))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color(0xFF3B82F6).copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Photo,
                                contentDescription = null,
                                tint = Color(0xFF60A5FA)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.pick_photo),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 14.sp
                            )
                            Text(
                                text = stringResource(R.string.draw_on_photo),
                                color = Color.Gray,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // Video button
                OutlinedCard(
                    modifier = Modifier
                        .weight(1f)
                        .height(84.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable {
                            onMediaButtonClicked(MediaPickKind.VIDEO)
                        }
                        .testTag("btn_pick_video"),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xFF28253B))
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEC4899).copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Movie,
                                contentDescription = null,
                                tint = Color(0xFFF472B6)
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.pick_video),
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                fontSize = 14.sp
                            )
                            Text(
                                text = stringResource(R.string.draw_on_video),
                                color = Color.Gray,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }

            if (defaultPhotoLabel != null || defaultVideoLabel != null) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    defaultPhotoLabel?.let { label ->
                        DefaultPickerChip(
                            text = stringResource(R.string.media_picker_default_photo, label),
                            testTag = "clear_default_photo_picker",
                            modifier = Modifier.weight(1f),
                            onClear = {
                                MediaPickerHelper.clearDefaultApp(context, MediaPickKind.PHOTO)
                                defaultPhotoLabel = null
                            }
                        )
                    }
                    defaultVideoLabel?.let { label ->
                        DefaultPickerChip(
                            text = stringResource(R.string.media_picker_default_video, label),
                            testTag = "clear_default_video_picker",
                            modifier = Modifier.weight(1f),
                            onClear = {
                                MediaPickerHelper.clearDefaultApp(context, MediaPickKind.VIDEO)
                                defaultVideoLabel = null
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 2. Preset Photos
            Text(
                text = stringResource(R.string.bg_recommended_photos),
                style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFF93C5FD)),
                modifier = Modifier.padding(bottom = 8.dp)
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(presetDrawables) { preset ->
                    val isSelected = currentBg is BackgroundOption.PresetDrawable && currentBg.resId == preset.resId
                    Box(
                        modifier = Modifier
                            .size(width = 110.dp, height = 90.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) Color(0xFF00F0FF) else Color.White.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { onSelectOption(preset) }
                            .testTag("preset_${preset.nameRes}")
                    ) {
                        Image(
                            painter = painterResource(id = preset.resId),
                            contentDescription = stringResource(preset.nameRes),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.BottomCenter)
                                .background(Color.Black.copy(alpha = 0.6f))
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(preset.nameRes),
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 3. Preset Gradients
            Text(
                text = stringResource(R.string.section_gradient),
                style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFF93C5FD)),
                modifier = Modifier.padding(bottom = 8.dp)
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(presetGradients) { grad ->
                    val isSelected = currentBg is BackgroundOption.Gradient && currentBg.nameRes == grad.nameRes
                    val brush = Brush.linearGradient(grad.colorsInt.map { Color(it) })
                    Box(
                        modifier = Modifier
                            .size(width = 90.dp, height = 70.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(brush)
                            .border(
                                width = if (isSelected) 3.dp else 1.dp,
                                color = if (isSelected) Color(0xFF00F0FF) else Color.White.copy(alpha = 0.2f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { onSelectOption(grad) }
                            .testTag("grad_${grad.nameRes}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(grad.nameRes),
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 4. Solid Colors
            Text(
                text = stringResource(R.string.section_solid),
                style = MaterialTheme.typography.labelLarge.copy(color = Color(0xFF93C5FD)),
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                presetSolids.forEach { solid ->
                    val isSelected = currentBg is BackgroundOption.Solid && currentBg.colorInt == solid.colorInt
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(Color(solid.colorInt))
                            .border(
                                width = if (isSelected) 3.dp else 1.5.dp,
                                color = if (isSelected) Color(0xFF00F0FF) else Color.White.copy(alpha = 0.3f),
                                shape = CircleShape
                            )
                            .clickable { onSelectOption(solid) }
                            .testTag("solid_${solid.nameRes}")
                    )
                }
            }
        }
    }

    val chooserKind = activeChooserKind
    if (chooserKind != null && chooserOptions.isNotEmpty()) {
        MediaAppChooserDialog(
            kind = chooserKind,
            options = chooserOptions,
            onDismiss = { activeChooserKind = null },
            onSelectJustOnce = { option ->
                activeChooserKind = null
                launchOption(chooserKind, option, isSavedDefault = false, fallbackOptions = emptyList())
            },
            onSelectAlways = { option ->
                MediaPickerHelper.saveDefaultApp(context, chooserKind, option)
                if (chooserKind == MediaPickKind.PHOTO) {
                    defaultPhotoLabel = option.label
                } else {
                    defaultVideoLabel = option.label
                }
                activeChooserKind = null
                launchOption(chooserKind, option, isSavedDefault = true, fallbackOptions = chooserOptions)
            }
        )
    }
}

@Composable
private fun DefaultPickerChip(
    text: String,
    testTag: String,
    modifier: Modifier = Modifier,
    onClear: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFF28253B),
        modifier = modifier.border(
            width = 1.dp,
            color = Color(0xFF00F0FF).copy(alpha = 0.35f),
            shape = RoundedCornerShape(12.dp)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = text,
                color = Color(0xFFE2E8F0),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            IconButton(
                onClick = onClear,
                modifier = Modifier.testTag(testTag)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.cd_clear_default_picker),
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}