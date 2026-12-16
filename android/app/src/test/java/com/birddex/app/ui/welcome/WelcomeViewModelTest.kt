package com.birddex.app.ui.welcome

import com.birddex.app.data.auth.SessionState
import com.birddex.app.data.onboarding.WelcomeStore
import com.birddex.app.ui.auth.FakeAuthRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WelcomeViewModelTest {

    private class FakeWelcomeStore : WelcomeStore {
        /** Null until "read from disk". */
        val stored = MutableStateFlow<Boolean?>(false)
        var markSeenCalls = 0
        /** Set false to simulate an in-flight disk write that hasn't emitted back yet. */
        var updateStoredOnMarkSeen = true
        override val seen: Flow<Boolean> = stored.filterNotNull()
        override fun markSeen() {
            markSeenCalls++
            if (updateStoredOnMarkSeen) {
                stored.value = true
            }
        }
    }

    private val auth = FakeAuthRepository().apply { state.value = SessionState.SignedIn(user) }
    private val store = FakeWelcomeStore()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.open(): WelcomeViewModel = WelcomeViewModel(auth, store).also { vm ->
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.userName.collect {} }
    }

    @Test fun opensByItselfTheFirstTime() = runTest {
        val vm = open()

        assertTrue(vm.open.value)
        assertEquals("Jane Doe", vm.userName.value)
    }

    @Test fun notAgainOnceSeen() = runTest {
        store.stored.value = true

        assertFalse(open().open.value)
    }

    @Test fun waitsForTheFlagToBeRead() = runTest {
        store.stored.value = null
        val vm = open()
        assertFalse(vm.open.value)

        store.stored.value = false
        assertTrue(vm.open.value)
    }

    @Test fun waitsForTheServerToConfirmTheSession() = runTest {
        // Launch with a saved session: the tabs show before the server answers.
        auth.state.value = SessionState.Unknown
        val vm = open()
        assertFalse(vm.open.value)
        assertNull(vm.userName.value)

        auth.state.value = SessionState.SignedIn(auth.user)
        assertTrue(vm.open.value)
        assertEquals("Jane Doe", vm.userName.value)
    }

    @Test fun closingItRecordsItAndItStaysClosed() = runTest {
        val vm = open()

        vm.dismiss()

        assertFalse(vm.open.value)
        assertEquals(1, store.markSeenCalls)
        assertEquals(true, store.stored.value)
    }

    @Test fun howItWorksShowsItAgain() = runTest {
        store.stored.value = true
        val vm = open()

        vm.show()
        assertTrue(vm.open.value)

        vm.dismiss()
        assertFalse(vm.open.value)
    }

    @Test fun greetsByEmailWhenThereIsNoName() = runTest {
        auth.state.value = SessionState.SignedIn(auth.user.copy(name = " "))

        assertEquals("jane@example.com", open().userName.value)
    }

    @Test fun resetsOpenOnSignOut() = runTest {
        val vm = open()
        assertTrue(vm.open.value)

        auth.state.value = SessionState.SignedOut
        assertFalse(vm.open.value)
        assertNull(vm.userName.value)

        // Also closes if reopened manually via "How it works" and then signed out.
        auth.state.value = SessionState.SignedIn(auth.user)
        vm.show()
        assertTrue(vm.open.value)

        auth.state.value = SessionState.SignedOut
        assertFalse(vm.open.value)
    }

    @Test fun dismissBeforeSessionResolvesPreventsAutoOpen() = runTest {
        auth.state.value = SessionState.Unknown
        store.updateStoredOnMarkSeen = false
        val vm = open()
        assertFalse(vm.open.value)

        vm.dismiss()
        assertEquals(1, store.markSeenCalls)

        auth.state.value = SessionState.SignedIn(auth.user)
        assertFalse(vm.open.value)
    }
}
