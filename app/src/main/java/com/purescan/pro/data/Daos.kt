package com.purescan.pro.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

@Dao
interface DocumentDao {
    @Insert
    suspend fun insert(d: DocumentEntity): Long

    @Query("SELECT * FROM documents WHERE id = :id")
    fun observe(id: Long): Flow<DocumentEntity?>

    @Query("SELECT * FROM documents WHERE id = :id")
    suspend fun get(id: Long): DocumentEntity?

    /** 动态条件（关键词 / 分类 / 排序）列表查询 */
    @RawQuery(observedEntities = [DocumentEntity::class, PageEntity::class, CloudSyncEntity::class])
    fun observeList(query: SupportSQLiteQuery): Flow<List<DocumentWithInfo>>

    @Query("SELECT d.*, (SELECT COUNT(*) FROM pages p WHERE p.documentId = d.id) AS pageCount, NULL AS coverPath, 0 AS coverRotation, NULL AS cloudVersion, 0 AS processingCount FROM documents d ORDER BY d.updatedAt DESC")
    suspend fun listAll(): List<DocumentWithInfo>

    @Query("SELECT MAX(updatedAt) FROM documents")
    fun observeLastUpdate(): Flow<Long?>

    @Query("UPDATE documents SET title = :title, updatedAt = :now WHERE id = :id")
    suspend fun rename(id: Long, title: String, now: Long)

    @Query("UPDATE documents SET category = :category, updatedAt = :now WHERE id = :id")
    suspend fun setCategory(id: Long, category: String, now: Long)

    @Query("UPDATE documents SET isPinned = :pinned WHERE id = :id")
    suspend fun setPinned(id: Long, pinned: Boolean)

    @Query("UPDATE documents SET ocrSummaryText = :text WHERE id = :id")
    suspend fun setOcrSummary(id: Long, text: String)

    @Query("UPDATE documents SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: Long, now: Long)

    @Query("DELETE FROM documents WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("UPDATE documents SET category = '' WHERE category = :name")
    suspend fun clearCategory(name: String)
}

@Dao
abstract class PageDao {
    @Insert
    abstract suspend fun insert(p: PageEntity): Long

    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY pageOrder ASC, id ASC")
    abstract fun observeByDoc(docId: Long): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY pageOrder ASC, id ASC")
    abstract suspend fun getByDoc(docId: Long): List<PageEntity>

    @Query("SELECT * FROM pages WHERE id = :id")
    abstract suspend fun get(id: Long): PageEntity?

    @Query("SELECT * FROM pages WHERE id = :id")
    abstract fun observe(id: Long): Flow<PageEntity?>

    @Query("SELECT * FROM pages WHERE id IN (:ids)")
    abstract suspend fun getMany(ids: List<Long>): List<PageEntity>

    @Query("SELECT COALESCE(MAX(pageOrder), -1) FROM pages WHERE documentId = :docId")
    abstract suspend fun maxOrder(docId: Long): Int

    @Query("SELECT COUNT(*) FROM pages WHERE documentId = :docId")
    abstract suspend fun count(docId: Long): Int

    @Query("UPDATE pages SET pageOrder = pageOrder + :delta WHERE documentId = :docId AND pageOrder >= :from")
    abstract suspend fun shiftOrders(docId: Long, from: Int, delta: Int)

    @Query("UPDATE pages SET pageOrder = :order WHERE id = :id")
    abstract suspend fun setOrder(id: Long, order: Int)

    /** 批量更新页序（拖拽排序 / 一键倒序） */
    @Transaction
    open suspend fun applyOrder(ids: List<Long>) {
        ids.forEachIndexed { i, id -> setOrder(id, i) }
    }

    @Query("UPDATE pages SET rotationDegrees = (((rotationDegrees + :delta) % 360) + 360) % 360 WHERE id IN (:ids)")
    abstract suspend fun rotate(ids: List<Long>, delta: Int)

    @Query("UPDATE pages SET filterType = :filter, isProcessing = 1 WHERE id IN (:ids)")
    abstract suspend fun setFilter(ids: List<Long>, filter: String)

    @Query("UPDATE pages SET scanSim = :on, isProcessing = 1 WHERE id IN (:ids)")
    abstract suspend fun setScanSim(ids: List<Long>, on: Boolean)

    @Query("UPDATE pages SET aiEnhance = :on, isProcessing = 1 WHERE id IN (:ids)")
    abstract suspend fun setAiEnhance(ids: List<Long>, on: Boolean)

    @Query("UPDATE pages SET imagePath = :path, isProcessing = 0 WHERE id = :id")
    abstract suspend fun setRendered(id: Long, path: String)

    @Query("UPDATE pages SET originalPath = :orig, aiEnhance = :ai, cropQuad = :quad, pendingInit = 0 WHERE id = :id")
    abstract suspend fun setInitDone(id: Long, orig: String, ai: Boolean, quad: String?)

    @Query("UPDATE pages SET rawPath = :raw, cropQuad = :quad, pendingInit = 1, isProcessing = 1 WHERE id = :id")
    abstract suspend fun setRecrop(id: Long, raw: String, quad: String?)

    /** 页面内容变了（分页、合页），文字要重新认 */
    @Query("UPDATE pages SET ocrText = NULL, ocrJson = NULL WHERE id = :id")
    abstract suspend fun clearOcr(id: Long)

    @Query("UPDATE pages SET originalPath = :orig, isProcessing = 1 WHERE id = :id")
    abstract suspend fun setOriginal(id: Long, orig: String)

    @Query("UPDATE pages SET ocrText = :text, ocrJson = :json WHERE id = :id")
    abstract suspend fun setOcr(id: Long, text: String, json: String)

    @Query("UPDATE pages SET ocrText = :text WHERE id = :id")
    abstract suspend fun setOcrText(id: Long, text: String)

    @Query("UPDATE pages SET isProcessing = 1 WHERE id IN (:ids)")
    abstract suspend fun markProcessing(ids: List<Long>)

    @Query("UPDATE pages SET isProcessing = 0 WHERE id = :id")
    abstract suspend fun clearProcessing(id: Long)

    @Query("SELECT * FROM pages WHERE splitOf = :id")
    abstract suspend fun splitChildren(id: Long): List<PageEntity>

    @Query(
        "UPDATE pages SET rawPath = :raw, originalPath = :raw, cropQuad = NULL, autoCrop = 1, rotationDegrees = 0, splitOf = NULL, " +
            "pendingInit = 1, isProcessing = 1, ocrText = NULL, ocrJson = NULL WHERE id = :id"
    )
    abstract suspend fun setRetaken(id: Long, raw: String)

    @Query("DELETE FROM pages WHERE id IN (:ids)")
    abstract suspend fun deleteMany(ids: List<Long>)

    @Query("SELECT * FROM pages WHERE isProcessing = 1 OR pendingInit = 1 ORDER BY id ASC")
    abstract suspend fun pending(): List<PageEntity>

    @Query("UPDATE pages SET documentId = :target, pageOrder = pageOrder + :offset WHERE documentId = :source")
    abstract suspend fun moveAll(source: Long, target: Long, offset: Int)

    @Query("SELECT imagePath FROM pages UNION SELECT originalPath FROM pages UNION SELECT rawPath FROM pages WHERE rawPath IS NOT NULL")
    abstract suspend fun allReferencedPaths(): List<String>
}

@Dao
interface CloudSyncDao {
    @Query("SELECT * FROM cloud_sync WHERE documentId = :docId AND provider = :provider")
    suspend fun get(docId: Long, provider: String): CloudSyncEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(e: CloudSyncEntity)

    @Query("DELETE FROM cloud_sync WHERE documentId = :docId")
    suspend fun deleteForDoc(docId: Long)

    @Query("DELETE FROM cloud_sync WHERE provider = :provider")
    suspend fun resetProvider(provider: String)

    @Query("SELECT * FROM cloud_sync WHERE provider = :provider")
    suspend fun listFor(provider: String): List<CloudSyncEntity>

    @Query("SELECT * FROM cloud_sync ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<CloudSyncEntity>>
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(c: CategoryEntity)

    @Query("SELECT COALESCE(MAX(sortOrder), 0) FROM categories")
    suspend fun maxOrder(): Int

    @Query("DELETE FROM categories WHERE name = :name AND isBuiltIn = 0")
    suspend fun delete(name: String)
}
