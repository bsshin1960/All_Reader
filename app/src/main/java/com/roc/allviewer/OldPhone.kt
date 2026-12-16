package com.roc.allviewer

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/** 구형 휴대폰에서 쓸 수 없는 기능을 미리 알려 준다. */
object OldPhone {
    private fun totalRamGb(c: Context): Double {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return mi.totalMem / 1024.0 / 1024.0 / 1024.0
    }

    /** AI 선명하게를 못 쓰는 이유(쓸 수 있으면 null) */
    fun aiProblem(c: Context): String? {
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val ram = totalRamGb(c)
        return when {
            am.isLowRamDevice || ram < 2.8 ->
                "이 휴대폰은 메모리(약 %.1fGB)가 부족해 AI 선명하게를 쓸 수 없습니다.\n메모리 3GB 이상인 휴대폰에서 쓸 수 있습니다.".format(ram)
            Build.SUPPORTED_64_BIT_ABIS.isEmpty() ->
                "이 휴대폰은 64비트를 지원하지 않아 AI 선명하게를 쓸 수 없습니다."
            else -> null
        }
    }

    /** 그림 형식을 이 휴대폰에서 못 여는 이유(열 수 있으면 null) */
    fun imageProblem(ext: String): String? = when {
        (ext == "heic" || ext == "heif") && Build.VERSION.SDK_INT < 28 ->
            "HEIC 사진은 안드로이드 9 이상에서 열 수 있습니다.\n이 휴대폰은 안드로이드 ${Build.VERSION.RELEASE}입니다."
        ext == "avif" && Build.VERSION.SDK_INT < 31 ->
            "AVIF 그림은 안드로이드 12 이상에서 열 수 있습니다.\n이 휴대폰은 안드로이드 ${Build.VERSION.RELEASE}입니다."
        else -> null
    }
}
