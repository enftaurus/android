package software.royya.watch.core.network

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import software.royya.watch.BuildConfig
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Where the Royya backend lives.
 *
 * The phone usually provides the Wi-Fi hotspot that the laptop (backend) and the ESP32 join,
 * and the laptop's address can change between sessions. So instead of a fixed address:
 *  - the last working address is remembered,
 *  - at app start (and whenever the server stops answering) the app checks the saved address,
 *    127.0.0.1 (USB `adb reverse`), and then scans its own hotspot / Wi-Fi subnet for a server
 *    that answers GET /api/data with dissolved-oxygen data,
 *  - the address can also be set by hand in Settings.
 */
object BackendUrl {
    private const val TAG = "BackendUrl"
    private const val PREFS = "royya_backend"
    private const val KEY_URL = "backend_url"
    private const val PORT = 8000

    @Volatile
    var current: String = BuildConfig.BACKEND_BASE_URL.trimEnd('/')
        private set

    /** "idle" | "searching" | "found" | "not_found" — shown in Settings. */
    @Volatile
    var status: String = "idle"
        private set

    private lateinit var appContext: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val discoverLock = Mutex()
    @Volatile private var lastDiscovery = 0L

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(700, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    fun init(context: Context) {
        appContext = context.applicationContext
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_URL, null)?.let { current = it }
        scope.launch { discover(force = true) }
    }

    fun set(url: String) {
        val clean = url.trim().trimEnd('/').let { if (it.startsWith("http")) it else "http://$it" }
        current = clean
        if (::appContext.isInitialized) {
            appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, clean).apply()
        }
    }

    /** Called when a request to the backend fails; re-discovers at most every 20 s. */
    fun onUnreachable() {
        if (System.currentTimeMillis() - lastDiscovery > 20_000) scope.launch { discover(force = false) }
    }

    /** Finds a working backend and switches to it. Returns its URL, or null if none was found. */
    suspend fun discover(force: Boolean = true): String? = withContext(Dispatchers.IO) {
        discoverLock.withLock {
            if (!force && System.currentTimeMillis() - lastDiscovery < 20_000) return@withLock current
            lastDiscovery = System.currentTimeMillis()
            status = "searching"

            // 1) the saved address and the USB tunnel
            for (candidate in listOf(current, "http://127.0.0.1:$PORT").distinct()) {
                if (isBackend(candidate)) return@withLock found(candidate)
            }
            // 2) scan the phone's own networks (hotspot / Wi-Fi)
            val hit = scanSubnets()
            if (hit != null) return@withLock found(hit)

            status = "not_found"
            Log.w(TAG, "No backend found")
            null
        }
    }

    private fun found(url: String): String {
        set(url)
        status = "found"
        Log.i(TAG, "Backend: $url")
        return url
    }

    /** True if [base] answers /api/data with Royya telemetry. */
    fun isBackend(base: String): Boolean = try {
        probeClient.newCall(Request.Builder().url("${base.trimEnd('/')}/api/data").build()).execute().use { r ->
            r.isSuccessful && (r.body?.string()?.contains("dissolved_oxygen") == true)
        }
    } catch (e: Exception) {
        false
    }

    private suspend fun scanSubnets(): String? {
        val hosts = mutableListOf<String>()
        try {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                for (ia in nif.interfaceAddresses) {
                    val addr = ia.address as? Inet4Address ?: continue
                    val b = addr.address
                    // Only private networks (hotspot / Wi-Fi), never mobile-data addresses
                    val first = b[0].toInt() and 0xff
                    val second = b[1].toInt() and 0xff
                    val private = first == 10 || (first == 192 && second == 168) || (first == 172 && second in 16..31)
                    if (!private) continue
                    val prefix = "${first}.${second}.${b[2].toInt() and 0xff}."
                    val own = b[3].toInt() and 0xff
                    for (i in 1..254) if (i != own) hosts.add(prefix + i)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Interface scan failed: ${e.message}")
        }
        if (hosts.isEmpty()) return null

        val gate = Semaphore(48)
        return coroutineScopeFirst(hosts) { host ->
            gate.withPermit {
                if (portOpen(host) && isBackend("http://$host:$PORT")) "http://$host:$PORT" else null
            }
        }
    }

    private suspend fun coroutineScopeFirst(hosts: List<String>, probe: suspend (String) -> String?): String? =
        kotlinx.coroutines.coroutineScope {
            hosts.map { h -> async { probe(h) } }.awaitAll().firstOrNull { it != null }
        }

    private fun portOpen(host: String): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, PORT), 300); true }
    } catch (e: IOException) {
        false
    }

    /**
     * Sends every API request to the current backend (Retrofit is built with a placeholder base URL),
     * and triggers re-discovery when the backend can't be reached.
     */
    class RewriteInterceptor : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val original = chain.request()
            val target = current.toHttpUrlOrNull()
            val request = if (target != null) {
                original.newBuilder().url(
                    original.url.newBuilder()
                        .scheme(target.scheme)
                        .host(target.host)
                        .port(target.port)
                        .build()
                ).build()
            } else original
            return try {
                chain.proceed(request)
            } catch (e: IOException) {
                onUnreachable()
                throw e
            }
        }
    }
}
