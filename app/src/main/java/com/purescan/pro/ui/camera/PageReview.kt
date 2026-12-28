package com.purescan.pro.ui.camera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.VerticalSplit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.purescan.pro.data.PageEntity
import com.purescan.pro.ui.components.IconAction
import com.purescan.pro.ui.components.PageImage

/** 刚拍的那页处理好后的样子，盖在取景画面左下角；不挡快门，不理它也可以直接拍下一页 */
@Composable
fun FreshCard(page: PageEntity, number: Int, split: Boolean, onOpen: () -> Unit, onRetake: () -> Unit, modifier: Modifier = Modifier) {
    val busy = page.isProcessing || page.pendingInit
    Column(
        modifier
            .width(168.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(214.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFFEDEFEE))
                .clickable(onClick = onOpen),
            contentAlignment = Alignment.Center
        ) {
            if (busy) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator()
                    Text("正在拉平", color = Color.DarkGray, style = MaterialTheme.typography.bodyMedium)
                }
            } else {
                PageImage(page.imagePath, page.rotationDegrees, Modifier.fillMaxSize(), sizePx = 700, contentScale = ContentScale.Fit)
            }
        }
        Text(
            if (split) "第 $number、${number + 1} 页（已分成两页）" else "第 $number 页",
            color = Color.DarkGray, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 6.dp)
        )
        OutlinedButton(onClick = onRetake, modifier = Modifier.fillMaxWidth()) { Text("重拍", color = MaterialTheme.colorScheme.error) }
    }
}

/** 全屏查看已拍的页：左右滑动，不满意就重拍或删除 */
@Composable
fun PageReview(pages: List<PageEntity>, startId: Long, onRetake: (Long) -> Unit, onDelete: (Long) -> Unit, onSplit: (Long) -> Unit, onJoin: (Long) -> Unit, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val state = rememberPagerState(initialPage = pages.indexOfFirst { it.id == startId }.coerceAtLeast(0)) { pages.size }
    val cur = pages.getOrNull(state.currentPage)
    Column(
        Modifier
            .fillMaxSize()
            .background(Color(0xFF1B1D1C))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Default.Close, "关闭", tint = Color.White) }
            Text(
                "第 ${state.currentPage + 1} 页，共 ${pages.size} 页", color = Color.White,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f)
            )
        }
        HorizontalPager(state, Modifier.weight(1f).fillMaxWidth(), key = { pages.getOrNull(it)?.id ?: it.toLong() }) { i ->
            val p = pages.getOrNull(i) ?: return@HorizontalPager
            Box(Modifier.fillMaxSize().padding(14.dp), contentAlignment = Alignment.Center) {
                PageImage(p.imagePath, p.rotationDegrees, Modifier.fillMaxSize(), sizePx = 1800)
                if (p.isProcessing) CircularProgressIndicator()
            }
        }
        val white = Color.White
        val pair = cur != null && (cur.splitOf != null || pages.any { it.splitOf == cur.id })
        val free = cur != null && !cur.isProcessing
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            val m = Modifier.weight(1f)
            if (pair) IconAction(Icons.Default.CallMerge, "合回一页", m, white, white, free) { cur?.let { onJoin(it.id) } }
            else IconAction(Icons.Default.VerticalSplit, "分成两页", m, white, white, free) { cur?.let { onSplit(it.id) } }
            IconAction(Icons.Default.Delete, "删这页", m, white, white, cur != null) { cur?.let { onDelete(it.id) } }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = { cur?.let { onRetake(it.id) } }, enabled = cur != null,
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color(0xFF1B1D1C)),
                modifier = Modifier.weight(1f).height(54.dp)
            ) {
                Icon(Icons.Default.CameraAlt, null, Modifier.size(20.dp))
                Text("  重拍这页", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
            Button(onClick = onClose, modifier = Modifier.weight(1f).height(54.dp)) {
                Text("可以，继续拍", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}
