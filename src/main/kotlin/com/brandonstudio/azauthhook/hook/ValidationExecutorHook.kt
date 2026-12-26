package com.brandonstudio.azauthhook.hook

import com.brandonstudio.azauthhook.TAG
import com.brandonstudio.azauthhook.log
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers

/**
 * Primary hook: intercept ValidationExecutor.handleValidationFailure()
 *
 * This is the single convergence point for both the sync path and cache path.
 * Replacement: dismissLoadingScreen() + invoke onComplete + return.
 * Prevents any BLOCK / WARN / WIPE UI from appearing and still invokes
 * onComplete so callers waiting for validation before showing their UI
 * (for example MfaAuthDialogActivity.setStartDestination) are not left hanging.
 *
 * Signature history:
 * - <= 6.2605.x:  (String, DisplayMode, String, Function0, IntegrationPhase)             [5 params]
 * - 6.2611.7583+: (String, DisplayMode, String, Function0, IntegrationPhase, Function0)  [6 params]
 *
 * The 6th param is the "blocked" callback that the real method invokes only
 * after showing the blocking UI. It is intentionally NOT called here: the
 * normal onComplete callback (args[3]) is the path that should continue.
 */
object ValidationExecutorHook {

    private const val CLASS =
        "com.microsoft.authenticator.features.bastion.synccoordinator.internal.ValidationExecutor"
    private const val METHOD = "handleValidationFailure"

    private val replacement = object : XC_MethodReplacement() {
        override fun replaceHookedMethod(param: MethodHookParam): Any? {
            val executor = param.thisObject
            val source = param.args[2] as? String ?: "?"
            val displayMode = param.args[1]?.toString() ?: "?"

            log("$TAG [BYPASS] handleValidationFailure intercepted (argCount=${param.args.size}, source=$source, mode=$displayMode)")

            // 1. dismissLoadingScreen — prevent loading screen from getting stuck
            try {
                val uiManager = XposedHelpers.getObjectField(executor, "validationUIManager")
                XposedHelpers.callMethod(uiManager, "dismissLoadingScreen")
            } catch (e: Throwable) {
                log("$TAG [BYPASS] dismissLoadingScreen failed: $e")
            }

            // 2. Invoke onComplete callback — continue the caller's normal flow
            try {
                val onComplete = param.args[3]
                if (onComplete != null) {
                    XposedHelpers.callMethod(onComplete, "invoke")
                }
            } catch (e: Throwable) {
                log("$TAG [BYPASS] onComplete invoke failed: $e")
            }

            log("$TAG [BYPASS] handleValidationFailure bypassed")
            return null // void method
        }
    }

    fun install(classLoader: ClassLoader) {
        try {
            val clazz = XposedHelpers.findClass(CLASS, classLoader)
            // Parameter types must be loaded dynamically from the target app's classLoader
            val displayModeClass = XposedHelpers.findClass(
                "com.microsoft.authenticator.core.validation.DisplayMode", classLoader
            )
            val function0Class = XposedHelpers.findClass(
                "kotlin.jvm.functions.Function0", classLoader
            )
            val integrationPhaseClass = XposedHelpers.findClass(
                "com.microsoft.authenticator.features.bastion.synccoordinator.IntegrationPhase",
                classLoader
            )

            val sixArgs: Array<Any> = arrayOf(
                String::class.java,       // tenantId
                displayModeClass,         // displayMode
                String::class.java,       // source
                function0Class,           // onComplete
                integrationPhaseClass,    // maxPhase
                function0Class            // onBlocked (not invoked)
            )
            val fiveArgs: Array<Any> = arrayOf(
                String::class.java,
                displayModeClass,
                String::class.java,
                function0Class,
                integrationPhaseClass
            )

            val method = try {
                XposedHelpers.findMethodExact(clazz, METHOD, *sixArgs)
            } catch (e: NoSuchMethodError) {
                XposedHelpers.findMethodExact(clazz, METHOD, *fiveArgs)
            }

            XposedBridge.hookMethod(method, replacement)
            log("$TAG [HOOK] handleValidationFailure(${method.parameterTypes.size} params) => BYPASS")
        } catch (e: Throwable) {
            log("$TAG [ERROR] ValidationExecutorHook install failed: $e")
        }
    }
}
