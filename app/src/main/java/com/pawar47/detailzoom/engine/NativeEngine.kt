package com.pawar47.detailzoom.engine

object NativeEngine {
    init {
        System.loadLibrary("detailzoom_core")
    }

    external fun nativeBuildInfo(): String
}
