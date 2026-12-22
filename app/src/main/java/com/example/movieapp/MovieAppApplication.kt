package com.example.movieapp

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class MovieAppApplication : Application(), ImageLoaderFactory {
    // Ảnh poster gần như không đổi: luôn dùng cache đĩa thay vì tải lại theo Cache-Control của CDN.
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .crossfade(true)
        .respectCacheHeaders(false)
        .build()
}
