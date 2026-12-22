package com.example.movieapp.feature.auth

sealed interface SplashUiState {
    object Loading : SplashUiState
    object Authenticated : SplashUiState
    object Unauthenticated : SplashUiState
    data class Offline(val message: String) : SplashUiState
}
