package com.example.dacs_3_composer.data.remote

import android.util.Log
import com.example.dacs_3_composer.BuildConfig
import com.example.dacs_3_composer.MainApplication
import com.google.gson.Gson
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Central construction point for the FoodHub API HTTP and Retrofit clients. */
object RemoteNetworkFactory {
    fun createOkHttpClient(authInterceptor: Interceptor): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 40
            maxRequestsPerHost = 16
        }
        val httpCache = runCatching {
            val dir = MainApplication.instance.cacheDir.resolve("foodhub_http_cache")
            Cache(dir, 16L * 1024 * 1024)
        }.getOrNull()

        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
            .apply { if (httpCache != null) cache(httpCache) }
            .retryOnConnectionFailure(true)
            .addInterceptor(authInterceptor)
            .apply {
                if (BuildConfig.DEBUG) addInterceptor(SafeNetworkLoggingInterceptor)
            }
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun createRetrofit(baseUrl: String, client: OkHttpClient, gson: Gson): Retrofit {
        require(baseUrl.endsWith('/')) { "Retrofit base URL must end with '/'" }
        return Retrofit.Builder()
            .baseUrl(baseUrl)
            .client(client)
            .addConverterFactory(GsonConverterFactory.create(gson))
            .build()
    }
}

/** Logs request method and result only; it deliberately omits URLs, headers and bodies. */
private object SafeNetworkLoggingInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val startedAt = System.nanoTime()
        return try {
            chain.proceed(request).also { response ->
                val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)
                Log.d("FoodHubNetwork", "${request.method} -> ${response.code} (${elapsedMs}ms)")
            }
        } catch (error: IOException) {
            Log.w("FoodHubNetwork", "${request.method} failed (${error.javaClass.simpleName})")
            throw error
        }
    }
}
