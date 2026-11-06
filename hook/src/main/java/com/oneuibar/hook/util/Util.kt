package com.oneuibar.hook.util

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

const val DEBUG = false

@SuppressLint("DiscouragedPrivateApi")
private val attachMethod: Method = Application::class.java.getDeclaredMethod("attach", Context::class.java)

context(xposedModule: XposedModule)
fun afterAttach(action: Context.() -> Unit) {
    xposedModule.hook(attachMethod).intercept { chain ->
        val result = chain.proceed()
        action(chain.args[0] as Context)
        result
    }
}

context(xposedModule: XposedModule)
fun afterAttachTry(canRunAction: Boolean = true, action: Context.() -> Unit) {
    if (canRunAction) {
        afterAttach {
            try {
                action()
            } catch (t: Throwable) {
                if (DEBUG) xlog(t)
            }
        }
    }
}

context(xposedModule: XposedModule)
fun xlog(
    message: Any?,
    throwable: Throwable? = null,
    priority: Int = Log.ERROR
) {
    // Zero I/O overhead in production: short-circuit immediately
    if (!DEBUG) return

    val moduleTag = "[OneUIBar]"
    val topBorder = "┌────────────────────────────────────────────────────────"
    val linePrefix = "│ "
    val bottomBorder = "└────────────────────────────────────────────────────────"

    val actualThrowable = when {
        throwable != null -> throwable
        message is Throwable -> message
        else -> null
    }

    val sb = StringBuilder().apply {
        append("\n").append(moduleTag).append(" ").append(topBorder).append("\n")
        if (message is Throwable && throwable == null) {
            val exceptionSummary = "${message.javaClass.name}${message.message?.let { ": $it" }.orEmpty()}"
            append(moduleTag).append(" ").append(linePrefix).append(exceptionSummary).append("\n")
        } else {
            val lines = (message?.toString() ?: "null").lines()
            append(moduleTag).append(" ").append(linePrefix).append(lines.firstOrNull().orEmpty()).append("\n")
            for (i in 1 until lines.size) {
                append(moduleTag).append(" ").append(linePrefix).append(lines[i]).append("\n")
            }
            if (actualThrowable != null) {
                append(moduleTag).append(" ").append(linePrefix).append("Exception: ")
                    .append(actualThrowable.javaClass.name).append(": ").append(actualThrowable.message).append("\n")
            }
        }
        if (actualThrowable != null) {
            actualThrowable.stackTrace.take(15).forEach { frame ->
                append(moduleTag).append(" ").append(linePrefix).append("    at ").append(frame).append("\n")
            }
        }
        append(moduleTag).append(" ").append(bottomBorder)
    }

    if (actualThrowable != null) {
        xposedModule.log(priority, null, sb.toString(), actualThrowable)
    } else {
        xposedModule.log(priority, null, sb.toString())
    }
}
