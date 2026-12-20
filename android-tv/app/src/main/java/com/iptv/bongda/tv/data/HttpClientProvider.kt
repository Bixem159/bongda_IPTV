package com.iptv.bongda.tv.data

import android.content.Context
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

object HttpClientProvider {
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val DOH_FIRST_KEYWORDS = listOf(
        "xoilac", "socolive", "vnres", "sportlive", "sportpulse", "apiscore",
        // Xôi Lạc player/stream CDN hosts (may be DNS-blocked by some ISPs)
        "domainkqt", "zundrix", "quarnex", "quickscoreboardz",
        // VSC site/stream CDN hosts
        "vsc9", "ebaclofen", "cdnx.tech",
        // CoLaTv API/stream CDN hosts
        "colatv", "hztx2020", "wecile", "yefpwmc"
    )

    @Volatile
    private var client: OkHttpClient? = null

    fun get(context: Context): OkHttpClient {
        return client ?: synchronized(this) {
            client ?: buildClient(context.applicationContext).also { client = it }
        }
    }

    private fun buildClient(appContext: Context): OkHttpClient {
        val pool = ConnectionPool(12, 5, TimeUnit.MINUTES)
        val cache = Cache(File(appContext.cacheDir, "http_cache"), 20L * 1024L * 1024L)

        val dohClient = OkHttpClient.Builder()
            .connectionPool(pool)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()

        val doh = DnsOverHttps.Builder()
            .client(dohClient)
            .url("https://1.1.1.1/dns-query".toHttpUrl())
            .bootstrapDnsHosts(
                InetAddress.getByName("1.1.1.1"),
                InetAddress.getByName("1.0.0.1")
            )
            .includeIPv6(false)
            .build()

        fun preferIpv4(addrs: List<InetAddress>): List<InetAddress> {
            val v4 = addrs.filterIsInstance<Inet4Address>()
            return v4.ifEmpty { addrs }
        }

        val smartDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                val hostLower = hostname.lowercase()
                val dohFirst = DOH_FIRST_KEYWORDS.any { hostLower.contains(it) }
                return if (dohFirst) {
                    try {
                        val res = doh.lookup(hostname)
                        if (res.isNotEmpty()) preferIpv4(res) else preferIpv4(Dns.SYSTEM.lookup(hostname))
                    } catch (_: Exception) {
                        preferIpv4(Dns.SYSTEM.lookup(hostname))
                    }
                } else {
                    try {
                        val sys = Dns.SYSTEM.lookup(hostname)
                        if (sys.isNotEmpty()) preferIpv4(sys) else preferIpv4(doh.lookup(hostname))
                    } catch (_: Exception) {
                        preferIpv4(doh.lookup(hostname))
                    }
                }
            }
        }

        return OkHttpClient.Builder()
            .connectionPool(pool)
            .cache(cache)
            .dns(smartDns)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
