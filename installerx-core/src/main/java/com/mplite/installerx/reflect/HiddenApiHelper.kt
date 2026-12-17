// SPDX-License-Identifier: GPL-3.0-only
// Ported and adapted from InstallerX-Revived (https://github.com/wxxsfxyzm/InstallerX-Revived)
package com.mplite.installerx.reflect

import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import org.lsposed.hiddenapibypass.HiddenApiBypass
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

object HiddenApiHelper {
    private const val TAG = "InstallerX.Reflect"

    private val bypassed = AtomicBoolean(false)
    private val fieldCache = ConcurrentHashMap<String, Field>()
    private val methodCache = ConcurrentHashMap<String, Method>()
    private val constructorCache = ConcurrentHashMap<String, Constructor<*>>()

    fun ensureBypassed() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && bypassed.compareAndSet(false, true)) {
            runCatching {
                HiddenApiBypass.addHiddenApiExemptions("")
            }.onFailure {
                Log.w(TAG, "HiddenApiBypass failed", it)
            }
        }
    }

    fun getDeclaredConstructor(clazz: Class<*>, vararg parameterTypes: Class<*>): Constructor<*>? {
        ensureBypassed()
        val key = "decl:" + clazz.name + parameterTypes.joinToString(prefix = "(", postfix = ")") { it.name }
        constructorCache[key]?.let { return it }
        return try {
            clazz.getDeclaredConstructor(*parameterTypes).apply {
                isAccessible = true
                constructorCache.putIfAbsent(key, this)
            }
        } catch (_: NoSuchMethodException) {
            null
        }
    }

    fun getDeclaredField(name: String, clazz: Class<*>): Field? {
        ensureBypassed()
        val key = "decl:${clazz.name}#$name"
        fieldCache[key]?.let { return it }
        return try {
            clazz.getDeclaredField(name).apply {
                isAccessible = true
                fieldCache.putIfAbsent(key, this)
            }
        } catch (_: NoSuchFieldException) {
            null
        }
    }

    fun getField(name: String, clazz: Class<*>): Field? {
        ensureBypassed()
        val key = "${clazz.name}#$name"
        fieldCache[key]?.let { return it }
        return try {
            clazz.getField(name).apply {
                isAccessible = true
                fieldCache.putIfAbsent(key, this)
            }
        } catch (_: NoSuchFieldException) {
            null
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T> getFieldValue(obj: Any?, name: String, clazz: Class<*> = obj!!.javaClass): T? {
        val field = getDeclaredField(name, clazz) ?: getField(name, clazz) ?: return null
        return field.get(obj) as? T
    }

    fun setFieldValue(obj: Any?, name: String, value: Any?, clazz: Class<*> = obj!!.javaClass) {
        val field = getDeclaredField(name, clazz) ?: getField(name, clazz) ?: return
        field.set(obj, value)
    }

    fun getDeclaredMethod(name: String, clazz: Class<*>, vararg parameterTypes: Class<*>): Method? {
        ensureBypassed()
        val key = "decl:${clazz.name}#$name" + parameterTypes.joinToString(prefix = "(", postfix = ")") { it.name }
        methodCache[key]?.let { return it }
        return try {
            clazz.getDeclaredMethod(name, *parameterTypes).apply {
                isAccessible = true
                methodCache.putIfAbsent(key, this)
            }
        } catch (_: NoSuchMethodException) {
            null
        }
    }

    var PackageInstaller.SessionParams.installFlagsCompat: Int
        get() = getFieldValue<Int>(this, "installFlags", PackageInstaller.SessionParams::class.java) ?: 0
        set(value) = setFieldValue(this, "installFlags", value, PackageInstaller.SessionParams::class.java)

    var PackageInstaller.SessionParams.abiOverrideCompat: String?
        get() = getFieldValue<String>(this, "abiOverride", PackageInstaller.SessionParams::class.java)
        set(value) = setFieldValue(this, "abiOverride", value, PackageInstaller.SessionParams::class.java)
}
