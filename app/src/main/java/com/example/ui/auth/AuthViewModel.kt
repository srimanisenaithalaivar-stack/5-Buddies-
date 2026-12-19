package com.example.ui.auth

import android.app.Activity
import android.content.Context
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.remote.AuthRepository
import com.example.data.remote.MembershipStatus
import com.example.data.remote.OtpVerificationEvent
import com.google.firebase.auth.PhoneAuthProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class AuthUiState(
    val phoneNumber: String = "",
    val countryCode: String = "+91",
    val otpCode: String = "",
    val verificationId: String = "",
    val resendToken: PhoneAuthProvider.ForceResendingToken? = null,
    val isOtpSent: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val membershipStatus: MembershipStatus = MembershipStatus.Checking
)

class AuthViewModel(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(AuthUiState())
    val uiState = _uiState.asStateFlow()

    fun updatePhoneNumber(value: String) {
        val filtered = value.filterIndexed { idx, ch -> ch.isDigit() || (idx == 0 && ch == '+') }.take(16)
        _uiState.update { it.copy(phoneNumber = filtered, errorMessage = null) }
    }

    fun updateOtpCode(value: String) {
        val digits = value.filter { it.isDigit() }.take(6)
        _uiState.update { it.copy(otpCode = digits, errorMessage = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun resetOtpFlow() {
        _uiState.update {
            it.copy(
                isOtpSent = false,
                otpCode = "",
                verificationId = "",
                errorMessage = null,
                isLoading = false
            )
        }
    }

    fun attemptAutoSignIn(context: Context, credentialManager: CredentialManager) {
        authRepository.attemptAutoSignIn(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = { verifyMembership() },
            onUnauthenticated = { },
            scope = viewModelScope
        )
    }

    fun signInWithGoogle(context: Context, credentialManager: CredentialManager) {
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        authRepository.onGoogleSignInClicked(
            context = context,
            credentialManager = credentialManager,
            onAuthSuccess = {
                _uiState.update { it.copy(isLoading = false) }
                verifyMembership()
            },
            onAuthError = { msg ->
                _uiState.update { it.copy(isLoading = false, errorMessage = msg) }
            },
            scope = viewModelScope,
            onAuthCancelled = {
                _uiState.update { it.copy(isLoading = false) }
            }
        )
    }

    fun sendOtp(activity: Activity) {
        val normalizedResult = AuthRepository.validateAndNormalizeE164(
            countryCode = _uiState.value.countryCode,
            rawNumber = _uiState.value.phoneNumber
        )
        val e164 = normalizedResult.getOrElse { err ->
            _uiState.update { it.copy(errorMessage = err.message ?: "Enter a valid mobile number") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        authRepository.sendPhoneOtp(
            activity = activity,
            e164Phone = e164,
            resendToken = _uiState.value.resendToken,
            scope = viewModelScope
        ) { event ->
            when (event) {
                is OtpVerificationEvent.CodeSent -> {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            isOtpSent = true,
                            verificationId = event.verificationId,
                            resendToken = event.resendToken
                        )
                    }
                }
                is OtpVerificationEvent.AutoVerified -> {
                    _uiState.update { it.copy(isLoading = false) }
                    verifyMembership()
                }
                is OtpVerificationEvent.Failed -> {
                    _uiState.update { it.copy(isLoading = false, errorMessage = event.message) }
                }
            }
        }
    }

    fun verifyOtp() {
        val code = _uiState.value.otpCode.trim()
        val verId = _uiState.value.verificationId
        if (code.length != 6 || verId.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Enter the 6-digit OTP code") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            val result = authRepository.verifyOtpCode(verId, code)
            result.fold(
                onSuccess = {
                    _uiState.update { it.copy(isLoading = false) }
                    verifyMembership()
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = e.message?.takeIf { m -> m.isNotBlank() }
                                ?: AuthRepository.mapOtpVerifyError(e)
                        )
                    }
                }
            )
        }
    }

    fun verifyMembership() {
        _uiState.update { it.copy(membershipStatus = MembershipStatus.Checking) }
        viewModelScope.launch {
            val status = authRepository.verifyMembershipAndBootstrap()
            _uiState.update { it.copy(membershipStatus = status) }
        }
    }

    fun completeProfile(
        displayName: String,
        about: String,
        onComplete: () -> Unit
    ) {
        if (displayName.trim().isEmpty()) {
            _uiState.update { it.copy(errorMessage = "Please enter your display name") }
            return
        }
        _uiState.update { it.copy(isLoading = true, errorMessage = null) }
        viewModelScope.launch {
            val res = authRepository.completeProfileSetup(displayName, about)
            res.fold(
                onSuccess = {
                    _uiState.update { it.copy(isLoading = false) }
                    verifyMembership()
                    onComplete()
                },
                onFailure = { e ->
                    _uiState.update {
                        it.copy(isLoading = false, errorMessage = e.localizedMessage ?: "Failed to save profile")
                    }
                }
            )
        }
    }

    fun signOut(credentialManager: CredentialManager) {
        authRepository.signOut(credentialManager, viewModelScope) {
            _uiState.value = AuthUiState()
        }
    }
}
