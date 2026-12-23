package com.purescan.pro.data

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/** 文档 */
@Entity(tableName = "documents")
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    /** 分类标签，如“会议纪要”“合同”；空字符串表示未分类 */
    val category: String = "",
    /** 置顶 */
    val isPinned: Boolean = false,
    /** 全部页面 OCR 文本汇总（用于首页全文搜索） */
    val ocrSummaryText: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** 页面 */
@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("documentId")]
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    /** 最终显示 / 导出的图像（= 原图 + AI 增强 + 滤镜 + 仿真扫描） */
    val imagePath: String,
    /** 裁剪后的“底图”（去手写会替换它）；长按对比原图显示的就是它 */
    val originalPath: String,
    /** 未裁剪的原始拍摄图（用于重新裁剪），可为空 */
    val rawPath: String? = null,
    /** 页码排序权重（拖拽重排 / 一键倒序只改这个字段） */
    val pageOrder: Int,
    /** 0/90/180/270，非破坏性旋转记录：显示与导出时实时生效 */
    val rotationDegrees: Int = 0,
    /** 滤镜，见 FilterType */
    val filterType: String = "ORIGINAL",
    /** 是否应用 AI 增强 */
    val aiEnhance: Boolean = false,
    /** 是否施加仿真扫描件效果 */
    val scanSim: Boolean = false,
    /** 首次处理时是否自动检测四角裁剪 */
    val autoCrop: Boolean = false,
    /** 手动确定的裁剪四边形（归一化坐标） */
    val cropQuad: String? = null,
    /** 待首次处理（裁剪 + 画质检测），用于断点续扫 */
    val pendingInit: Boolean = false,
    /** 后台渲染中 */
    val isProcessing: Boolean = false,
    val ocrText: String? = null,
    /** OCR 文字块坐标（JSON），用于表格行列还原 */
    val ocrJson: String? = null,
    /** 同一张照片分出来的第二页，指向第一页的 id；重拍时两页一起换 */
    val splitOf: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 分类标签 */
@Entity(tableName = "categories")
data class CategoryEntity(
    @PrimaryKey val name: String,
    val isBuiltIn: Boolean = false,
    val sortOrder: Int = 0,
)

/** 首页列表行：文档 + 页数 + 封面 + 云同步版本 */
data class DocumentWithInfo(
    @Embedded val doc: DocumentEntity,
    val pageCount: Int,
    val coverPath: String?,
    val coverRotation: Int?,
    /** 各云端中最旧的已同步版本（= 上传时文档的 updatedAt）；null 表示从未同步 */
    val cloudVersion: Long? = null,
    /** 还在后台处理的页数 */
    val processingCount: Int = 0,
) {
    val cloudSynced: Boolean get() = cloudVersion != null && cloudVersion >= doc.updatedAt
}

/** 每个文档在每个云端的同步状态 */
@Entity(tableName = "cloud_sync", primaryKeys = ["documentId", "provider"])
data class CloudSyncEntity(
    val documentId: Long,
    /** quark / webdav */
    val provider: String,
    /** 已上传版本（上传时文档的 updatedAt） */
    val syncedVersion: Long,
    /** 远端引用：夸克为文件 fid，WebDAV 为远端路径 */
    val remoteRef: String?,
    /** 远端文件路径（用于判断改名 / 改分类后需要删除旧文件） */
    val remoteName: String?,
    val lastError: String?,
    val updatedAt: Long,
)

enum class SortMode(val label: String) {
    UPDATED("最近修改时间"),
    CREATED("创建时间"),
    NAME("名称 A-Z"),
    PAGES("页数多少"),
}
