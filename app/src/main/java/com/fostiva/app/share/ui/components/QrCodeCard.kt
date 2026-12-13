package com.fostiva.app.share.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.fostiva.app.R
import com.fostiva.app.share.qr.QrBitmapFactory

/** QR code du jeton sur fond blanc (indispensable pour que les appareils photo le lisent, même en thème sombre). */
@Composable
fun QrCodeCard(url: String, modifier: Modifier = Modifier, size: Dp = 260.dp) {
    val bitmap = remember(url) { QrBitmapFactory.create(url, 720).asImageBitmap() }
    Box(modifier.clip(RoundedCornerShape(24.dp)).background(Color.White).padding(14.dp)) {
        Image(
            bitmap = bitmap,
            contentDescription = stringResource(R.string.share_qr_cd),
            modifier = Modifier.size(size),
            filterQuality = FilterQuality.None,
        )
    }
}