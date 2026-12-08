package app.codingsachet.core

import kotlin.test.*

class NavigationTest {
    @Test fun backClosesOverlaysBeforeLeavingTheCurrentDestination() {
        val state = NavigationState(destination = "changes", settings = "provider", drawer = true)
        assertEquals(state.copy(drawer = false), navigateBack(state))
        assertEquals(state.copy(drawer = false, settings = "settings"), navigateBack(state.copy(drawer = false)))
        assertEquals(state.copy(drawer = false, settings = null), navigateBack(state.copy(drawer = false, settings = "settings")))
        assertEquals(NavigationState(), navigateBack(NavigationState(destination = "changes")))
        assertNull(navigateBack(NavigationState()))
    }
    @Test fun delayedCatalogueCannotReplaceARequestForNewCredentials() {
        val first = CatalogueState().begin()
        val second = first.begin()
        assertEquals(second, second.complete(first.generation, listOf("old"), null))
        val loaded = second.complete(second.generation, listOf("b", "a", "a"), null)
        assertEquals(listOf("a", "b"), loaded.models)
        assertFalse(loaded.loading)
        assertTrue(loaded.begin().models.isEmpty())
    }
}
