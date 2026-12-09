package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
fun MapAttributionBadge(
    modifier: Modifier = Modifier,
    backgroundAlpha: Float = 0.82f
) {
    Text(
        text = "© OpenTopoMap • OSM",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surface.copy(alpha = backgroundAlpha))
            .padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
fun MapHudIconButton(
    onClick: () -> Unit,
    icon: ImageVector,
    contentDescription: String,
    testTag: String,
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
    contentColor: Color = MaterialTheme.colorScheme.onSurface
) {
    FilledIconButton(
        onClick = onClick,
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = containerColor,
            contentColor = contentColor
        ),
        modifier = modifier
            .size(48.dp)
            .testTag(testTag)
    ) {
        Icon(imageVector = icon, contentDescription = contentDescription)
    }
}

@Composable
fun MapZoomRecenterControlsColumn(
    isFullScreen: Boolean,
    onToggleFullScreen: (() -> Unit)?,
    fullScreenButtonTag: String,
    exitFullScreenButtonTag: String,
    expandContentDescription: String,
    exitContentDescription: String,
    onZoomIn: () -> Unit,
    zoomInTag: String,
    zoomInContentDescription: String,
    onZoomOut: () -> Unit,
    zoomOutTag: String,
    zoomOutContentDescription: String,
    onRecenter: () -> Unit,
    recenterTag: String,
    recenterContentDescription: String,
    modifier: Modifier = Modifier,
    recenterIcon: ImageVector = Icons.Filled.MyLocation
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (onToggleFullScreen != null) {
            MapHudIconButton(
                onClick = onToggleFullScreen,
                icon = if (isFullScreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                contentDescription = if (isFullScreen) exitContentDescription else expandContentDescription,
                testTag = if (isFullScreen) exitFullScreenButtonTag else fullScreenButtonTag,
                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.95f),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        }
        MapHudIconButton(
            onClick = onZoomIn,
            icon = Icons.Filled.Add,
            contentDescription = zoomInContentDescription,
            testTag = zoomInTag
        )
        MapHudIconButton(
            onClick = onZoomOut,
            icon = Icons.Filled.Remove,
            contentDescription = zoomOutContentDescription,
            testTag = zoomOutTag
        )
        MapHudIconButton(
            onClick = onRecenter,
            icon = recenterIcon,
            contentDescription = recenterContentDescription,
            testTag = recenterTag
        )
    }
}
