package dev.keel.netty;

import dev.keel.core.nativeio.NativeLibrary;
import io.netty.handler.ssl.SslHandler;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Arrays;

/** One ephemeral identity per login. Only public fingerprints go over the initial stream. */
final class TcpGameIdentity {
    private final byte[] encoded;
    final byte[] fingerprint;
    private SSLContext context;

    TcpGameIdentity() throws IOException, GeneralSecurityException {
        encoded = NativeLibrary.tcpIdentity();
        // The first DER object is the certificate. Leave key parsing until a replacement is needed.
        fingerprint = MessageDigest.getInstance("SHA-256").digest(CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded)).getEncoded());
    }

    synchronized SslHandler tls(boolean server, byte[] peer) throws GeneralSecurityException, IOException {
        if (context == null) {
            ByteArrayInputStream input = new ByteArrayInputStream(encoded);
            X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
            byte[] key = Arrays.copyOfRange(encoded, encoded.length - input.available(), encoded.length);
            KeyStore store = KeyStore.getInstance("JKS");
            store.load(null, null);
            char[] password = new char[0];
            try {
                store.setKeyEntry("keel", KeyFactory.getInstance("EC").generatePrivate(new PKCS8EncodedKeySpec(key)),
                        password, new X509Certificate[] {cert});
            } finally {
                Arrays.fill(key, (byte) 0);
            }
            KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(store, password);
            SSLContext tls = SSLContext.getInstance("TLSv1.3");
            tls.init(factory.getKeyManagers(), new TrustManager[] {new Pin(peer)}, null);
            context = tls;
            destroy();
        }
        SSLEngine engine = context.createSSLEngine();
        engine.setEnabledProtocols(new String[] {"TLSv1.3"});
        engine.setUseClientMode(!server);
        if (server) engine.setNeedClientAuth(true);
        SslHandler handler = new SslHandler(engine);
        handler.setHandshakeTimeoutMillis(3000);
        return handler;
    }

    synchronized void destroy() { Arrays.fill(encoded, (byte) 0); }

    private static final class Pin implements X509TrustManager {
        private final byte[] expected;
        Pin(byte[] expected) { this.expected = expected.clone(); }
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            check(chain);
        }
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
            check(chain);
        }
        private void check(X509Certificate[] chain) throws CertificateException {
            try {
                if (chain == null || chain.length == 0 || !MessageDigest.isEqual(expected,
                        MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))) {
                    throw new CertificateException("TCP recovery identity mismatch");
                }
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new CertificateException(e);
            }
        }
    }
}
