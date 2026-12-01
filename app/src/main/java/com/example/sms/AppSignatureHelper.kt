package com.example.sms

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import android.util.Log
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Arrays

/**
 * Computes the 11-character app signature hash required by Google's SMS Retriever API.
 * Incoming SMS messages must include this hash so Android can deliver them without READ_SMS.
 */
object AppSignatureHelper {
    private const val TAG = "AppSignatureHelper"
    private const val HASH_TYPE = "SHA-256"
    private const val NUM_HASHED_BYTES = 9
    private const val NUM_BASE64_CHAR = 11

    fun getAppSignatures(context: Context): List<String> {
        val appCodes = mutableListOf<String>()
        try {
            val packageName = context.packageName
            val packageManager = context.packageManager

            @Suppress("DEPRECATION")
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val signingInfo = packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNING_CERTIFICATES
                ).signingInfo
                if (signingInfo == null) {
                    emptyArray()
                } else if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.GET_SIGNATURES
                ).signatures ?: emptyArray()
            }

            for (signature in signatures) {
                val hash = computeHash(packageName, signature.toCharsString())
                if (hash != null) {
                    appCodes.add(hash)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to compute SMS Retriever app signature hash", e)
        }
        return appCodes.distinct()
    }

    fun getPrimaryAppSignature(context: Context): String? {
        return getAppSignatures(context).firstOrNull()
    }

    private fun computeHash(packageName: String, signature: String): String? {
        val appInfo = "$packageName $signature"
        return try {
            val messageDigest = MessageDigest.getInstance(HASH_TYPE)
            messageDigest.update(appInfo.toByteArray(StandardCharsets.UTF_8))
            var hashSignature = messageDigest.digest()
            hashSignature = Arrays.copyOfRange(hashSignature, 0, NUM_HASHED_BYTES)
            val base64Hash = Base64.encodeToString(
                hashSignature,
                Base64.NO_PADDING or Base64.NO_WRAP
            )
            base64Hash.substring(0, NUM_BASE64_CHAR)
        } catch (e: Exception) {
            Log.e(TAG, "Hash calculation failed", e)
            null
        }
    }
}
