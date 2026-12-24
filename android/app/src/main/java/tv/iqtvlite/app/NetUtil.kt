package tv.iqtvlite.app

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

enum class IpStackPreference(
    val id: String,
    val labelZh: String,
    val labelEn: String,
) {
    IPV6_FIRST("ipv6_first", "IPv6 优先（自动回退 IPv4）", "IPv6 Preferred (Fallback IPv4)"),
    IPV4_FIRST("ipv4_first", "IPv4 优先（自动回退 IPv6）", "IPv4 Preferred (Fallback IPv6)");

    fun localizedLabel(lang: AppLang): String = if (lang == AppLang.EN) labelEn else labelZh

    fun shortLabel(lang: AppLang): String = when (this) {
        IPV6_FIRST -> if (lang == AppLang.EN) "IPv6 First" else "IPv6 优先"
        IPV4_FIRST -> if (lang == AppLang.EN) "IPv4 First" else "IPv4 优先"
    }

    companion object {
        fun parse(raw: String?): IpStackPreference = when (raw?.trim()?.lowercase()) {
            "ipv4_first", "ipv4", "4" -> IPV4_FIRST
            else -> IPV6_FIRST
        }
    }
}

object NetUtil {
    private const val CONNECT_TIMEOUT_SECONDS = 3L
    private const val READ_TIMEOUT_SECONDS = 12L
    internal const val IPV6_PENALTY_MS = 5L * 60_000L
    private const val SYSTEM_DNS_CACHE_MAX = 128
    private const val SYSTEM_DNS_TTL_MS = 90_000L

    private data class DnsCacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long,
    )

    private val systemDnsCacheLock = Any()
    private val systemDnsCache = object : LinkedHashMap<String, DnsCacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DnsCacheEntry>?): Boolean =
            size > SYSTEM_DNS_CACHE_MAX
    }

    @Volatile
    private var stackPreference: IpStackPreference = IpStackPreference.IPV6_FIRST

    @Volatile
    private var dnsMode: DnsMode = DnsMode.SYSTEM

    @Volatile
    private var ipv6UnhealthyUntilMs: Long = 0L

    fun currentIpStackPreference(): IpStackPreference = stackPreference

    fun setIpStackPreference(preference: IpStackPreference) {
        stackPreference = preference
        ipv6UnhealthyUntilMs = 0L
        clearSystemDnsCache()
    }

    internal fun clearSystemDnsCache() {
        synchronized(systemDnsCacheLock) { systemDnsCache.clear() }
    }

    internal fun evictSystemDnsHost(hostname: String?) {
        val key = hostname?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(systemDnsCacheLock) { systemDnsCache.remove(key) }
    }

    internal fun resolveSystemCached(
        hostname: String,
        nowMs: Long = System.currentTimeMillis(),
        lookup: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    ): List<InetAddress> {
        val clean = hostname.trim().lowercase()
        val isRawIpOrLocal = clean.isEmpty() || clean == "localhost" || clean.contains(':') ||
            clean.all { it.isDigit() || it == '.' }
        if (isRawIpOrLocal) return lookup(hostname)
        synchronized(systemDnsCacheLock) {
            val hit = systemDnsCache[clean]
            if (hit != null && nowMs < hit.expiresAtMs && hit.addresses.isNotEmpty()) {
                return hit.addresses
            }
        }
        val resolved = lookup(hostname)
        if (resolved.isNotEmpty()) {
            synchronized(systemDnsCacheLock) {
                systemDnsCache[clean] = DnsCacheEntry(resolved, nowMs + SYSTEM_DNS_TTL_MS)
            }
        }
        return resolved
    }

    internal fun noteConnectFailed(address: InetAddress?, nowMs: Long = System.currentTimeMillis()) {
        if (address is Inet6Address && !address.isLoopbackAddress) {
            ipv6UnhealthyUntilMs = nowMs + IPV6_PENALTY_MS
        }
    }

    internal fun noteConnectSucceeded(address: InetAddress?) {
        if (address is Inet6Address && !address.isLoopbackAddress) {
            ipv6UnhealthyUntilMs = 0L
        }
    }

    internal fun resetIpv6HealthForTest() {
        ipv6UnhealthyUntilMs = 0L
    }

    internal fun isIpv6Penalized(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < ipv6UnhealthyUntilMs

    /**
     * Connect-time ordering used by [dualStackDns]:
     * - If IPv6 recently failed TCP connect (e.g. ISP/box has a global IPv6 address with a blackholed
     *   route), demote IPv6 behind IPv4 for [IPV6_PENALTY_MS] so streams connect immediately over IPv4.
     * - Even before any failure is recorded under [IpStackPreference.IPV6_FIRST], try at most ONE
     *   IPv6 address before IPv4 (`[v6[0], v4..., v6[1..]]`) so multiple dead AAAA records never burn
     *   past the 8 s first-frame watchdog before trying IPv4.
     */
    internal fun orderForConnect(
        addresses: List<InetAddress>,
        preference: IpStackPreference = stackPreference,
        nowMs: Long = System.currentTimeMillis(),
    ): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        if (preference == IpStackPreference.IPV4_FIRST || isIpv6Penalized(nowMs)) {
            return orderAddresses(addresses, IpStackPreference.IPV4_FIRST)
        }
        val v6 = ArrayList<InetAddress>(addresses.size)
        val v4 = ArrayList<InetAddress>(addresses.size)
        val other = ArrayList<InetAddress>()
        for (addr in addresses) {
            when (addr) {
                is Inet6Address -> v6.add(addr)
                is Inet4Address -> v4.add(addr)
                else -> other.add(addr)
            }
        }
        if (v6.isEmpty() || v4.isEmpty()) {
            return orderAddresses(addresses, preference)
        }
        val out = ArrayList<InetAddress>(addresses.size)
        out.add(v6[0])
        out.addAll(v4)
        for (i in 1 until v6.size) out.add(v6[i])
        out.addAll(other)
        return out
    }

    fun currentDnsMode(): DnsMode = dnsMode

    fun setDnsMode(mode: DnsMode) {
        dnsMode = mode
        clearSystemDnsCache()
    }

    /**
     * Reorder dual-stack DNS results according to [preference] while always preserving
     * addresses from the secondary family so connect/handshake failures fall back seamlessly.
     */
    internal fun orderAddresses(
        addresses: List<InetAddress>,
        preference: IpStackPreference = stackPreference,
    ): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val v6 = ArrayList<InetAddress>(addresses.size)
        val v4 = ArrayList<InetAddress>(addresses.size)
        val other = ArrayList<InetAddress>()
        for (addr in addresses) {
            when (addr) {
                is Inet6Address -> v6.add(addr)
                is Inet4Address -> v4.add(addr)
                else -> other.add(addr)
            }
        }
        val ordered = ArrayList<InetAddress>(addresses.size)
        when (preference) {
            IpStackPreference.IPV6_FIRST -> {
                ordered.addAll(v6)
                ordered.addAll(v4)
            }
            IpStackPreference.IPV4_FIRST -> {
                ordered.addAll(v4)
                ordered.addAll(v6)
            }
        }
        ordered.addAll(other)
        return ordered
    }

    /** Dual-stack DNS respecting DoH mode (with system fallback) and IPv6-first / IPv4-first ordering. */
    val dualStackDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val effectivePref = if (stackPreference == IpStackPreference.IPV6_FIRST && isIpv6Penalized()) {
                IpStackPreference.IPV4_FIRST
            } else {
                stackPreference
            }
            val resolved = DohResolver.resolve(
                hostname = hostname,
                mode = dnsMode,
                pref = effectivePref,
                systemLookup = { resolveSystemCached(it) },
            )
            return orderForConnect(resolved, stackPreference)
        }
    }

    /** Legacy helper preserved for tests/callers: prefers IPv4 while keeping IPv6 fallback. */
    val ipv4FirstDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            return orderAddresses(InetAddress.getAllByName(hostname).toList(), IpStackPreference.IPV4_FIRST)
        }
    }

    private val ipv6HealthListener = object : EventListener() {
        override fun connectFailed(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: Protocol?,
            ioe: IOException,
        ) {
            if (call.isCanceled()) return
            noteConnectFailed(inetSocketAddress.address)
            evictSystemDnsHost(call.request().url.host)
        }

        override fun connectEnd(
            call: Call,
            inetSocketAddress: InetSocketAddress,
            proxy: Proxy,
            protocol: Protocol?,
        ) {
            noteConnectSucceeded(inetSocketAddress.address)
        }
    }

    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .dns(dualStackDns)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .eventListenerFactory { ipv6HealthListener }
            .addInterceptor { chain ->
                val request = chain.request()
                val withUa = if (request.header("User-Agent") == null) request.newBuilder()
                    .header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20").build() else request
                chain.proceed(withUa)
            }.build()
    }

    /** Alias kept for existing callers across the codebase; routes through [dualStackDns]. */
    val ipv4OkHttpClient: OkHttpClient
        get() = okHttpClient
}
