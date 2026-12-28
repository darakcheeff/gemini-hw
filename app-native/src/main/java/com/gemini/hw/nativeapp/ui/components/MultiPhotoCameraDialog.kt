package com.gemini.hw.nativeapp.ui.components

import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.gemini.hw.core.model.Attachment
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * In-app multi-photo camera dialog backed by [LiveCameraPreview].
 * Lets the user snap multiple photos in a row, review/delete thumbnails,
 * and attach them all as a single batch into the chat.
 */
@Composable
fun MultiPhotoCameraDialog(
    onDismiss: () -> Unit,
    onPhotosConfirmed: (List<Attachment>) -> Unit,
    onOpenSystemCamera: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { LiveCameraController() }
    var useFrontCamera by remember { mutableStateOf(false) }
    var capturedFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var flashAlpha by remember { mutableFloatStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
        ) {
            LiveCameraPreview(
                controller = controller,
                useFrontCamera = useFrontCamera,
                modifier = Modifier.fillMaxSize()
            )

            // Brief white shutter flash
            if (flashAlpha > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = flashAlpha))
                )
            }

            // Top bar: Close, optional system camera, Flip camera
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.55f))
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = Color.White)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onOpenSystemCamera != null) {
                        Surface(
                            onClick = {
                                onDismiss()
                                onOpenSystemCamera()
                            },
                            shape = RoundedCornerShape(20.dp),
                            color = Color.Black.copy(alpha = 0.55f)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.CameraAlt,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Системная", color = Color.White, fontSize = 12.sp)
                            }
                        }
                    }

                    IconButton(
                        onClick = { useFrontCamera = !useFrontCamera },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                    ) {
                        Icon(
                            Icons.Default.Cameraswitch,
                            contentDescription = "Переключить камеру",
                            tint = Color.White
                        )
                    }
                }
            }

            // Bottom area: thumbnail strip + shutter + confirm batch button
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .align(Alignment.BottomCenter)
                    .background(Color.Black.copy(alpha = 0.62f))
                    .padding(top = 12.dp, bottom = 20.dp)
            ) {
                if (capturedFiles.isNotEmpty()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 14.dp)
                    ) {
                        itemsIndexed(capturedFiles) { idx, file ->
                            Box(modifier = Modifier.size(64.dp)) {
                                AsyncImage(
                                    model = file,
                                    contentDescription = "Фото ${idx + 1}",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                                )
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(22.dp)
                                        .align(Alignment.TopEnd)
                                        .offset(x = 4.dp, y = (-4).dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.8f))
                                        .clickable {
                                            capturedFiles = capturedFiles.filterIndexed { i, _ -> i != idx }
                                        }
                                ) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Удалить",
                                        tint = Color.White,
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Counter badge on the left
                    Box(
                        modifier = Modifier.width(96.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        Text(
                            text = if (capturedFiles.isEmpty()) "Сделайте фото" else "Фото: ${capturedFiles.size}",
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    // Shutter button (center)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .border(4.dp, Color.White, CircleShape)
                            .padding(6.dp)
                            .clip(CircleShape)
                            .background(Color.White)
                            .clickable {
                                val rawFile = controller.captureFrameFile(context, maxDim = 2048)
                                if (rawFile != null) {
                                    // Give each photo a unique file name so multiple shots don't overwrite live_cam_frame.jpg
                                    val uniqueFile = File(context.cacheDir, "cam_batch_${System.currentTimeMillis()}_${capturedFiles.size + 1}.jpg")
                                    try {
                                        rawFile.copyTo(uniqueFile, overwrite = true)
                                        capturedFiles = capturedFiles + uniqueFile
                                        scope.launch {
                                            flashAlpha = 0.45f
                                            delay(90)
                                            flashAlpha = 0f
                                        }
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Ошибка сохранения фото", Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    Toast.makeText(context, "Камера ещё готовится...", Toast.LENGTH_SHORT).show()
                                }
                            }
                    ) {}

                    // Confirm batch button (right)
                    Box(
                        modifier = Modifier.width(96.dp),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Button(
                            onClick = {
                                val atts = capturedFiles.mapIndexed { idx, f ->
                                    Attachment(
                                        id = "cam_${System.currentTimeMillis()}_$idx",
                                        name = "Камера_${idx + 1}.jpg",
                                        mimeType = "image/jpeg",
                                        localUri = Uri.fromFile(f).toString(),
                                        sizeBytes = f.length()
                                    )
                                }
                                onPhotosConfirmed(atts)
                            },
                            enabled = capturedFiles.isNotEmpty(),
                            shape = RoundedCornerShape(24.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White,
                                disabledContainerColor = Color.White.copy(alpha = 0.18f),
                                disabledContentColor = Color.White.copy(alpha = 0.45f)
                            )
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("${capturedFiles.size}", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
