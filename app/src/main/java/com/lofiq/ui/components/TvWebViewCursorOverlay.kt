package com.lofiq.ui.components

import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.webkit.WebView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mouse
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lofiq.ui.theme.AccentWhite
import com.lofiq.ui.theme.BackgroundBlack
import com.lofiq.ui.theme.TextSecondary
import kotlin.math.roundToInt

/**
 * Smart TV virtual remote cursor & scroll overlay wrapping an interactive OAuth WebView.
 * Lets users move an unmistakable pointer with TV remote D-pad arrows and click any HTML
 * element ("Continue with Google", Email, Password, Next) using OK/DPAD_CENTER, or toggle
 * into native WebView/keyboard mode when typing.
 */
@Composable
fun TvWebViewCursorOverlay(
    webView: WebView?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val cursorPadFocusRequester = remember { FocusRequester() }
    var cursorEnabled by remember { mutableStateOf(true) }
    var padHasFocus by remember { mutableStateOf(false) }

    var cursorX by remember { mutableFloatStateOf(-1f) }
    var cursorY by remember { mutableFloatStateOf(-1f) }

    LaunchedEffect(cursorEnabled) {
        if (cursorEnabled) {
            runCatching { cursorPadFocusRequester.requestFocus() }
        }
    }

    fun dispatchWebViewTap(x: Float, y: Float) {
        val wv = webView ?: return
        val downTime = SystemClock.uptimeMillis()
        val downEvent = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        val upEvent = MotionEvent.obtain(downTime, downTime + 45L, MotionEvent.ACTION_UP, x, y, 0)
        wv.dispatchTouchEvent(downEvent)
        wv.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Slim TV Remote Control Helper Strip
        Surface(
            color = Color(0xFF15151C),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (cursorEnabled) {
                        "Remote Cursor: Arrows move • OK clicks • Use Scroll Up/Down if page is long"
                    } else {
                        "Typing / Native Mode: Use keyboard or switch back to Cursor"
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        color = TextSecondary,
                        fontSize = 11.5.sp
                    ),
                    modifier = Modifier.weight(1f).padding(end = 10.dp)
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvOverlayPillButton(
                        icon = if (cursorEnabled) Icons.Rounded.Keyboard else Icons.Rounded.Mouse,
                        label = if (cursorEnabled) "Typing Mode" else "Cursor Mode",
                        isActive = cursorEnabled,
                        onClick = { cursorEnabled = !cursorEnabled }
                    )
                    TvOverlayPillButton(
                        icon = Icons.Rounded.ArrowUpward,
                        label = "Up",
                        onClick = { webView?.scrollBy(0, -240) }
                    )
                    TvOverlayPillButton(
                        icon = Icons.Rounded.ArrowDownward,
                        label = "Down",
                        onClick = { webView?.scrollBy(0, 240) }
                    )
                    TvOverlayPillButton(
                        icon = Icons.Rounded.Close,
                        label = "Close",
                        onClick = onClose
                    )
                }
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val stepPx = with(density) { 28.dp.toPx() }

            LaunchedEffect(widthPx, heightPx) {
                if (cursorX < 0f && widthPx > 0f && heightPx > 0f) {
                    cursorX = widthPx * 0.5f
                    cursorY = heightPx * 0.42f
                }
            }

            // Underlying interactive WebView
            content()

            // Transparent focus interceptor when Cursor Mode is enabled
            if (cursorEnabled) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(cursorPadFocusRequester)
                        .onFocusChanged { padHasFocus = it.isFocused }
                        .focusable()
                        .onPreviewKeyEvent { keyEvent ->
                            if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (keyEvent.nativeKeyEvent.keyCode) {
                                KeyEvent.KEYCODE_DPAD_LEFT -> {
                                    cursorX = (cursorX - stepPx).coerceIn(12f, (widthPx - 12f).coerceAtLeast(12f))
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                    cursorX = (cursorX + stepPx).coerceIn(12f, (widthPx - 12f).coerceAtLeast(12f))
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_UP -> {
                                    if (cursorY <= 44f) {
                                        webView?.scrollBy(0, -180)
                                    } else {
                                        cursorY = (cursorY - stepPx).coerceIn(12f, (heightPx - 12f).coerceAtLeast(12f))
                                    }
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_DOWN -> {
                                    if (cursorY >= heightPx - 44f) {
                                        webView?.scrollBy(0, 180)
                                    } else {
                                        cursorY = (cursorY + stepPx).coerceIn(12f, (heightPx - 12f).coerceAtLeast(12f))
                                    }
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_CENTER,
                                KeyEvent.KEYCODE_ENTER,
                                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                                    dispatchWebViewTap(cursorX, cursorY)
                                    true
                                }
                                else -> false
                            }
                        }
                )
            }

            // Visible Glowing Mouse Cursor Pointer
            if (cursorEnabled && cursorX >= 0f && cursorY >= 0f) {
                val pointerHalfPx = with(density) { 11.dp.toPx() }
                Box(
                    modifier = Modifier
                        .offset {
                            IntOffset(
                                (cursorX - pointerHalfPx).roundToInt(),
                                (cursorY - pointerHalfPx).roundToInt()
                            )
                        }
                        .size(22.dp)
                        .shadow(8.dp, CircleShape)
                        .background(
                            color = if (padHasFocus) Color.White else Color.White.copy(alpha = 0.72f),
                            shape = CircleShape
                        )
                        .border(2.5.dp, Color(0xFF6B4EFF), CircleShape)
                )
            }
        }
    }
}

@Composable
private fun TvOverlayPillButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    isActive: Boolean = false,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = when {
            focused -> AccentWhite
            isActive -> Color.White.copy(alpha = 0.16f)
            else -> Color.White.copy(alpha = 0.08f)
        },
        border = BorderStroke(
            if (focused) 2.dp else 1.dp,
            if (focused) AccentWhite else Color.White.copy(alpha = 0.18f)
        ),
        modifier = Modifier.onFocusChanged { focused = it.isFocused }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (focused) BackgroundBlack else AccentWhite,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (focused) BackgroundBlack else AccentWhite,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                )
            )
        }
    }
}
