package com.purescan.pro.ui.detail

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FilterBAndW
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.IosShare
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tonality
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.purescan.pro.ui.components.MenuRow
import com.purescan.pro.ui.theme.AccentBlue
import com.purescan.pro.utils.FilterType

/** 换效果：点一下马上生效，不用再点“应用” */
@Composable
fun LookMenu(now: FilterType?, scanSim: Boolean, onPick: (FilterType) -> Unit, onScanSim: () -> Unit) {
    listOf(
        FilterType.RED_STAMP to Icons.Default.AutoAwesome, FilterType.BW to Icons.Default.FilterBAndW,
        FilterType.ENHANCE to Icons.Default.Palette, FilterType.GRAY to Icons.Default.Tonality, FilterType.ORIGINAL to Icons.Default.Image,
    ).forEach { (f, icon) -> MenuRow(icon, f.label, f.desc, checked = f == now) { onPick(f) } }
    MenuRow(Icons.Default.Print, "像扫描仪扫的", "墨迹深浅更自然，纸还是干净的白色，再点一次取消", checked = scanSim, onClick = onScanSim)
}

/** 转成别的格式 */
class ConvertActions(
    val word: () -> Unit, val excel: () -> Unit, val pdf: () -> Unit, val pdfNumbered: () -> Unit,
    val wordPicture: () -> Unit, val images: () -> Unit,
)

@Composable
fun ConvertMenu(a: ConvertActions) {
    MenuRow(Icons.Default.Description, "Word", "能改字，转好后核对一下数字和人名", AccentBlue, onClick = a.word)
    MenuRow(Icons.Default.TableChart, "Excel", "表格、清单、凭证", onClick = a.excel)
    MenuRow(Icons.Default.HighQuality, "高清 PDF", "打印用，文件大一些", MaterialTheme.colorScheme.error, onClick = a.pdf)
    MenuRow(Icons.Default.FormatListNumbered, "带页码的 PDF", "每页下面写“第几页 / 共几页”", MaterialTheme.colorScheme.error, onClick = a.pdfNumbered)
    MenuRow(Icons.Default.Image, "图片", "每页一张图", onClick = a.images)
    MenuRow(Icons.Default.Description, "Word（原样图片）", "和纸上一模一样，但不能改字", AccentBlue, onClick = a.wordPicture)
}

class MoreActions(
    val share: () -> Unit, val album: () -> Unit, val text: () -> Unit, val choose: () -> Unit, val reverse: () -> Unit,
    val rename: () -> Unit, val category: () -> Unit, val merge: () -> Unit, val delete: () -> Unit,
)

@Composable
fun MoreMenu(pageCount: Int, a: MoreActions) {
    MenuRow(Icons.Default.IosShare, "发到其他地方", "钉钉、QQ、邮件、打印", onClick = a.share)
    MenuRow(Icons.Default.PhotoLibrary, "存到手机相册", onClick = a.album)
    MenuRow(Icons.Default.TextFields, "提取文字", "把纸上的字复制出来", onClick = a.text)
    MenuRow(Icons.Default.Edit, "改名字", onClick = a.rename)
    MenuRow(Icons.Default.Label, "换分类", onClick = a.category)
    if (pageCount > 1) {
        MenuRow(Icons.Default.Checklist, "选几页一起处理", "删除或转方向", onClick = a.choose)
        MenuRow(Icons.Default.SwapVert, "页序倒过来", "从最后一页往前扫的用这个", onClick = a.reverse)
    }
    MenuRow(Icons.Default.CallMerge, "并入另一份文档", "把另一份接到这份后面", onClick = a.merge)
    MenuRow(Icons.Default.Delete, "删除整份文档", tint = MaterialTheme.colorScheme.error, onClick = a.delete)
}
