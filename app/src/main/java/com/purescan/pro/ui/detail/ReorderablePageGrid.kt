package com.purescan.pro.ui.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Rotate90DegreesCcw
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.components.PageImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 缩略图网格：长按拖拽任意页面调整页码顺序（自定义实现，无第三方依赖），
 * 每页右下角快捷“旋转 90°”按钮，左下角实时页码角标；多选模式下点选勾选。
 */
@Composable
fun ReorderablePageGrid(
    pages: List<PageEntity>,
    selectMode: Boolean,
    selected: Set<Long>,
    onClick: (PageEntity, Int) -> Unit,
    onRotate: (PageEntity) -> Unit,
    onReorder: (List<Long>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var items by remember { mutableStateOf(pages) }
    var draggingKey by remember { mutableStateOf<Long?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var suppressClick by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val currentOnReorder by rememberUpdatedState(onReorder)
    val currentPages by rememberUpdatedState(pages)
    val edge = with(LocalDensity.current) { 64.dp.toPx() }

    LaunchedEffect(pages) {
        if (draggingKey == null) items = pages
    }

    fun checkSwap() {
        val key = draggingKey ?: return
        val info = gridState.layoutInfo.visibleItemsInfo
        val cur = info.firstOrNull { it.key == key } ?: return
        val cx = cur.offset.x + cur.size.width / 2f + dragOffset.x
        val cy = cur.offset.y + cur.size.height / 2f + dragOffset.y
        val target = info.firstOrNull {
            it.key != key &&
                cx >= it.offset.x && cx <= it.offset.x + it.size.width &&
                cy >= it.offset.y && cy <= it.offset.y + it.size.height
        } ?: return
        val from = items.indexOfFirst { it.id == key }
        val to = items.indexOfFirst { it.id == target.key }
        if (from < 0 || to < 0 || from == to) return
        val firstIndex = gridState.firstVisibleItemIndex
        val firstOffset = gridState.firstVisibleItemScrollOffset
        items = items.toMutableList().apply { add(to, removeAt(from)) }
        // 被拖动卡片将布局到 target 的位置，补偿偏移以保持在手指下
        dragOffset += Offset(
            (cur.offset.x - target.offset.x).toFloat(),
            (cur.offset.y - target.offset.y).toFloat()
        )
        if (from == firstIndex || to == firstIndex) {
            scope.launch { gridState.scrollToItem(firstIndex, firstOffset) }
        }
    }

    // 拖到边缘时自动滚动
    LaunchedEffect(draggingKey) {
        while (draggingKey != null) {
            val key = draggingKey
            val layout = gridState.layoutInfo
            val cur = layout.visibleItemsInfo.firstOrNull { it.key == key }
            if (cur != null) {
                val top = cur.offset.y + dragOffset.y
                val bottom = top + cur.size.height
                val delta = when {
                    bottom > layout.viewportEndOffset - edge * 0.3f -> 18f
                    top < layout.viewportStartOffset + edge * 0.3f -> -18f
                    else -> 0f
                }
                if (delta != 0f) {
                    val consumed = gridState.scrollBy(delta)
                    if (consumed != 0f) {
                        dragOffset += Offset(0f, consumed)
                        checkSwap()
                    }
                }
            }
            delay(16)
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(108.dp),
        state = gridState,
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        itemsIndexed(items, key = { _, p -> p.id }) { index, page ->
            val dragging = page.id == draggingKey
            val isSelected = page.id in selected
            Box(
                Modifier
                    .then(if (dragging) Modifier.zIndex(1f) else Modifier.animateItem())
                    .pointerInput(page.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                suppressClick = true
                                draggingKey = page.id
                                dragOffset = Offset.Zero
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffset += amount
                                checkSwap()
                            },
                            onDragEnd = {
                                val ids = items.map { it.id }
                                val changed = ids != currentPages.map { it.id }
                                draggingKey = null
                                dragOffset = Offset.Zero
                                if (changed) currentOnReorder(ids)
                                scope.launch { delay(120); suppressClick = false }
                            },
                            onDragCancel = {
                                draggingKey = null
                                dragOffset = Offset.Zero
                                items = currentPages
                                scope.launch { delay(120); suppressClick = false }
                            },
                        )
                    }
                    .graphicsLayer {
                        if (dragging) {
                            translationX = dragOffset.x
                            translationY = dragOffset.y
                            scaleX = 1.07f
                            scaleY = 1.07f
                            shadowElevation = 18f
                        }
                    }
            ) {
                PageCard(
                    page = page,
                    number = index + 1,
                    selectMode = selectMode,
                    isSelected = isSelected,
                    highlight = dragging,
                    onClick = { if (!suppressClick) onClick(page, index) },
                    onRotate = { onRotate(page) },
                )
            }
        }
    }
}

@Composable
private fun PageCard(
    page: PageEntity,
    number: Int,
    selectMode: Boolean,
    isSelected: Boolean,
    highlight: Boolean,
    onClick: () -> Unit,
    onRotate: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(0.72f)
            .clip(shape)
            .background(Color(0xFFE9EDF3))
            .border(
                width = if (isSelected || highlight) 2.5.dp else 0.5.dp,
                color = if (isSelected || highlight) MaterialTheme.colorScheme.primary else Color(0x22000000),
                shape = shape
            )
            .clickable(onClick = onClick)
    ) {
        PageImage(page.imagePath, page.rotationDegrees, Modifier.fillMaxSize().padding(3.dp), sizePx = 360)
        if (page.isProcessing) {
            CircularProgressIndicator(
                Modifier
                    .align(Alignment.Center)
                    .size(26.dp), strokeWidth = 2.5.dp
            )
        }
        // 页码角标
        Surface(
            color = MaterialTheme.colorScheme.primary,
            shape = RoundedCornerShape(topEnd = 8.dp),
            modifier = Modifier.align(Alignment.BottomStart)
        ) {
            Text(
                "$number", color = Color.White, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
            )
        }
        if (selectMode) {
            Icon(
                if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                null,
                tint = if (isSelected) MaterialTheme.colorScheme.primary else Color.Gray,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .background(Color.White, CircleShape)
            )
        } else {
            // 快捷旋转 90°
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable(onClick = onRotate),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Default.Rotate90DegreesCcw, "旋转 90°", tint = Color.White, modifier = Modifier.size(18.dp).graphicsLayer(scaleX = -1f))
            }
        }
    }
}
