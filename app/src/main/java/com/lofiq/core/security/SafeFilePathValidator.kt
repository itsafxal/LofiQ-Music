package com.lofiq.core.security

import java.io.File

/**
 * Prevents path traversal and arbitrary file deletion outside app-managed directories.
 */
object SafeFilePathValidator {

    /**
     * Returns the canonical [File] if and only if [targetPath] resolves strictly inside one of
     * [managedRoots] (or equals a direct managed child). Rejects blank paths, `..` traversal
     * escaping managed roots, `content://` URIs, and arbitrary user/system directories.
     */
    fun resolveManagedFileForDeletion(
        targetPath: String?,
        managedRoots: List<File>
    ): File? {
        val raw = targetPath?.trim().orEmpty()
        if (raw.isBlank() || raw.startsWith("content://", ignoreCase = true) ||
            raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true) ||
            raw.contains('\u0000')
        ) {
            return null
        }

        val targetCanonical = runCatching { File(raw).canonicalFile }.getOrNull() ?: return null
        val targetPathNorm = targetCanonical.path

        for (root in managedRoots) {
            val rootCanonical = runCatching { root.canonicalFile }.getOrNull() ?: continue
            val rootPath = rootCanonical.path
            val prefix = if (rootPath.endsWith(File.separator)) rootPath else rootPath + File.separator
            if (targetPathNorm.startsWith(prefix) && targetPathNorm.length > prefix.length) {
                return targetCanonical
            }
        }
        return null
    }
}
