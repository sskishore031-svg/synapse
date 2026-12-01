package com.siamts.synapse.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.siamts.synapse.data.local.SessionManager
import com.siamts.synapse.data.remote.RetrofitClient
import com.siamts.synapse.ui.theme.SunsetOrange
import java.io.File

/**
 * Shared circular avatar renderer that resolves local `file://`/`content://`, Base64, and remote HTTP URLs,
 * automatically falls back to the user's cached local avatar file if a remote URL fails to load,
 * and displays crisp initials whenever no readable image is available (preventing blank orange circles).
 */
@Composable
fun UserAvatarCircle(
    photoUri: String?,
    initials: String,
    modifier: Modifier = Modifier,
    userId: Int = 0,
    contentDescription: String = "Profile Photo",
    initialsColor: Color = SunsetOrange,
    initialsFontSize: TextUnit = 16.sp,
    initialsFontWeight: FontWeight = FontWeight.Bold,
) {
    val context = LocalContext.current
    val resolvedUid = userId.takeIf { it > 0 }
        ?: (SessionManager.getInstanceOrNull()?.getUserIdCached()?.takeIf { it > 0 } ?: 0)

    val localFallbackFile = remember(resolvedUid, photoUri) {
        if (resolvedUid > 0) {
            File(context.filesDir, "avatars/avatar_$resolvedUid.jpg").takeIf { it.exists() && it.length() > 0L }
        } else {
            null
        }
    }

    val primaryModel = remember(photoUri, localFallbackFile) {
        val resolved = RetrofitClient.resolveImageModel(photoUri)
        when {
            resolved is File && resolved.exists() && resolved.length() > 0L -> resolved
            resolved is File -> localFallbackFile
            resolved is String && resolved.isNotBlank() -> resolved
            resolved != null && resolved !is String -> resolved
            else -> null
        }
    }

    var primaryFailed by remember(primaryModel) { mutableStateOf(false) }
    var fallbackFailed by remember(localFallbackFile, primaryFailed) { mutableStateOf(false) }
    var imageLoaded by remember(primaryModel, localFallbackFile) { mutableStateOf(false) }

    val activeModel: Any? = when {
        primaryModel != null && !primaryFailed -> primaryModel
        !photoUri.isNullOrBlank() && localFallbackFile != null && !fallbackFailed -> localFallbackFile
        else -> null
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        if (activeModel == null || !imageLoaded) {
            Text(
                text = initials.ifBlank { "S" },
                color = initialsColor,
                fontSize = initialsFontSize,
                fontWeight = initialsFontWeight,
            )
        }
        if (activeModel != null) {
            AsyncImage(
                model = activeModel,
                contentDescription = contentDescription,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape),
                contentScale = ContentScale.Crop,
                onSuccess = { imageLoaded = true },
                onError = {
                    imageLoaded = false
                    if (!primaryFailed && primaryModel != null && activeModel == primaryModel) {
                        primaryFailed = true
                    } else {
                        fallbackFailed = true
                    }
                }
            )
        }
    }
}
