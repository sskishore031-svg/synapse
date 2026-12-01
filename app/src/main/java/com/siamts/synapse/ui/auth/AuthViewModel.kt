package com.siamts.synapse.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siamts.synapse.data.local.AuthSessionState
import com.siamts.synapse.data.local.SessionManager
import com.siamts.synapse.data.repository.AuthRepository
import com.siamts.synapse.data.repository.AuthRepositoryImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel managing authentication state and actions (Login & Signup)
 * following clean MVVM architecture with unidirectional data flow (UDF).
 */
class AuthViewModel(
    private val authRepository: AuthRepository = AuthRepositoryImpl(),
    private val sessionManager: SessionManager? = SessionManager.getInstanceOrNull()
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState: StateFlow<AuthUiState> = _uiState.asStateFlow()

    val sessionState: StateFlow<AuthSessionState> = (sessionManager ?: SessionManager.getInstanceOrNull())
        ?.sessionStateFlow
        ?.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = AuthSessionState.Loading
        ) ?: MutableStateFlow(AuthSessionState.Unauthenticated).asStateFlow()

    private val gmailRegex = Regex("^[A-Za-z0-9._%+-]+@gmail\\.com$", RegexOption.IGNORE_CASE)

    fun onNameChanged(name: String) {
        _uiState.update { it.copy(name = name, errorMessage = null) }
    }

    fun onPhoneChanged(phone: String) {
        _uiState.update { it.copy(phone = phone, errorMessage = null) }
    }

    fun onEmailChanged(email: String) {
        _uiState.update { it.copy(email = email, errorMessage = null) }
    }

    fun onPasswordChanged(password: String) {
        _uiState.update { it.copy(password = password, errorMessage = null) }
    }

    fun onConfirmPasswordChanged(password: String) {
        _uiState.update { it.copy(confirmPassword = password, errorMessage = null) }
    }

    fun onTogglePasswordVisibility() {
        _uiState.update { it.copy(isPasswordVisible = !it.isPasswordVisible) }
    }

    fun onToggleConfirmPasswordVisibility() {
        _uiState.update { it.copy(isConfirmPasswordVisible = !it.isConfirmPasswordVisible) }
    }

    fun clearErrorMessage() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    /**
     * Executes login request against synapse_backend (auth/login.php).
     */
    fun onLogin(
        email: String = _uiState.value.email,
        password: String = _uiState.value.password,
        onSuccess: () -> Unit = {}
    ) {
        val trimmedIdentifier = email.trim()

        if (trimmedIdentifier.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter your email or user ID.") }
            return
        }

        if (trimmedIdentifier.contains("@") && !gmailRegex.matches(trimmedIdentifier)) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid @gmail.com address") }
            return
        }

        if (password.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter your password.") }
            return
        }

        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                successMessage = null
            )
        }

        viewModelScope.launch {
            val result = authRepository.login(trimmedIdentifier, password)
            if (result.isSuccess) {
                val response = result.getOrNull()
                val user = response?.user
                val token = response?.token

                // Reset previous account's pull/cache state and hydrate the new user's progress from MySQL
                com.siamts.synapse.data.local.UserProgressSyncManager.resetPullCache()
                try {
                    com.siamts.synapse.data.local.QuizLocalDatabase.getInstanceOrNull()?.clearInMemoryProgressCache()
                } catch (_: Throwable) {}

                // Persist session to DataStore Preferences
                val manager = sessionManager ?: SessionManager.getInstanceOrNull()
                if (user != null) {
                    manager?.saveSession(user, token)
                    com.siamts.synapse.data.local.UserProgressSyncManager.pullAndHydrateProgress(
                        userId = user.id,
                        email = user.email,
                        forceRefresh = true
                    )
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isSuccess = true,
                        errorMessage = null,
                        successMessage = response?.message ?: "Login successful!",
                        user = user,
                        token = token
                    )
                }
                onSuccess()
            } else {
                val error = result.exceptionOrNull()?.message ?: "Login failed. Please check credentials."
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isSuccess = false,
                        errorMessage = error
                    )
                }
            }
        }
    }

    /**
     * Executes signup request against synapse_backend (auth/signup.php).
     */
    fun onSignup(
        name: String = _uiState.value.name,
        email: String = _uiState.value.email,
        phone: String = _uiState.value.phone,
        password: String = _uiState.value.password,
        confirmPassword: String = _uiState.value.confirmPassword,
        onSuccess: () -> Unit = {}
    ) {
        val trimmedName = name.trim()
        val trimmedEmail = email.trim()
        val trimmedPhone = phone.trim()

        if (trimmedName.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter your full name.") }
            return
        }

        if (trimmedPhone.isEmpty() || trimmedPhone.length != 10 || !trimmedPhone.all { it.isDigit() }) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid 10-digit phone number.") }
            return
        }

        if (trimmedEmail.isEmpty() || !gmailRegex.matches(trimmedEmail)) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid @gmail.com address") }
            return
        }

        if (password.isEmpty() || password.length < 6) {
            _uiState.update { it.copy(errorMessage = "Password must be at least 6 characters long.") }
            return
        }

        if (password != confirmPassword) {
            _uiState.update { it.copy(errorMessage = "Password and Confirm Password do not match.") }
            return
        }

        _uiState.update {
            it.copy(
                isLoading = true,
                errorMessage = null,
                successMessage = null
            )
        }

        viewModelScope.launch {
            val result = authRepository.signup(
                name = trimmedName,
                email = trimmedEmail,
                password = password,
                confirmPassword = confirmPassword,
                phone = trimmedPhone
            )

            // Cache in local SQLite users table
            try {
                com.siamts.synapse.data.local.QuizLocalDatabase.getUserDao().insertOrUpdateUser(
                    name = trimmedName,
                    email = trimmedEmail,
                    phone = trimmedPhone
                )
            } catch (_: Throwable) {}

            if (result.isSuccess) {
                val response = result.getOrNull()
                val user = response?.user
                val token = response?.token

                // Brand-new signup starts with a clean empty slate
                com.siamts.synapse.data.local.UserProgressSyncManager.resetPullCache()
                try {
                    com.siamts.synapse.data.local.QuizLocalDatabase.getInstanceOrNull()?.clearInMemoryProgressCache()
                } catch (_: Throwable) {}

                // Persist session into DataStore Preferences
                val manager = sessionManager ?: SessionManager.getInstanceOrNull()
                if (user != null) {
                    val userWithPhone = if (user.phone.isNullOrBlank()) user.copy(phone = trimmedPhone) else user
                    manager?.saveSession(userWithPhone, token)
                } else {
                    manager?.saveSession(name = trimmedName, email = trimmedEmail, phone = trimmedPhone, token = token)
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isSuccess = true,
                        errorMessage = null,
                        successMessage = response?.message ?: "Account created successfully!",
                        user = user,
                        token = token
                    )
                }
                onSuccess()
            } else {
                val error = result.exceptionOrNull()?.message ?: "Failed to create account."
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isSuccess = false,
                        errorMessage = error
                    )
                }
            }
        }
    }

    fun onRegister(
        name: String = _uiState.value.name,
        email: String = _uiState.value.email,
        phone: String = _uiState.value.phone,
        password: String = _uiState.value.password,
        confirmPassword: String = _uiState.value.confirmPassword,
        onSuccess: () -> Unit = {}
    ) = onSignup(name, email, phone, password, confirmPassword, onSuccess)

    /**
     * Pushes current user's progress to MySQL, clears user session, and resets UI state upon logout.
     * Also wipes in-memory caches so the next user starts fresh.
     */
    fun logout(onLoggedOut: () -> Unit = {}) {
        viewModelScope.launch {
            val manager = sessionManager ?: SessionManager.getInstanceOrNull()
            // Save the departing user's latest progress to MySQL before clearing their session
            try {
                val activeUser = manager?.getSessionUser()
                if (activeUser != null && activeUser.id > 0) {
                    com.siamts.synapse.data.local.UserProgressSyncManager.pushFullProgress(
                        userId = activeUser.id,
                        email = activeUser.email
                    )
                }
            } catch (_: Throwable) {}
            com.siamts.synapse.data.local.UserProgressSyncManager.resetPullCache()
            manager?.clearSession()
            // Wipe the in-memory progress/quiz/session caches immediately on logout
            try {
                com.siamts.synapse.data.local.QuizLocalDatabase.getInstanceOrNull()?.clearInMemoryProgressCache()
            } catch (_: Throwable) {}
            _uiState.value = AuthUiState()
            onLoggedOut()
        }
    }

    fun resetState() {
        _uiState.value = AuthUiState()
    }
}
