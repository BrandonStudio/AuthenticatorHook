package com.brandonstudio.azauthhook.hook

import com.brandonstudio.azauthhook.TAG
import com.brandonstudio.azauthhook.log
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers

/**
 * Trace hooks for debugging the backup flow device ID comparison.
 * All hooks are before/after (non-replacing) — original logic runs normally.
 * Output goes to logcat with tag "BackupTrace".
 */
object BackupFlowTraceHook {

    private const val TRACE_TAG = "BackupTrace"

    fun install(classLoader: ClassLoader) {
        hookBackupFlowActivity(classLoader)
        hookBaseStorage(classLoader)
        hookBackupMetadata(classLoader)
        hookCloudBackup(classLoader)
    }

    private fun traceLog(msg: String) {
        try {
            val logClass = Class.forName("android.util.Log")
            logClass.getMethod("i", String::class.java, String::class.java)
                .invoke(null, TRACE_TAG, msg)
        } catch (_: Throwable) {
            log("$TAG [BackupTrace] $msg")
        }
    }

    private fun traceLogWithStack(label: String, msg: String) {
        traceLog("[$label] $msg")
        try {
            val logClass = Class.forName("android.util.Log")
            val throwable = Throwable("stacktrace")
            val stackStr = logClass.getMethod("getStackTraceString", Throwable::class.java)
                .invoke(null, throwable) as String
            // Only keep relevant frames (skip our hook frames)
            stackStr.lines()
                .filter { it.contains("com.azure.authenticator") || it.contains("com.microsoft.authenticator") }
                .take(8)
                .forEach { traceLog("  $it") }
        } catch (_: Throwable) {}
    }

    // ================================================================
    // BackupFlowActivity — main flow chain
    // ================================================================
    private fun hookBackupFlowActivity(classLoader: ClassLoader) {
        val clazz = try {
            XposedHelpers.findClass(
                "com.azure.authenticator.ui.backup.BackupFlowActivity",
                classLoader
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] BackupFlowActivity class not found: $e")
            return
        }

        // handleExtras(Bundle, Bundle)
        hookMethod(clazz, "handleExtras",
            arrayOf("android.os.Bundle", "android.os.Bundle"),
            before = { param ->
                val extras = param.args[0]
                var flow = "?"
                if (extras != null) {
                    try {
                        flow = XposedHelpers.callMethod(extras, "getString", "key_flow")?.toString() ?: "null"
                    } catch (_: Throwable) {}
                }
                traceLogWithStack("handleExtras", "key_flow=$flow")
            }
        )

        // showSignInToUpdateBackupDialog()
        hookMethod(clazz, "showSignInToUpdateBackupDialog", emptyArray(),
            before = { _ ->
                traceLogWithStack("showSignInToUpdateBackupDialog", "dialog shown")
            }
        )

        // startBackup(String, Flow)
        hookMethod(clazz, "startBackup",
            arrayOf("java.lang.String",
                "com.azure.authenticator.ui.backup.BackupFlowActivity\$Flow"),
            before = { param ->
                traceLog("[startBackup] msaCid=${param.args[0]}, flow=${param.args[1]}")
            }
        )

        // handleGetEncryptionKeyResult(GetMsaEncryptionKeyResult, String, Ticket, Flow)
        hookMethod(clazz, "handleGetEncryptionKeyResult",
            arrayOf("com.microsoft.authenticator.msa.entities.GetMsaEncryptionKeyResult",
                "java.lang.String",
                "com.microsoft.onlineid.Ticket",
                "com.azure.authenticator.ui.backup.BackupFlowActivity\$Flow"),
            before = { param ->
                val resultType = param.args[0]?.javaClass?.simpleName ?: "null"
                traceLog("[handleGetEncryptionKeyResult] resultType=$resultType, flow=${param.args[3]}")
            }
        )

        // createBackupPromptingIfNeeded(String, UserKey, Ticket, Flow)
        hookMethod(clazz, "createBackupPromptingIfNeeded",
            arrayOf("java.lang.String",
                "com.microsoft.onlineid.UserKey",
                "com.microsoft.onlineid.Ticket",
                "com.azure.authenticator.ui.backup.BackupFlowActivity\$Flow"),
            before = { param ->
                traceLogWithStack("createBackupPromptingIfNeeded",
                    "msaCid=${param.args[0]}, flow=${param.args[3]}")
            }
        )

        // showBackupConfirmedDialog(String)
        hookMethod(clazz, "showBackupConfirmedDialog",
            arrayOf("java.lang.String"),
            before = { param ->
                traceLog("[showBackupConfirmedDialog] deviceName=${param.args[0]}")
            }
        )

        // showBackupFailedDialog(BackupRestoreError)
        hookMethod(clazz, "showBackupFailedDialog",
            arrayOf("com.microsoft.authenticator.backup.entities.BackupRestoreError"),
            before = { param ->
                traceLog("[showBackupFailedDialog] error=${param.args[0]}")
            }
        )

        // setResultAndFinish(int)
        hookMethod(clazz, "setResultAndFinish",
            arrayOf("int"),
            before = { param ->
                traceLog("[setResultAndFinish] resultCode=${param.args[0]}")
            }
        )
    }

    // ================================================================
    // BaseStorage — device_unique_id reads/writes
    // ================================================================
    private fun hookBaseStorage(classLoader: ClassLoader) {
        val clazz = try {
            XposedHelpers.findClass(
                "com.microsoft.authenticator.core.storage.BaseStorage",
                classLoader
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] BaseStorage class not found: $e")
            return
        }

        // readDeviceUniqueIdentifier()
        hookMethod(clazz, "readDeviceUniqueIdentifier", emptyArray(),
            after = { param ->
                traceLogWithStack("readDeviceUniqueIdentifier", "=> ${param.result}")
            }
        )

        // writeDeviceUniqueIdentifier(String)
        hookMethod(clazz, "writeDeviceUniqueIdentifier",
            arrayOf("java.lang.String"),
            before = { param ->
                traceLogWithStack("writeDeviceUniqueIdentifier",
                    "NEW UUID: ${param.args[0]}")
            }
        )
    }

    // ================================================================
    // BackupMetadata — get/set deviceId, get/delete metadata
    // ================================================================
    private fun hookBackupMetadata(classLoader: ClassLoader) {
        // BackupMetadata.Companion.getBackupMetadata(Context)
        val companionClass = try {
            XposedHelpers.findClass(
                "com.microsoft.authenticator.backup.entities.metadata.BackupMetadata\$Companion",
                classLoader
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] BackupMetadata\$Companion class not found: $e")
            return
        }

        hookMethod(companionClass, "getBackupMetadata",
            arrayOf("android.content.Context"),
            after = { param ->
                val result = param.result
                if (result != null) {
                    val type = result.javaClass.simpleName
                    var deviceId = "?"
                    var deviceName = "?"
                    try { deviceId = XposedHelpers.callMethod(result, "getDeviceId")?.toString() ?: "null" } catch (_: Throwable) {}
                    try { deviceName = XposedHelpers.callMethod(result, "getDeviceName")?.toString() ?: "null" } catch (_: Throwable) {}
                    traceLog("[getBackupMetadata] => $type, deviceId=$deviceId, deviceName=$deviceName")
                } else {
                    traceLog("[getBackupMetadata] => null")
                }
            }
        )

        // BackupMetadata.Companion.deleteBackupMetadata(Context)
        hookMethod(companionClass, "deleteBackupMetadata",
            arrayOf("android.content.Context"),
            before = { _ ->
                traceLogWithStack("deleteBackupMetadata", "!!! metadata being deleted !!!")
            }
        )

        // BackupMetadata.getDeviceId() / setDeviceId(String)
        val metadataClass = try {
            XposedHelpers.findClass(
                "com.microsoft.authenticator.backup.entities.metadata.BackupMetadata",
                classLoader
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] BackupMetadata class not found: $e")
            return
        }

        hookMethod(metadataClass, "getDeviceId", emptyArray(),
            after = { param ->
                traceLog("[BackupMetadata.getDeviceId] => ${param.result}")
            }
        )

        hookMethod(metadataClass, "setDeviceId",
            arrayOf("java.lang.String"),
            before = { param ->
                traceLogWithStack("BackupMetadata.setDeviceId", "value=${param.args[0]}")
            }
        )

        // BackupMsaMetadata.getBackupAccountCID()
        try {
            val msaMetaClass = XposedHelpers.findClass(
                "com.microsoft.authenticator.backup.entities.metadata.BackupMsaMetadata",
                classLoader
            )
            hookMethod(msaMetaClass, "getBackupAccountCID", emptyArray(),
                after = { param ->
                    traceLog("[BackupMsaMetadata.getBackupAccountCID] => ${param.result}")
                }
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] BackupMsaMetadata hook failed: $e")
        }
    }

    // ================================================================
    // CloudBackup — get/set deviceIdentifier
    // ================================================================
    private fun hookCloudBackup(classLoader: ClassLoader) {
        val clazz = try {
            XposedHelpers.findClass(
                "com.microsoft.authenticator.backup.entities.CloudBackup",
                classLoader
            )
        } catch (e: Throwable) {
            log("$TAG [BackupTrace] CloudBackup class not found: $e")
            return
        }

        hookMethod(clazz, "getDeviceIdentifier", emptyArray(),
            after = { param ->
                traceLog("[CloudBackup.getDeviceIdentifier] => ${param.result}")
            }
        )

        // setDeviceIdentifier may or may not exist as a public setter
        try {
            XposedHelpers.findAndHookMethod(
                clazz, "setDeviceIdentifier",
                java.lang.String::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        traceLogWithStack("CloudBackup.setDeviceIdentifier",
                            "value=${param.args[0]}")
                    }
                }
            )
            log("$TAG [BackupTrace] CloudBackup.setDeviceIdentifier hooked")
        } catch (_: Throwable) {
            // setter may not exist, that's fine
        }
    }

    // ================================================================
    // Helper: hook by name + string param types
    // ================================================================
    private fun hookMethod(
        clazz: Class<*>,
        methodName: String,
        paramTypes: Array<String>,
        classLoader: ClassLoader? = null,
        before: ((XC_MethodHook.MethodHookParam) -> Unit)? = null,
        after: ((XC_MethodHook.MethodHookParam) -> Unit)? = null
    ) {
        try {
            val resolvedTypes = paramTypes.map { typeName ->
                when (typeName) {
                    "int" -> Int::class.javaPrimitiveType!!
                    "long" -> Long::class.javaPrimitiveType!!
                    "boolean" -> Boolean::class.javaPrimitiveType!!
                    else -> {
                        val cl = classLoader ?: clazz.classLoader
                        XposedHelpers.findClass(typeName, cl)
                    }
                }
            }.toTypedArray()

            val hook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try { before?.invoke(param) } catch (e: Throwable) {
                        log("$TAG [BackupTrace] before hook error for $methodName: $e")
                    }
                }
                override fun afterHookedMethod(param: MethodHookParam) {
                    try { after?.invoke(param) } catch (e: Throwable) {
                        log("$TAG [BackupTrace] after hook error for $methodName: $e")
                    }
                }
            }

            val args = arrayOfNulls<Any>(resolvedTypes.size + 1)
            resolvedTypes.forEachIndexed { i, type -> args[i] = type }
            args[resolvedTypes.size] = hook

            XposedHelpers.findAndHookMethod(clazz, methodName, *args)
            traceLog("✓ $methodName hooked")
        } catch (e: Throwable) {
            traceLog("✗ $methodName hook FAILED: $e")
            log("$TAG [BackupTrace] $methodName hook FAILED: $e")
        }
    }
}
