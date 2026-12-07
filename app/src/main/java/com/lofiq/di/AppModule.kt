package com.lofiq.di

import com.lofiq.BuildConfig
import com.lofiq.core.common.DefaultDispatcherProvider
import com.lofiq.core.common.DispatcherProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class DispatcherModule {
    @Binds
    @Singleton
    abstract fun bindDispatcherProvider(provider: DefaultDispatcherProvider): DispatcherProvider
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = false
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        diagnosticsTracker: com.lofiq.data.sync.SyncDiagnosticsTracker
    ): OkHttpClient {
        val diagnosticsInterceptor = okhttp3.Interceptor { chain ->
            val request = chain.request()
            val requestBytes = request.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
            val response = chain.proceed(request)
            val responseBytes = response.body?.contentLength()?.coerceAtLeast(0L) ?: 0L
            diagnosticsTracker.recordHttpRequest(requestBytes + responseBytes)
            response
        }
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 12
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .addInterceptor(diagnosticsInterceptor)
            .apply {
                if (BuildConfig.DEBUG) {
                    val logging = HttpLoggingInterceptor { msg ->
                        android.util.Log.d("LofiQ-HTTP", com.lofiq.core.security.SecurityRedactor.redactForLog(msg))
                    }.apply {
                        level = HttpLoggingInterceptor.Level.BASIC
                        redactHeader("Authorization")
                        redactHeader("Cookie")
                        redactHeader("Set-Cookie")
                        redactHeader("Client-Token")
                    }
                    addInterceptor(logging)
                }
            }
            .build()
    }
}
