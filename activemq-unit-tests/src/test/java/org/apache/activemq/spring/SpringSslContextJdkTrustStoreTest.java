/**
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.apache.activemq.spring;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.net.URI;
import java.security.cert.CertificateRevokedException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import org.apache.activemq.ActiveMQSslConnectionFactory;
import org.apache.activemq.broker.BrokerFactory;
import org.apache.activemq.broker.BrokerService;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * An sslContext with a key store and without a trust store, and the certificates to trust in the
 * trust store of the JDK.
 */
public class SpringSslContextJdkTrustStoreTest {

    private static final String DIR = "src/test/resources/org/apache/activemq/security/";
    private static final String PASSWORD = "password";
    private static final String[] PROPERTIES = {
        "javax.net.ssl.trustStore", "javax.net.ssl.trustStorePassword", "javax.net.ssl.trustStoreType"};

    private final Map<String, String> saved = new HashMap<>();

    @Before
    public void saveProperties() {
        for (String property : PROPERTIES) {
            saved.put(property, System.clearProperty(property));
        }
    }

    @After
    public void restoreProperties() {
        saved.forEach((property, value) -> {
            if (value == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, value);
            }
        });
    }

    private static void jdkTrusts(String trustStore) {
        System.setProperty("javax.net.ssl.trustStore", DIR + trustStore);
        System.setProperty("javax.net.ssl.trustStorePassword", PASSWORD);
        System.setProperty("javax.net.ssl.trustStoreType", "jks");
    }

    private static SpringSslContext context(String keyStore) throws Exception {
        final SpringSslContext context = new SpringSslContext();
        context.setKeyStore("file:" + DIR + keyStore);
        context.setKeyStorePassword(PASSWORD);
        return context;
    }

    private static SpringSslContext fallback(String keyStore) throws Exception {
        final SpringSslContext context = context(keyStore);
        context.setFallbackToJdkTrustStore(true);
        return context;
    }

    private static SpringSslContext trusting(String keyStore, String trustStore) throws Exception {
        final SpringSslContext context = context(keyStore);
        context.setTrustStore("file:" + DIR + trustStore);
        context.setTrustStorePassword(PASSWORD);
        return context;
    }

    private static SSLContext init(SpringSslContext context) throws Exception {
        context.afterPropertiesSet();
        return context.getSSLContext();
    }

    /**
     * Completes a handshake in which both sides show a certificate, or throws the failure of the
     * side under test.
     */
    private static void handshake(SSLContext server, SSLContext client, boolean serverUnderTest) throws Exception {
        try (SSLServerSocket listener = (SSLServerSocket) server.getServerSocketFactory().createServerSocket(0)) {
            listener.setNeedClientAuth(true);
            final CompletableFuture<Void> accepted = CompletableFuture.runAsync(() -> {
                try (SSLSocket socket = (SSLSocket) listener.accept()) {
                    socket.setSoTimeout(10000);
                    socket.startHandshake();
                    socket.getOutputStream().write(1);
                    socket.getInputStream().read();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Exception clientFailure = null;
            try (SSLSocket socket =
                    (SSLSocket) client.getSocketFactory().createSocket("localhost", listener.getLocalPort())) {
                socket.setSoTimeout(10000);
                socket.startHandshake();
                assertEquals(1, socket.getInputStream().read());
                socket.getOutputStream().write(1);
            } catch (Exception e) {
                clientFailure = e;
            }
            if (!serverUnderTest && clientFailure != null) {
                throw clientFailure;
            }
            try {
                accepted.get(20, TimeUnit.SECONDS);
            } catch (ExecutionException e) {
                throw (Exception) e.getCause().getCause();
            }
        }
    }

    private static SSLException assertClientCertificateRefused(SpringSslContext server, SpringSslContext client)
            throws Exception {
        final SSLContext serverContext = init(server);
        final SSLContext clientContext = init(client);
        return assertThrows(SSLException.class, () -> handshake(serverContext, clientContext, true));
    }

    @Test(timeout = 60000)
    public void testJdkTrustStoreIsNotUsedByDefault() throws Exception {
        jdkTrusts("broker1.ts");
        final SpringSslContext server = context("broker1.ks");
        assertFalse(server.isFallbackToJdkTrustStore());
        assertClientCertificateRefused(server, trusting("client.ks", "client.ts"));
        assertEquals(0, server.getTrustManagersAsArray().length);
    }

    @Test(timeout = 60000)
    public void testClientCertificateWithFallback() throws Exception {
        jdkTrusts("broker1.ts");
        handshake(init(fallback("broker1.ks")), init(trusting("client.ks", "client.ts")), true);
    }

    @Test(timeout = 60000)
    public void testServerCertificateWithFallback() throws Exception {
        jdkTrusts("client.ts");
        handshake(init(trusting("broker1.ks", "broker1.ts")), init(fallback("client.ks")), false);
    }

    @Test(timeout = 60000)
    public void testFallbackRefusesUnknownCertificate() throws Exception {
        // the JDK trusts the brokers, not the client
        jdkTrusts("client.ts");
        assertClientCertificateRefused(fallback("broker1.ks"), trusting("client.ks", "client.ts"));
    }

    @Test(timeout = 60000)
    public void testTrustStoreIsUsedInsteadOfTheFallback() throws Exception {
        jdkTrusts("broker1.ts");
        final SpringSslContext server = trusting("broker1.ks", "client.ts");
        server.setFallbackToJdkTrustStore(true);
        assertClientCertificateRefused(server, trusting("client.ks", "client.ts"));
    }

    @Test(timeout = 60000)
    public void testTrustManagerIsUsedInsteadOfTheFallback() throws Exception {
        jdkTrusts("broker1.ts");
        final SpringSslContext other = trusting("broker1.ks", "client.ts");
        init(other);
        final TrustManager trustManager = other.getTrustManagersAsArray()[0];

        final SpringSslContext server = fallback("broker1.ks");
        server.addTrustManager(trustManager);
        assertClientCertificateRefused(server, trusting("client.ks", "client.ts"));
        assertEquals(Collections.singletonList(trustManager), server.getTrustManagers());
    }

    /**
     * The keytool of the JDK created ca.ts, the certificate of the client that the CA signed, and
     * the revocation lists of the CA.
     */
    @Test(timeout = 60000)
    public void testRevokedCertificateIsRefusedWithFallback() throws Exception {
        jdkTrusts("ca.ts");
        final SpringSslContext notRevoked = fallback("broker1.ks");
        notRevoked.setCrlPath("file:" + DIR + "ca-client-not-revoked.crl");
        handshake(init(notRevoked), init(trusting("ca-client.ks", "client.ts")), true);

        final SpringSslContext revoked = fallback("broker1.ks");
        revoked.setCrlPath("file:" + DIR + "ca-client-revoked.crl");
        Throwable cause = assertClientCertificateRefused(revoked, trusting("ca-client.ks", "client.ts"));
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        assertTrue(cause.toString(), cause instanceof CertificateRevokedException);
    }

    @Test(timeout = 60000)
    public void testFallbackInBrokerXml() throws Exception {
        jdkTrusts("broker1.ts");
        final BrokerService broker =
            BrokerFactory.createBroker(new URI("xbean:org/apache/activemq/security/activemq-jdk-trust-store.xml"));
        try {
            final SpringSslContext context = (SpringSslContext) broker.getSslContext();
            assertNull(context.getTrustStore());
            assertTrue(context.isFallbackToJdkTrustStore());
            broker.start();
            broker.waitUntilStarted();

            final ActiveMQSslConnectionFactory factory = new ActiveMQSslConnectionFactory(
                broker.getTransportConnectors().get(0).getPublishableConnectString()
                    + "?socket.verifyHostName=false");
            factory.setKeyStore(DIR + "client.ks");
            factory.setKeyStorePassword(PASSWORD);
            factory.setTrustStore(DIR + "client.ts");
            factory.setTrustStorePassword(PASSWORD);
            factory.createConnection().close();
        } finally {
            broker.stop();
        }
    }
}
