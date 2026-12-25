package com.dreemurr.shinsekai.ui.characters

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dreemurr.shinsekai.R
import com.dreemurr.shinsekai.background.BackgroundImportOutcome
import com.dreemurr.shinsekai.character.Conflict
import com.dreemurr.shinsekai.character.ConflictDecision
import com.dreemurr.shinsekai.character.ImportOutcome
import com.dreemurr.shinsekai.core.ImportError
import com.dreemurr.shinsekai.core.ZipPackageException
import com.dreemurr.shinsekai.core.ZipPackageExtractor
import com.dreemurr.shinsekai.core.normalizeEntryPath
import com.dreemurr.shinsekai.core.queryDisplayName
import com.dreemurr.shinsekai.di.AppContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID
import java.util.zip.ZipFile

// 单一「导入」入口同时接收 .char 与 .bg：先按包内容嗅探类型再分发。
class CharactersViewModel(private val container: AppContainer) : ViewModel() {

    val characters = container.characterRepository.characters
    val backgrounds = container.backgroundRepository.backgrounds

    val importing = MutableStateFlow(false)
    private val _importUi = MutableStateFlow<ImportUi?>(null)
    val importUi = _importUi.asStateFlow()

    sealed interface ImportUi {
        data class Success(val messageRes: Int, val count: Int, val warnings: List<String>) : ImportUi
        data class NeedsDecision(
            val token: String,
            val conflicts: List<Conflict>,
            val isBackground: Boolean,
        ) : ImportUi

        data class Failure(val messageRes: Int) : ImportUi
    }

    // 待决议 token -> 是否背景包，resolve 时找回分发目标。
    private val backgroundTokens = mutableSetOf<String>()

    // 导入暂存目录（固定路径，启动时清扫进程残留）；每次导入用 UUID 文件名，结束在 finally 删除。
    private val stagingDir = ZipPackageExtractor.importStagingDir(container.appContext.cacheDir)

    fun import(uri: Uri) {
        val resolver = container.appContext.contentResolver
        launchImport {
            val name = queryDisplayName(resolver, uri)
            val open = {
                resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
            }
            withContext(Dispatchers.IO) {
                // 来源流只打开一次：暂存后嗅探与解压都走本地文件随机访问。
                val staged = File(stagingDir, "${UUID.randomUUID()}.zip")
                try {
                    ZipPackageExtractor.stage(open, staged)
                    val isBackground = sniffBackground(staged, name)
                    if (isBackground) {
                        container.backgroundRepository.import(staged, name)
                    } else {
                        container.characterRepository.import(staged, name)
                    }
                } catch (e: ZipPackageException) {
                    // 暂存失败尚未判明类型：.bg 扩展名按背景包文案报错，其余沿用角色包文案。
                    if (name?.endsWith(".bg", ignoreCase = true) == true) {
                        BackgroundImportOutcome.Failed(e.error)
                    } else {
                        ImportOutcome.Failed(e.error)
                    }
                } finally {
                    staged.delete()
                }
            }
        }
    }
    fun resolve(token: String, decision: ConflictDecision) =
        launchImport {
            if (token in backgroundTokens) {
                container.backgroundRepository.resolve(token, decision)
            } else {
                container.characterRepository.resolve(token, decision)
            }
        }

    // finally 保证导入进度复位。
    private fun launchImport(block: suspend () -> Any) {
        viewModelScope.launch {
            importing.value = true
            _importUi.value = null
            try {
                _importUi.value = toUi(block())
            } finally {
                importing.value = false
            }
        }
    }

    fun cancelImport(token: String) {
        viewModelScope.launch {
            if (backgroundTokens.remove(token)) {
                container.backgroundRepository.cancel(token)
            } else {
                container.characterRepository.cancel(token)
            }
            _importUi.value = null
        }
    }

    fun consumeImportUi() {
        _importUi.value = null
    }

    fun delete(id: String) {
        viewModelScope.launch { container.characterRepository.delete(id) }
    }

    fun deleteBackground(id: String) {
        viewModelScope.launch { container.backgroundRepository.delete(id) }
    }

    // 背景包首图缩略（无场景时返回 null）。
    fun backgroundCover(id: String): File? =
        container.backgroundRepository.sceneImage(id, 0)

    private fun toUi(outcome: Any): ImportUi = when (outcome) {
        is ImportOutcome.Imported -> ImportUi.Success(R.string.import_success_format, outcome.characters.size, outcome.warnings)
        is ImportOutcome.NeedsDecision -> ImportUi.NeedsDecision(outcome.token, outcome.conflicts, isBackground = false)

        is ImportOutcome.Failed -> ImportUi.Failure(mapError(outcome.error, isBackground = false))

        is BackgroundImportOutcome.Imported ->
            ImportUi.Success(R.string.bg_import_success_format, outcome.backgrounds.size, outcome.warnings)

        is BackgroundImportOutcome.NeedsDecision -> {
            backgroundTokens += outcome.token
            ImportUi.NeedsDecision(outcome.token, outcome.conflicts, isBackground = true)
        }

        is BackgroundImportOutcome.Failed -> ImportUi.Failure(mapError(outcome.error, isBackground = true))

        else -> throw IllegalArgumentException("未知导入结果: $outcome")
    }

    companion object {
        private fun mapError(error: ImportError, isBackground: Boolean): Int = when (error) {
            ImportError.NotAZip ->
                if (isBackground) R.string.err_bg_not_a_zip else R.string.err_not_a_zip
            ImportError.MissingYaml ->
                if (isBackground) R.string.err_bg_missing_yaml else R.string.err_missing_yaml
            ImportError.MalformedYaml ->
                if (isBackground) R.string.err_bg_malformed_yaml else R.string.err_malformed_yaml
            ImportError.EmptyPackage ->
                if (isBackground) R.string.err_bg_empty_package else R.string.err_empty_package
            ImportError.BrokenArchive ->
                if (isBackground) R.string.err_bg_broken_archive else R.string.err_broken_archive
            ImportError.SessionNotFound -> R.string.err_session_not_found
            ImportError.Io -> R.string.err_io
        }

        // 扩展名优先；无法判断时只扫 ZipFile 中央目录条目名，根目录 yaml 决定类型，不解压任何数据。
        private fun sniffBackground(staged: File, name: String?): Boolean {
            if (name != null && name.endsWith(".char", ignoreCase = true)) return false
            if (name != null && name.endsWith(".bg", ignoreCase = true)) return true
            return try {
                ZipFile(staged).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val path = normalizeEntryPath(entries.nextElement().name) ?: continue
                        when {
                            path.equals("background.yaml", ignoreCase = true) -> return true
                            path.equals("character.yaml", ignoreCase = true) -> return false
                        }
                    }
                }
                false // 无根 yaml 时走角色导入，由其报出具体错误。
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }
}
