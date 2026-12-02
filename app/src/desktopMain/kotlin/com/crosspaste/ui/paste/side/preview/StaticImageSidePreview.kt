package com.crosspaste.ui.paste.side.preview

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.compose.AsyncImagePainter
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import com.crosspaste.image.coil.ImageItem
import com.crosspaste.paste.item.PasteFileCoordinate
import com.crosspaste.ui.base.SmartImageDisplayStrategy
import com.crosspaste.ui.base.TransparentBackground
import okio.Path

internal const val MAX_HISTORY_THUMBNAIL_EDGE = 224

@Composable
fun BoxScope.StaticImageSidePreview(
    imagePath: Path,
    pasteFileCoordinate: PasteFileCoordinate,
    intSize: IntSize?,
    targetSizePx: Size,
    smartImageDisplayStrategy: SmartImageDisplayStrategy,
    imageLoader: ImageLoader,
    platformContext: PlatformContext,
) {
    val requestSize =
        remember(targetSizePx, intSize) {
            if (intSize != null && intSize.width > 0 && intSize.height > 0) {
                smartImageDisplayStrategy.computeRequestSize(
                    srcSize = Size(intSize.width.toFloat(), intSize.height.toFloat()),
                    dstSize = targetSizePx,
                )
            } else {
                targetSizePx
            }
        }

    // Size history thumbnails for the card, with a fixed limit on large displays.
    val thumbnailDensity = LocalDensity.current.density.coerceAtLeast(1f)
    val divisor =
        maxOf(thumbnailDensity, maxOf(requestSize.width, requestSize.height) / MAX_HISTORY_THUMBNAIL_EDGE)
    val request =
        remember(pasteFileCoordinate, requestSize, divisor) {
            ImageRequest
                .Builder(platformContext)
                .data(ImageItem(pasteFileCoordinate))
                .size(
                    width = (requestSize.width / divisor).toInt().coerceAtLeast(1),
                    height = (requestSize.height / divisor).toInt().coerceAtLeast(1),
                ).precision(Precision.INEXACT)
                .crossfade(true)
                .build()
        }

    SubcomposeAsyncImage(
        modifier = Modifier.fillMaxSize().clipToBounds(),
        model = request,
        imageLoader = imageLoader,
        contentDescription = "imageType",
        contentScale = ContentScale.Fit,
        content = {
            val state by painter.state.collectAsState()
            when (state) {
                is AsyncImagePainter.State.Loading -> ImagePreviewLoadingIndicator()
                is AsyncImagePainter.State.Error -> ImagePreviewBrokenIcon(imagePath.name)
                else -> {
                    val intrinsicSize = painter.intrinsicSize
                    val displayResult =
                        smartImageDisplayStrategy.compute(
                            srcSize = Size(intrinsicSize.width, intrinsicSize.height),
                            dstSize = targetSizePx,
                        )
                    TransparentBackground(modifier = Modifier.matchParentSize())
                    SubcomposeAsyncImageContent(
                        contentScale = displayResult.contentScale,
                        alignment = displayResult.alignment,
                    )
                }
            }
        },
    )
}
