package app.sewtrue.android

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import app.sewtrue.print.KeepAwake
import app.sewtrue.print.PlatformServices
import com.russhwolf.settings.SharedPreferencesSettings
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

object AndroidPlatform {
    fun create(context: Context, keepAwake: KeepAwake = KeepAwake.None, activity: () -> Activity?): PlatformServices {
        val app = context.applicationContext
        return PlatformServices(
            loader = AndroidDocumentLoader(app),
            discovery = NsdPrinterDiscovery(app),
            httpClient = printerHttpClient(),
            systemPrint = AndroidSystemPrint(activity),
            settings = SharedPreferencesSettings(app.getSharedPreferences("sewtrue", Context.MODE_PRIVATE)),
            isImperialLocale = Locale.getDefault().country in setOf("US", "LR", "MM", "CA"),
            keepAwake = keepAwake,
        )
    }

    /**
     * HTTP client used only for printers on the local network. Printers that speak ipps use self-signed
     * certificates, so certificate checks are relaxed for this client (never used for internet traffic).
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    fun printerHttpClient(): HttpClient {
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(trustAll), SecureRandom()) }
        val ok = OkHttpClient.Builder()
            .sslSocketFactory(ssl.socketFactory, trustAll)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return HttpClient(OkHttp) {
            engine { preconfigured = ok }
            install(HttpTimeout) {
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 120_000
                requestTimeoutMillis = 15 * 60_000
            }
            expectSuccess = false
        }
    }
}
