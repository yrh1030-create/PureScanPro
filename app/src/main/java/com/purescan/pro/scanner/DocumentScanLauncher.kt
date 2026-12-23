package com.purescan.pro.scanner

import android.app.Activity
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.mlkit.vision.documentscanner.GmsDocumentScannerOptions
import com.google.mlkit.vision.documentscanner.GmsDocumentScanning
import com.google.mlkit.vision.documentscanner.GmsDocumentScanningResult
import com.purescan.pro.ScanEngine
import com.purescan.pro.appContainer
import com.purescan.pro.ui.components.findActivity
import com.purescan.pro.ui.components.toast

object ScannerEngineSelector {
    fun hasGms(context: Context): Boolean = try {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS
    } catch (t: Throwable) {
        false
    }

    fun useMlKit(context: Context): Boolean = when (context.appContainer.settings.engine.value) {
        ScanEngine.MLKIT -> hasGms(context)
        ScanEngine.AUTO, ScanEngine.BUILTIN -> false
    }
}

/**
 * 统一扫描入口：默认回调 [onFallback]，由调用方打开内置的全自动扫描页；
 * 只有用户在设置里选了谷歌扫描界面、且手机有 Google Play 服务时才用 ML Kit Document Scanner。
 *
 * 返回的函数参数 pageLimit：0 表示不限页数（厚资料连续扫描）。
 */
@Composable
fun rememberDocumentScanLauncher(
    onResult: (List<Uri>) -> Unit,
    onFallback: () -> Unit,
): (pageLimit: Int) -> Unit {
    val context = LocalContext.current
    val currentFallback by rememberUpdatedState(onFallback)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (res.resultCode == Activity.RESULT_OK) {
            val result = GmsDocumentScanningResult.fromActivityResultIntent(res.data)
            val uris = result?.pages?.map { it.imageUri }.orEmpty()
            if (uris.isNotEmpty()) onResult(uris)
        }
    }
    return remember(context) {
        { limit: Int ->
            val activity = context.findActivity()
            if (activity == null || !ScannerEngineSelector.useMlKit(context)) {
                currentFallback()
            } else {
                val builder = GmsDocumentScannerOptions.Builder()
                    .setGalleryImportAllowed(true)
                    .setResultFormats(GmsDocumentScannerOptions.RESULT_FORMAT_JPEG)
                    .setScannerMode(GmsDocumentScannerOptions.SCANNER_MODE_FULL)
                if (limit > 0) builder.setPageLimit(limit)
                GmsDocumentScanning.getClient(builder.build())
                    .getStartScanIntent(activity)
                    .addOnSuccessListener { sender ->
                        launcher.launch(IntentSenderRequest.Builder(sender).build())
                    }
                    .addOnFailureListener {
                        context.toast("ML Kit 扫描不可用，已切换到内置扫描引擎")
                        currentFallback()
                    }
            }
        }
    }
}
