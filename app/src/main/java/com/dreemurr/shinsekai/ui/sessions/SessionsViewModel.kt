package com.dreemurr.shinsekai.ui.sessions

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dreemurr.shinsekai.di.AppContainer
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SessionsViewModel(private val container: AppContainer) : ViewModel() {

    val sessions = container.sessionRepository.sessions

    // ready 区分启动加载与空列表。
    val loading = container.ready
        .map { !it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun delete(id: String) {
        viewModelScope.launch { container.sessionRepository.delete(id) }
    }

    fun rename(id: String, title: String) {
        viewModelScope.launch { container.sessionRepository.rename(id, title.trim()) }
    }
}
