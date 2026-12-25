package com.dreemurr.shinsekai

import android.app.Application
import com.dreemurr.shinsekai.core.ZipPackageExtractor
import com.dreemurr.shinsekai.di.AppContainer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

class MainApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // 各仓库并行加载，全部完成后置 ready；同时清扫进程被杀残留的导入暂存目录。
        container.applicationScope.launch {
            coroutineScope {
                launch { ZipPackageExtractor.importStagingDir(cacheDir).deleteRecursively() }
                launch { runCatching { container.characterRepository.load() }.onFailure { it.printStackTrace() } }
                launch { runCatching { container.backgroundRepository.load() }.onFailure { it.printStackTrace() } }
                launch { runCatching { container.sessionRepository.load() }.onFailure { it.printStackTrace() } }
                launch { runCatching { container.voiceCardRepository.load() }.onFailure { it.printStackTrace() } }
                launch { runCatching { container.voiceBindings.load() }.onFailure { it.printStackTrace() } }
            }
            container.markReady()
        }
    }
}
