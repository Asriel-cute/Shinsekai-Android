package com.dreemurr.shinsekai.ui.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Test

class AppNavigatorTest {

    private val sessions = SessionsRoute
    private val characters = CharactersRoute
    private val topLevel = setOf<NavKey>(sessions, characters)

    private fun navigator(): Pair<NavigationState, AppNavigator> {
        val state = NavigationState(
            startRoute = sessions,
            topLevelRoute = mutableStateOf(sessions),
            backStacks = topLevel.associateWith { NavBackStack<NavKey>(it) },
        )
        return state to AppNavigator(state)
    }

    @Test
    fun navigateTopLevelSwitchesTabWithoutTouchingStacks() {
        val (state, nav) = navigator()
        nav.navigate(characters)
        assertEquals(characters, state.topLevelRoute)
        assertEquals(listOf<NavKey>(sessions), state.backStacks[sessions]!!.toList())
        assertEquals(listOf<NavKey>(characters), state.backStacks[characters]!!.toList())
    }

    @Test
    fun navigateNonTopLevelPushesOntoCurrentTabAndDeduplicatesTop() {
        val (state, nav) = navigator()
        nav.navigate(ChatRoute("s1"))
        nav.navigate(SessionSetupRoute("s1"))
        nav.navigate(SessionSetupRoute("s1"))
        assertEquals(
            listOf<NavKey>(sessions, ChatRoute("s1"), SessionSetupRoute("s1")),
            state.backStacks[sessions]!!.toList(),
        )

        nav.navigate(characters)
        nav.navigate(CharacterDetailRoute("c1"))
        assertEquals(listOf<NavKey>(characters, CharacterDetailRoute("c1")), state.backStacks[characters]!!.toList())
        assertEquals(3, state.backStacks[sessions]!!.size)
    }

    @Test
    fun popAndNavigateReplacesTopEntryOrPushesAtRoot() {
        val (state, nav) = navigator()
        nav.navigate(SessionSetupRoute())
        nav.popAndNavigate(ChatRoute("new"))
        assertEquals(listOf<NavKey>(sessions, ChatRoute("new")), state.backStacks[sessions]!!.toList())

        nav.goBack()
        nav.popAndNavigate(ChatRoute("from-root"))
        assertEquals(listOf<NavKey>(sessions, ChatRoute("from-root")), state.backStacks[sessions]!!.toList())
    }

    @Test
    fun goBackPopsOrReturnsToStartTab() {
        val (state, nav) = navigator()
        nav.navigate(ChatRoute("s1"))
        nav.goBack()
        assertEquals(listOf<NavKey>(sessions), state.backStacks[sessions]!!.toList())
        assertEquals(sessions, state.topLevelRoute)

        nav.navigate(characters)
        nav.navigate(CharacterDetailRoute("c1"))
        nav.navigate(CharacterDetailRoute("c2"))
        nav.goBack()
        assertEquals(listOf<NavKey>(characters, CharacterDetailRoute("c1")), state.backStacks[characters]!!.toList())
        assertEquals(characters, state.topLevelRoute)

        nav.goBack()
        assertEquals(listOf<NavKey>(characters), state.backStacks[characters]!!.toList())
        assertEquals(characters, state.topLevelRoute)

        nav.goBack()
        assertEquals(sessions, state.topLevelRoute)
    }
}
