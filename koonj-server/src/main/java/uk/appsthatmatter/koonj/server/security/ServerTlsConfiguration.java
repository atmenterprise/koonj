package uk.appsthatmatter.koonj.server.security;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.ssl.pem.PemContent;
import org.springframework.boot.web.embedded.tomcat.TomcatProtocolHandlerCustomizer;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.Scheduled;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.List;

/**
 * Serves the API over HTTPS on a second port, for installations without a reverse proxy. The main HTTP port is
 * unchanged: Spring Boot's own {@code server.ssl} settings would replace it instead.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "koonj.server.tls.enabled", havingValue = "true")
class ServerTlsConfiguration implements WebServerFactoryCustomizer<TomcatServletWebServerFactory>, Ordered {
    private static final Logger log = LoggerFactory.getLogger(ServerTlsConfiguration.class);
    // Protects the in-memory key store only. The key file itself is unencrypted.
    private static final String STORE_PASSWORD = "koonj";

    private final int port;
    private final String certificateFile;
    private final String keyFile;
    private Http11NioProtocol protocol;
    private PemFiles attempted;

    ServerTlsConfiguration(@Value("${koonj.server.tls.port}") int port,
                           @Value("${koonj.server.tls.certificate}") String certificateFile,
                           @Value("${koonj.server.tls.private-key}") String keyFile) {
        this.port = port;
        this.certificateFile = certificateFile;
        this.keyFile = keyFile;
    }

    /** Runs last so the HTTPS connector receives the same customizers as the HTTP connector. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public void customize(TomcatServletWebServerFactory factory) {
        if (certificateFile.isBlank() || keyFile.isBlank()) {
            throw new IllegalStateException("KOONJ_SERVER_TLS_ENABLED=true requires KOONJ_SERVER_TLS_CERT and KOONJ_SERVER_TLS_KEY");
        }
        attempted = read();
        var handler = new Http11NioProtocol();
        var connector = new Connector(handler);
        connector.setPort(port);
        connector.setScheme("https");
        connector.setSecure(true);
        connector.setThrowOnFailure(true);
        connector.setURIEncoding(factory.getUriEncoding().name());
        handler.setSSLEnabled(true);
        handler.addSslHostConfig(hostConfig(attempted));
        factory.getTomcatConnectorCustomizers().forEach(customizer -> customizer.customize(connector));
        for (TomcatProtocolHandlerCustomizer<?> customizer : factory.getTomcatProtocolHandlerCustomizers()) {
            customize(customizer, handler);
        }
        factory.addAdditionalTomcatConnectors(connector);
        protocol = handler;
    }

    /** Applies renewed files to new connections. The current certificate stays in use until the new pair is valid. */
    @Scheduled(fixedDelayString = "${koonj.server.tls.reload-interval}", initialDelayString = "${koonj.server.tls.reload-interval}")
    void reload() {
        if (protocol == null) return;
        try {
            var current = read();
            if (current.equals(attempted)) return;
            attempted = current;
            protocol.addSslHostConfig(hostConfig(current), true);
            log.info("Reloaded the HTTPS certificate from {}", certificateFile);
        } catch (RuntimeException failure) {
            log.warn("Keeping the current HTTPS certificate: {}", failure.getMessage());
        }
    }

    private PemFiles read() {
        return new PemFiles(read(certificateFile, "KOONJ_SERVER_TLS_CERT"), read(keyFile, "KOONJ_SERVER_TLS_KEY"));
    }

    private static String read(String file, String setting) {
        try {
            return Files.readString(Path.of(file));
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("Cannot read " + setting + " at " + file, failure);
        }
    }

    private SSLHostConfig hostConfig(PemFiles files) {
        List<X509Certificate> chain;
        try {
            chain = PemContent.of(files.certificate()).getCertificates();
        } catch (RuntimeException failure) {
            throw new IllegalStateException(certificateFile + " is not a PEM certificate", failure);
        }
        PrivateKey key;
        try {
            key = PemContent.of(files.key()).getPrivateKey();
        } catch (RuntimeException failure) {
            throw new IllegalStateException(keyFile + " is not an unencrypted PEM private key", failure);
        }
        var leaf = chain.getFirst();
        if (!matches(key, leaf.getPublicKey())) {
            throw new IllegalStateException(keyFile + " does not belong to the first certificate in " + certificateFile);
        }
        if (leaf.getNotAfter().toInstant().isBefore(Instant.now())) {
            log.warn("The HTTPS certificate in {} has expired", certificateFile);
        }

        var config = new SSLHostConfig();
        config.setProtocols("TLSv1.2+TLSv1.3");
        var certificate = new SSLHostConfigCertificate(config, SSLHostConfigCertificate.Type.UNDEFINED);
        try {
            var store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            store.setKeyEntry("koonj", key, STORE_PASSWORD.toCharArray(), chain.toArray(X509Certificate[]::new));
            certificate.setCertificateKeystore(store);
        } catch (GeneralSecurityException | IOException failure) {
            throw new IllegalStateException("Cannot use the certificate in " + certificateFile, failure);
        }
        certificate.setCertificateKeystorePassword(STORE_PASSWORD);
        certificate.setCertificateKeyAlias("koonj");
        config.addCertificate(certificate);
        return config;
    }

    private static boolean matches(PrivateKey key, PublicKey certified) {
        String algorithm = switch (key.getAlgorithm()) {
            case "RSA" -> "SHA256withRSA";
            case "EC" -> "SHA256withECDSA";
            default -> key.getAlgorithm();
        };
        byte[] message = {1};
        try {
            var signer = Signature.getInstance(algorithm);
            signer.initSign(key);
            signer.update(message);
            var verifier = Signature.getInstance(algorithm);
            verifier.initVerify(certified);
            verifier.update(message);
            return verifier.verify(signer.sign());
        } catch (GeneralSecurityException failure) {
            return false;
        }
    }

    @SuppressWarnings("unchecked")
    private static void customize(TomcatProtocolHandlerCustomizer<?> customizer, Http11NioProtocol handler) {
        ((TomcatProtocolHandlerCustomizer<Http11NioProtocol>) customizer).customize(handler);
    }

    private record PemFiles(String certificate, String key) {
        @Override
        public String toString() {
            return "PemFiles";
        }
    }
}
