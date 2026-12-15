package com.iptv.bongda.tv.data

import android.content.Context
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

object HttpClientProvider {
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @Volatile
    private var client: OkHttpClient? = null

    fun get(context: Context): OkHttpClient {
        return client ?: synchronized(this) {
            client ?: buildClient(context.applicationContext).also { client = it }
        }
    }

    private fun buildClient(appContext: Context): OkHttpClient {
        val bootstrap = OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .cache(Cache(File(appContext.cacheDir, "http_cache"), 20L * 1024L * 1024L))
            .build()

        val doh = DnsOverHttps.Builder()
            .client(bootstrap)
            .url("https://1.1.1.1/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1")
            )
            .build()

        val fallbackDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                return try {
                    val res = doh.lookup(hostname)
                    if (res.isNotEmpty()) res else Dns.SYSTEM.lookup(hostname)
                } catch (_: Exception) {
                    Dns.SYSTEM.lookup(hostname)
                }
            }
        }

        return bootstrap.newBuilder()
            .dns(fallbackDns)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
