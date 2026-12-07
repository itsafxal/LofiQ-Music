package com.lofiq.core.security

import org.json.JSONObject

/**
 * Validates `google-services.json` payloads prior to production packaging so placeholder,
 * malformed, or wrong-package Firebase configurations fail closed without leaking secrets.
 */
object FirebaseConfigValidator {

    const val EXPECTED_PACKAGE_NAME = "com.sargamify.app"

    private val PLACEHOLDER_TOKENS = setOf(
        "your-firebase-project-id",
        "123456789000",
        "abcdef0123456789abcdef",
        "0000000000000000000000000000000000000000",
        "exampleclientid"
    )

    private val MOBILE_SDK_APP_ID_REGEX = Regex("""^\d+:\d+:android:[0-9a-fA-F]{6,}$""")
    private val API_KEY_REGEX = Regex("""^[A-Za-z0-9_-]{20,}$""")

    sealed interface ValidationResult {
        data class Valid(
            val projectId: String,
            val projectNumber: String,
            val mobileSdkAppId: String,
            val hasAndroidOAuthClient: Boolean,
            val hasWebOAuthClient: Boolean
        ) : ValidationResult

        data class Invalid(val reasons: List<String>) : ValidationResult
    }

    fun validateJson(
        rawJson: String?,
        expectedPackageName: String = EXPECTED_PACKAGE_NAME
    ): ValidationResult {
        if (rawJson.isNullOrBlank()) {
            return ValidationResult.Invalid(listOf("google-services.json content is empty or missing"))
        }

        val root = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return ValidationResult.Invalid(listOf("Malformed JSON in google-services.json"))
        }

        val reasons = mutableListOf<String>()
        val projectInfo = root.optJSONObject("project_info")
        val projectId = projectInfo?.optString("project_id", "")?.trim().orEmpty()
        val projectNumber = projectInfo?.optString("project_number", "")?.trim().orEmpty()

        if (projectId.isBlank() || looksLikePlaceholder(projectId)) {
            reasons += "Invalid or placeholder project_info.project_id"
        }
        if (projectNumber.isBlank() || !projectNumber.all { it.isDigit() } || looksLikePlaceholder(projectNumber)) {
            reasons += "Invalid or placeholder project_info.project_number"
        }

        val clients = root.optJSONArray("client")
        var matchingClient: JSONObject? = null
        if (clients == null || clients.length() == 0) {
            reasons += "Missing client entries in google-services.json"
        } else {
            for (i in 0 until clients.length()) {
                val c = clients.optJSONObject(i) ?: continue
                val pkg = c.optJSONObject("client_info")
                    ?.optJSONObject("android_client_info")
                    ?.optString("package_name", "")
                    ?.trim()
                if (pkg == expectedPackageName) {
                    matchingClient = c
                    break
                }
            }
            if (matchingClient == null) {
                reasons += "No Android client entry registered for package '$expectedPackageName'"
            }
        }

        var mobileSdkAppId = ""
        var hasAndroidOAuth = false
        var hasWebOAuth = false

        if (matchingClient != null) {
            mobileSdkAppId = matchingClient.optJSONObject("client_info")
                ?.optString("mobilesdk_app_id", "")
                ?.trim()
                .orEmpty()

            if (!MOBILE_SDK_APP_ID_REGEX.matches(mobileSdkAppId) || looksLikePlaceholder(mobileSdkAppId)) {
                reasons += "Invalid or placeholder mobilesdk_app_id"
            }

            val apiKeys = matchingClient.optJSONArray("api_key")
            var hasValidApiKey = false
            if (apiKeys != null) {
                for (i in 0 until apiKeys.length()) {
                    val key = apiKeys.optJSONObject(i)?.optString("current_key", "")?.trim().orEmpty()
                    if (key.isNotBlank() && API_KEY_REGEX.matches(key) && !looksLikePlaceholder(key)) {
                        hasValidApiKey = true
                        break
                    }
                }
            }
            if (!hasValidApiKey) {
                reasons += "Missing or placeholder api_key.current_key"
            }

            val oauthClients = matchingClient.optJSONArray("oauth_client")
            if (oauthClients != null) {
                for (i in 0 until oauthClients.length()) {
                    val oauth = oauthClients.optJSONObject(i) ?: continue
                    val clientId = oauth.optString("client_id", "").trim()
                    val certHash = oauth.optJSONObject("android_info")?.optString("certificate_hash", "")?.trim().orEmpty()
                    if (looksLikePlaceholder(clientId) || looksLikePlaceholder(certHash)) {
                        reasons += "Placeholder OAuth client or certificate hash detected"
                        break
                    }
                    when (oauth.optInt("client_type", -1)) {
                        1 -> hasAndroidOAuth = true
                        3 -> hasWebOAuth = true
                    }
                }
            }
        }

        return if (reasons.isEmpty()) {
            ValidationResult.Valid(
                projectId = projectId,
                projectNumber = projectNumber,
                mobileSdkAppId = mobileSdkAppId,
                hasAndroidOAuthClient = hasAndroidOAuth,
                hasWebOAuthClient = hasWebOAuth
            )
        } else {
            ValidationResult.Invalid(reasons)
        }
    }

    private fun looksLikePlaceholder(value: String): Boolean {
        val lower = value.trim().lowercase()
        if (lower.isEmpty()) return false
        if (PLACEHOLDER_TOKENS.any { lower.contains(it) }) return true
        return lower.contains("dummy") ||
            lower.contains("placeholder") ||
            lower.contains("your_") ||
            lower.contains("your-") ||
            lower.contains("changeme")
    }
}
