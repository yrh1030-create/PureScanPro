package com.purescan.pro.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.purescan.pro.ui.camera.CameraScanScreen
import com.purescan.pro.ui.cloud.CloudSyncScreen
import com.purescan.pro.ui.cloud.QuarkLoginScreen
import com.purescan.pro.ui.crop.RecropScreen
import com.purescan.pro.ui.detail.DocumentDetailScreen
import com.purescan.pro.ui.handwriting.HandwritingRemovalScreen
import com.purescan.pro.ui.done.DoneScreen
import com.purescan.pro.ui.home.MainScreen
import com.purescan.pro.ui.merge.MergeLayoutScreen
import com.purescan.pro.ui.ocr.OcrScreen
import com.purescan.pro.ui.settings.SettingsScreen

object Routes {
    const val HOME = "home"
    const val DETAIL = "detail/{docId}"
    const val CAMERA = "camera?docId={docId}&insertAt={insertAt}&single={single}&frame={frame}&retake={retake}"
    const val CROP = "crop/{pageId}"
    const val HANDWRITING = "handwriting/{pageId}"
    const val MERGE = "merge/{mode}"
    const val OCR = "ocr/{docId}"
    const val SETTINGS = "settings"
    const val CLOUD = "cloud"
    const val QUARK_LOGIN = "quark_login"
    const val DONE = "done/{docId}"

    /** 内置相机单张拍摄的返回值 key（写入上一页的 SavedStateHandle） */
    const val CAMERA_RESULT = "camera_result"

    fun detail(id: Long) = "detail/$id"
    fun camera(docId: Long = -1L, insertAt: Int = -1, single: Boolean = false, frame: Float = 0f, retake: Long = -1L) =
        "camera?docId=$docId&insertAt=$insertAt&single=$single&frame=$frame&retake=$retake"

    fun done(docId: Long) = "done/$docId"
    fun crop(pageId: Long) = "crop/$pageId"
    fun handwriting(pageId: Long) = "handwriting/$pageId"
    fun merge(mode: String) = "merge/$mode"
    fun ocr(docId: Long) = "ocr/$docId"
}

@Composable
fun AppNavHost(nav: NavHostController = rememberNavController()) {
    NavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) { MainScreen(nav) }
        composable(
            Routes.DONE,
            arguments = listOf(navArgument("docId") { type = NavType.LongType })
        ) { DoneScreen(nav) }
        composable(
            Routes.DETAIL,
            arguments = listOf(navArgument("docId") { type = NavType.LongType })
        ) { DocumentDetailScreen(nav) }
        composable(
            Routes.CAMERA,
            arguments = listOf(
                navArgument("docId") { type = NavType.LongType; defaultValue = -1L },
                navArgument("insertAt") { type = NavType.IntType; defaultValue = -1 },
                navArgument("single") { type = NavType.BoolType; defaultValue = false },
                navArgument("frame") { type = NavType.FloatType; defaultValue = 0f },
                navArgument("retake") { type = NavType.LongType; defaultValue = -1L },
            )
        ) { CameraScanScreen(nav) }
        composable(
            Routes.CROP,
            arguments = listOf(navArgument("pageId") { type = NavType.LongType })
        ) { RecropScreen(nav) }
        composable(
            Routes.HANDWRITING,
            arguments = listOf(navArgument("pageId") { type = NavType.LongType })
        ) { HandwritingRemovalScreen(nav) }
        composable(
            Routes.MERGE,
            arguments = listOf(navArgument("mode") { type = NavType.StringType })
        ) { MergeLayoutScreen(nav) }
        composable(
            Routes.OCR,
            arguments = listOf(navArgument("docId") { type = NavType.LongType })
        ) { OcrScreen(nav) }
        composable(Routes.SETTINGS) { SettingsScreen(nav) }
        composable(Routes.CLOUD) { CloudSyncScreen(nav) }
        composable(Routes.QUARK_LOGIN) { QuarkLoginScreen(nav) }
    }
}
