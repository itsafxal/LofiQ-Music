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
        val ipv4FirstDns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                return try {
                    // Prefer IPv4 records before IPv6 so unreachable dual-stack routes never stall connectTimeout
                    okhttp3.Dns.SYSTEM.lookup(hostname).sortedBy { it is java.net.Inet6Address }
                } catch (_: Exception) {
                    okhttp3.Dns.SYSTEM.lookup(hostname)
                }
            }
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .dns(ipv4FirstDns)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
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
