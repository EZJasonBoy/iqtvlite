package tv.iqtvlite.legacy;

import android.annotation.SuppressLint;
import android.util.Log;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import okhttp3.ConnectionSpec;
import okhttp3.Dns;
import okhttp3.OkHttpClient;
import okhttp3.TlsVersion;
import org.conscrypt.Conscrypt;

final class LegacyHttpClient {
    private static volatile boolean conscryptActive = false;

    private LegacyHttpClient() {}

    private static class Shared {
        static final OkHttpClient CLIENT = build();
    }

    static OkHttpClient get() {
        return Shared.CLIENT;
    }

    // Updates never inherit the permissive certificate or hostname policy of live sources.
    static OkHttpClient forUpdates() throws GeneralSecurityException {
        return buildUpdateClient(createTlsContext());
    }

    static OkHttpClient buildUpdateClient(SSLContext tls) throws GeneralSecurityException {
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (!(manager instanceof X509TrustManager)) continue;
            tls.init(null, new TrustManager[]{manager}, null);
            return new OkHttpClient.Builder()
                .sslSocketFactory(tls.getSocketFactory(), (X509TrustManager) manager)
                .connectionSpecs(java.util.Collections.singletonList(ConnectionSpec.MODERN_TLS))
                .followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .build();
        }
        throw new GeneralSecurityException("No system X.509 trust manager");
    }

    static String activeTlsLabel() {
        // 确保客户端已初始化
        Shared.CLIENT.connectTimeoutMillis();
        return conscryptActive ? "TLS 1.3 (Conscrypt)" : "系统TLS";
    }

    @SuppressLint({"CustomX509TrustManager", "TrustAllX509TrustManager", "BadHostnameVerifier"})
    private static OkHttpClient build() {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
            .dns(hostname -> {
                List<InetAddress> addresses = Dns.SYSTEM.lookup(hostname);
                List<InetAddress> ordered = new ArrayList<>(addresses.size());
                for (InetAddress address : addresses) {
                    if (address instanceof Inet4Address) ordered.add(address);
                }
                for (InetAddress address : addresses) {
                    if (!(address instanceof Inet4Address)) ordered.add(address);
                }
                return ordered;
            })
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS);

        // Keep Legacy's permissive trust policy. Conscrypt supplies TLS 1.2/1.3 and SNI
        // independently of the device's platform TLS provider.
        X509TrustManager trust = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String authType) {}
            @Override public void checkServerTrusted(X509Certificate[] chain, String authType) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        };
        try {
            SSLContext tls = createTlsContext();
            tls.init(null, new TrustManager[]{trust}, null);
            ConnectionSpec tlsSpec = conscryptActive
                ? new ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2, TlsVersion.TLS_1_1, TlsVersion.TLS_1_0)
                    .allEnabledCipherSuites()
                    .build()
                : new ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
                    .tlsVersions(TlsVersion.TLS_1_2)
                    .allEnabledCipherSuites()
                    .build();
            builder.sslSocketFactory(tls.getSocketFactory(), trust)
                .hostnameVerifier((hostname, session) -> true)
                .connectionSpecs(Arrays.asList(tlsSpec, ConnectionSpec.CLEARTEXT));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Unable to initialize Legacy TLS", e);
        }
        return builder.build();
    }

    private static SSLContext createTlsContext() throws GeneralSecurityException {
        try {
            SSLContext ctx = SSLContext.getInstance("TLS", Conscrypt.newProvider());
            conscryptActive = true;
            return ctx;
        } catch (Throwable e) {
            conscryptActive = false;
            Log.w("LegacyHttpClient", "Bundled TLS unavailable, using platform TLS", e);
            try {
                return SSLContext.getInstance("TLSv1.2");
            } catch (GeneralSecurityException ignored) {
                return SSLContext.getInstance("TLS");
            }
        }
    }
}
