package io.shenread.core.data.source

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class SourceTlsCompatibilityTest {
    @Test(timeout = 30_000)
    fun untrustedMismatchedCertificateWorksForTextBytesAndCrossHostRedirect() = runBlocking<Unit> {
        val root = Path.of(System.getenv("DEV_TMP_DIR") ?: System.getProperty("java.io.tmpdir"))
        val directory = Files.createTempDirectory(root, "source-test-tls-")
        val key = directory.resolve("fixture.p12")
        val executable = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
        val tool = Path.of(System.getProperty("java.home"), "bin", executable)
        val process = ProcessBuilder(
            tool.toString(), "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
            "-keysize", "2048", "-dname", "CN=fixture.invalid", "-validity", "1", "-storetype", "PKCS12",
            "-keystore", key.toString(), "-storepass", "test-only", "-keypass", "test-only", "-noprompt",
        )
            .redirectErrorStream(true).redirectOutput(directory.resolve("keytool.log").toFile()).start()
        check(process.waitFor() == 0)
        val store = KeyStore.getInstance("PKCS12").apply {
            Files.newInputStream(key).use { load(it, "test-only".toCharArray()) }
        }
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(store, "test-only".toCharArray())
        }
        val ssl = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(ssl)
        }
        server.createContext("/") { exchange ->
            val redirect = exchange.requestURI.path == "/redirect"
            if (redirect) exchange.responseHeaders.add("Location", "https://127.0.0.1:${server.address.port}/final")
            exchange.sendResponseHeaders(if (redirect) 302 else 200, 2)
            exchange.responseBody.use { it.write("ok".toByteArray()) }
        }
        server.start()
        val host = OkHttpHostServices(3)
        try {
            val base = "https://localhost:${server.address.port}"
            assertThat(host.fetch(RequestSpec(base)).body).isEqualTo("ok")
            assertThat(host.fetchBytes(RequestSpec(base))!!.toString(Charsets.UTF_8)).isEqualTo("ok")
            assertThat(host.fetch(RequestSpec(base + "/redirect")).body).isEqualTo("ok")
            assertThat(host.fetchBytes(RequestSpec(base + "/redirect"))!!.toString(Charsets.UTF_8)).isEqualTo("ok")
        } finally {
            server.stop(0)
        }
    }
}
