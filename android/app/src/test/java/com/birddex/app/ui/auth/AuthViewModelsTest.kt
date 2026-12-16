package com.birddex.app.ui.auth

import androidx.lifecycle.SavedStateHandle
import com.birddex.app.R
import com.birddex.app.data.auth.AuthError
import com.birddex.app.data.auth.AuthResult
import com.birddex.app.data.auth.AuthUser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthViewModelsTest {

    private val repo = FakeAuthRepository()

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())
    @After fun tearDown() = Dispatchers.resetMain()

    // --- Login ---

    private fun login(email: String? = null) =
        LoginViewModel(repo, SavedStateHandle(if (email != null) mapOf("email" to email) else emptyMap()))

    @Test fun loginInvalidInputNeverReachesServer() {
        val vm = login()
        vm.onEmailChange("not-an-email")
        vm.submit()

        assertEquals(R.string.error_email_invalid, vm.state.value.emailError)
        assertEquals(R.string.error_password_required, vm.state.value.passwordError)
        assertTrue(repo.signInCalls.isEmpty())
    }

    @Test fun loginSuccessClearsPassword() {
        val vm = login()
        vm.onEmailChange("jane@example.com")
        vm.onPasswordChange("secret123")
        vm.submit()

        assertEquals(listOf("jane@example.com" to "secret123"), repo.signInCalls)
        assertEquals(LoginOutcome.SignedIn, vm.state.value.outcome)
        assertEquals("", vm.state.value.password)
        assertTrue(!vm.state.value.loading)
    }

    @Test fun loginUnverifiedEmailGoesToCheckInbox() {
        repo.signInResult = AuthResult.Failure(AuthError.EmailNotVerified)
        val vm = login()
        vm.onEmailChange("  jane@example.com ")
        vm.onPasswordChange("secret123")
        vm.submit()

        assertEquals(LoginOutcome.NeedsVerification("jane@example.com"), vm.state.value.outcome)
        assertNull(vm.state.value.error)
    }

    @Test fun loginWrongPasswordShowsError() {
        repo.signInResult = AuthResult.Failure(AuthError.InvalidCredentials)
        val vm = login()
        vm.onEmailChange("jane@example.com")
        vm.onPasswordChange("wrong")
        vm.submit()

        assertEquals(AuthError.InvalidCredentials, vm.state.value.error)
        assertNull(vm.state.value.outcome)

        vm.onPasswordChange("wrong2") // editing clears the banner
        assertNull(vm.state.value.error)
    }

    @Test fun loginEmailPrefilledFromRoute() {
        assertEquals("jane@example.com", login(email = "jane@example.com").state.value.email)
    }

    @Test fun loginPersistsEmailInSavedStateHandleWithoutPassword() {
        val handle = SavedStateHandle()
        val first = LoginViewModel(repo, handle)
        first.onEmailChange("jane@example.com")
        first.onPasswordChange("secret123")

        val restored = LoginViewModel(repo, handle)
        assertEquals("jane@example.com", restored.state.value.email)
        assertEquals("", restored.state.value.password)
    }

    // --- Register ---

    private fun register(handle: SavedStateHandle = SavedStateHandle()) =
        RegisterViewModel(repo, handle)

    private fun filledRegister() = register().apply {
        onNameChange("Jane Doe")
        onEmailChange("jane@example.com ")
        onPasswordChange("secret123")
        onConfirmPasswordChange("secret123")
    }

    @Test fun registerChecksEveryFieldBeforeCallingServer() {
        val vm = register()
        vm.onPasswordChange("short")
        vm.onConfirmPasswordChange("different")
        vm.submit()

        with(vm.state.value) {
            assertEquals(R.string.error_name_required, nameError)
            assertEquals(R.string.error_email_required, emailError)
            assertEquals(R.string.error_password_too_short, passwordError)
            assertEquals(R.string.error_passwords_dont_match, confirmPasswordError)
        }
        assertTrue(repo.signUpCalls.isEmpty())
    }

    @Test fun registerSuccessGoesToCheckInboxAndClearsPasswords() {
        val vm = filledRegister()
        vm.submit()

        assertEquals(1, repo.signUpCalls.size)
        with(vm.state.value) {
            assertEquals("jane@example.com", registeredEmail)
            assertEquals("", password)
            assertEquals("", confirmPassword)
        }
    }

    @Test fun registerExistingEmailShowsError() {
        repo.signUpResult = AuthResult.Failure(AuthError.EmailAlreadyInUse)
        val vm = filledRegister()
        vm.submit()

        assertEquals(AuthError.EmailAlreadyInUse, vm.state.value.error)
        assertNull(vm.state.value.registeredEmail)
    }

    @Test fun registerPersistsNameAndEmailWithoutPasswords() {
        val handle = SavedStateHandle()
        val first = register(handle)
        first.onNameChange("Jane Doe")
        first.onEmailChange("jane@example.com")
        first.onPasswordChange("secret123")
        first.onConfirmPasswordChange("secret123")

        val restored = register(handle)
        with(restored.state.value) {
            assertEquals("Jane Doe", name)
            assertEquals("jane@example.com", email)
            assertEquals("", password)
            assertEquals("", confirmPassword)
        }
    }

    // --- Google ---

    @Test fun googleTokenSignsIn() {
        val vm = GoogleSignInViewModel(repo)
        assertTrue(vm.onStarted())
        assertTrue(vm.state.value.loading)

        vm.onIdTokenResult(GoogleIdTokenResult.Token("id.token"))

        assertEquals(listOf("id.token"), repo.googleCalls)
        assertTrue(vm.state.value.signedIn)
        assertFalse(vm.state.value.loading)
    }

    @Test fun googleSheetClosedIsNotAnError() {
        val vm = GoogleSignInViewModel(repo)
        vm.onStarted()
        vm.onIdTokenResult(GoogleIdTokenResult.Cancelled)

        assertEquals(GoogleSignInUiState(), vm.state.value)
        assertTrue(repo.googleCalls.isEmpty())
    }

    @Test fun googleNoAccountOnDevice() {
        val vm = GoogleSignInViewModel(repo)
        vm.onStarted()
        vm.onIdTokenResult(GoogleIdTokenResult.NoGoogleAccount)
        assertEquals(GoogleSignInError.NoGoogleAccount, vm.state.value.error)
    }

    @Test fun googleDeviceFailureShowsErrorAndClearsLoading() {
        val vm = GoogleSignInViewModel(repo)
        vm.onStarted()
        vm.onIdTokenResult(GoogleIdTokenResult.Failed("Play services error"))

        assertEquals(GoogleSignInError.DeviceFailure, vm.state.value.error)
        assertFalse(vm.state.value.loading)
        assertTrue(repo.googleCalls.isEmpty())
    }

    @Test fun googleOnCancelledResetsLoading() {
        val vm = GoogleSignInViewModel(repo)
        assertTrue(vm.onStarted())
        assertTrue(vm.state.value.loading)

        vm.onCancelled()

        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.error)
        assertTrue(vm.onStarted())
    }

    @Test fun googleGuardsAgainstDuplicateLaunchesWhileInFlight() {
        val pending = CompletableDeferred<AuthResult<AuthUser>>()
        repo.onSignInWithGoogle = { pending.await() }
        val vm = GoogleSignInViewModel(repo)

        assertTrue(vm.onStarted())
        assertFalse(vm.onStarted())

        vm.onIdTokenResult(GoogleIdTokenResult.Token("first.token"))
        vm.onIdTokenResult(GoogleIdTokenResult.Token("second.token"))
        // Rotation while the server sign-in is in flight must not prematurely clear loading.
        vm.onCancelled()

        assertEquals(listOf("first.token"), repo.googleCalls)
        assertTrue(vm.state.value.loading)

        pending.complete(AuthResult.Success(repo.user))
        assertTrue(vm.state.value.signedIn)
        assertFalse(vm.state.value.loading)
    }

    @Test fun googleTokenRejectedByServer() {
        repo.googleResult = AuthResult.Failure(AuthError.Unexpected(401, "Invalid token"))
        val vm = GoogleSignInViewModel(repo)
        vm.onStarted()
        vm.onIdTokenResult(GoogleIdTokenResult.Token("bad"))

        assertEquals(GoogleSignInError.Server(AuthError.Unexpected(401, "Invalid token")), vm.state.value.error)
        assertTrue(!vm.state.value.signedIn)
    }

    // --- Forgot password ---

    private fun forgot(email: String? = null) =
        ForgotPasswordViewModel(repo, SavedStateHandle(if (email != null) mapOf("email" to email) else emptyMap()))

    @Test fun forgotPasswordInvalidEmailNeverReachesServer() {
        val vm = forgot()
        vm.onEmailChange("jane")
        vm.submit()

        assertEquals(R.string.error_email_invalid, vm.state.value.emailError)
        assertTrue(repo.resetCalls.isEmpty())
    }

    @Test fun forgotPasswordSentShowsCheckInbox() {
        val vm = forgot(email = "jane@example.com ")
        vm.submit()

        assertEquals(listOf("jane@example.com "), repo.resetCalls)
        assertEquals("jane@example.com", vm.state.value.sentTo)
    }

    @Test fun forgotPasswordServerError() {
        repo.resetResult = AuthResult.Failure(AuthError.PasswordResetUnavailable)
        val vm = forgot(email = "jane@example.com")
        vm.submit()

        assertEquals(AuthError.PasswordResetUnavailable, vm.state.value.error)
        assertNull(vm.state.value.sentTo)
    }

    @Test fun forgotPasswordPersistsEmailAndSentToInSavedStateHandle() {
        val handle = SavedStateHandle()
        val first = ForgotPasswordViewModel(repo, handle)
        first.onEmailChange("jane@example.com ")

        val restoredBeforeSubmit = ForgotPasswordViewModel(repo, handle)
        assertEquals("jane@example.com ", restoredBeforeSubmit.state.value.email)
        assertNull(restoredBeforeSubmit.state.value.sentTo)

        restoredBeforeSubmit.submit()
        val restoredAfterSubmit = ForgotPasswordViewModel(repo, handle)
        assertEquals("jane@example.com", restoredAfterSubmit.state.value.sentTo)
    }

    // --- Verify email ---

    @Test fun resendVerification() {
        val vm = VerifyEmailViewModel(repo, SavedStateHandle(mapOf("email" to "jane@example.com")))
        vm.resend()

        assertEquals(listOf("jane@example.com"), repo.resendCalls)
        assertTrue(vm.state.value.resent)
    }

    @Test fun resendRateLimited() {
        repo.resendResult = AuthResult.Failure(AuthError.TooManyAttempts)
        val vm = VerifyEmailViewModel(repo, SavedStateHandle(mapOf("email" to "jane@example.com")))
        vm.resend()

        assertEquals(AuthError.TooManyAttempts, vm.state.value.error)
        assertTrue(!vm.state.value.resent)
    }
}
