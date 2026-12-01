package com.siamts.synapse.ui.auth

import android.util.Patterns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.siamts.synapse.data.local.SessionManager
import com.siamts.synapse.data.repository.AuthRepository
import com.siamts.synapse.data.repository.AuthRepositoryImpl
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel managing Create Account / Sign Up validation and API calls.
 * Automatically saves authenticated session to SessionManager upon successful registration.
 */
class SignUpViewModel(
    private val authRepository: AuthRepository = AuthRepositoryImpl(),
    private val sessionManager: SessionManager? = SessionManager.getInstanceOrNull()
) : ViewModel() {

    private val _uiState = MutableStateFlow(SignUpUiState())
    val uiState: StateFlow<SignUpUiState> = _uiState.asStateFlow()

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

    fun clearErrorMessage() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun onSignUpClick(onSignUpSuccess: () -> Unit) {
        val name = _uiState.value.name.trim()
        val email = _uiState.value.email.trim()
        val phone = _uiState.value.phone.trim()
        val password = _uiState.value.password
        val confirmPassword = _uiState.value.confirmPassword

        if (name.isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter your full name.") }
            return
        }

        if (phone.isEmpty() || phone.length != 10 || !phone.all { it.isDigit() }) {
            _uiState.update { it.copy(errorMessage = "Please enter a valid 10-digit phone number.") }
            return
        }

        if (email.isEmpty() || !gmailRegex.matches(email)) {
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

        _uiState.update { it.copy(isLoading = true, errorMessage = null, successMessage = null) }

        viewModelScope.launch {
            val result = authRepository.register(
                name = name,
                email = email,
                password = password,
                confirmPassword = confirmPassword,
                phone = phone
            )

            // Cache in local SQLite users table
            try {
                com.siamts.synapse.data.local.QuizLocalDatabase.getUserDao().insertOrUpdateUser(
                    name = name,
                    email = email,
                    phone = phone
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
                    val userWithPhone = if (user.phone.isNullOrBlank()) user.copy(phone = phone) else user
                    manager?.saveSession(userWithPhone, token)
                } else {
                    manager?.saveSession(name = name, email = email, phone = phone, token = token)
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        successMessage = response?.message ?: "Account created successfully!"
                    )
                }
                onSignUpSuccess()
            } else {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = result.exceptionOrNull()?.message ?: "Failed to create account. Please try again."
                    )
                }
            }
        }
    }
}
