package org.edustream.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory

class EduStreamApp : Application(), ImageLoaderFactory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }

    /** Thumbnails load through the app's HTTP stack, so tracking pixels disguised as images are stopped too. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .okHttpClient { graph.http.images }
            .crossfade(true)
            .build()
}
