package com.dreemurr.shinsekai.session

import com.dreemurr.shinsekai.chat.CHOICE_MARKER_NAME
import com.dreemurr.shinsekai.chat.Dialog
import com.dreemurr.shinsekai.chat.DialogJsonParser
import com.dreemurr.shinsekai.chat.PresentationKind
import com.dreemurr.shinsekai.chat.Role
import com.dreemurr.shinsekai.chat.STAT_MARKER_NAME
import com.dreemurr.shinsekai.chat.TokenEstimator
import com.dreemurr.shinsekai.chat.presentationKind
import java.util.IdentityHashMap

// 条目级派生缓存：条目不可变且截断/压缩/换尾都复用旧实例，解析与 token 估算每条只做一次；UI 与 Default/IO 并发访问，统一加锁。
internal class SessionDerivations {

    // 单条完整条目进入请求时的文本与开销（不含图像 token）；空文本不进请求返回 null。
    class Prepared(val text: String, val tokens: Int)

    // 开关位只在更新会话设置时变化；非 assistant 条目与开关无关，固定用 NO_FLAGS。
    private class Derived {
        var dialogs: List<Dialog>? = null
        var preparedFlags: Int = UNSET
        var prepared: Prepared? = null
    }

    private val lock = Any()
    private val entries = IdentityHashMap<SessionEntry, Derived>()

    // assistant 条目的解析结果；回放、记录面板与列表预览共用。
    fun dialogs(entry: SessionEntry): List<Dialog> = synchronized(lock) {
        val derived = entries.getOrPut(entry) { Derived() }
        derived.dialogs ?: DialogJsonParser.parseAll(entry.content).also { derived.dialogs = it }
    }

    // 进入请求的文本与估算；未完成或空文本返回 null。
    fun prepared(entry: SessionEntry, statEnabled: Boolean, choiceEnabled: Boolean): Prepared? {
        if (!entry.complete) return null
        val flags = if (entry.role == Role.assistant) flagsOf(statEnabled, choiceEnabled) else NO_FLAGS
        synchronized(lock) {
            val derived = entries.getOrPut(entry) { Derived() }
            if (derived.preparedFlags != flags) {
                derived.prepared = buildPrepared(entry, derived, statEnabled, choiceEnabled)
                derived.preparedFlags = flags
            }
            return derived.prepared
        }
    }

    // 批量清理被移除条目实例的缓存，只加一次锁。
    fun evictAll(removed: Iterable<SessionEntry>) {
        synchronized(lock) { for (entry in removed) entries.remove(entry) }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun buildPrepared(
        entry: SessionEntry,
        derived: Derived,
        statEnabled: Boolean,
        choiceEnabled: Boolean,
    ): Prepared? {
        val text = when (entry.role) {
            Role.assistant -> stripPresentationDialogs(entry, derived, statEnabled, choiceEnabled)
            Role.user -> {
                if (entry.content.isEmpty()) return null
                entry.statusContext?.let { it + "\n\n" + entry.content } ?: entry.content
            }
            Role.system -> entry.content
        }
        return if (text.isEmpty()) null else Prepared(text, TokenEstimator.entryTokens(text))
    }

    // 与上游一致保留模型写的展示条目做格式强化（剥掉模型会逐渐不再输出）；只剥已关闭的 STAT/CHOICE，全剥返回空串、无可剥保持原文。
    private fun stripPresentationDialogs(
        entry: SessionEntry,
        derived: Derived,
        statEnabled: Boolean,
        choiceEnabled: Boolean,
    ): String {
        val content = entry.content
        // 原文预筛（剥离规则的严格超集，presentationKind 会 trim 名字）：未命中不解析，误命中只是多解析一条。
        val maybeStat = !statEnabled && content.contains(STAT_MARKER_NAME)
        val maybeChoice = !choiceEnabled && content.contains(CHOICE_MARKER_NAME)
        if (!maybeStat && !maybeChoice) return content
        val dialogs = derived.dialogs ?: DialogJsonParser.parseAll(content).also { derived.dialogs = it }
        val kept = dialogs.filterNot { dialog ->
            when (presentationKind(dialog.name)) {
                PresentationKind.Stat -> !statEnabled
                PresentationKind.Choice -> !choiceEnabled
                else -> false
            }
        }
        if (kept.size == dialogs.size) return content
        if (kept.isEmpty()) return ""
        return DialogJsonParser.encode(kept)
    }

    private companion object {
        // 有效开关位为 0..3，取 4 表示与开关无关。
        const val NO_FLAGS = 4
        const val UNSET = -1
        const val FLAG_STAT = 1
        const val FLAG_CHOICE = 2

        fun flagsOf(statEnabled: Boolean, choiceEnabled: Boolean): Int =
            (if (statEnabled) FLAG_STAT else 0) or (if (choiceEnabled) FLAG_CHOICE else 0)
    }
}
