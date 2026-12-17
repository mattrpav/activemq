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
package org.apache.activemq.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;

import jakarta.jms.Connection;
import jakarta.jms.JMSException;
import jakarta.jms.Queue;
import jakarta.jms.Session;
import jakarta.jms.TextMessage;

import org.apache.activemq.ActiveMQSslConnectionFactory;
import org.apache.activemq.broker.BrokerFactory;
import org.apache.activemq.broker.BrokerService;
import org.junit.After;
import org.junit.Test;

/**
 * The same client certificate, with a revocation list that has it and with one that does not.
 */
public class CRLTest {

    private static final String DIR = "src/test/resources/org/apache/activemq/security/";
    private static final String CRL_PROPERTY = "activemq.test.crl";

    private BrokerService broker;

    @After
    public void after() throws Exception {
        System.clearProperty(CRL_PROPERTY);
        if (broker != null) {
            broker.stop();
            broker.waitUntilStopped();
        }
    }

    private void startBroker(String crl) throws Exception {
        System.setProperty(CRL_PROPERTY, crl);
        broker = BrokerFactory.createBroker("xbean:" + DIR + "activemq-revoke.xml");
        broker.waitUntilStarted();
    }

    @Test(timeout = 60000)
    public void testCertificateThatIsNotRevoked() throws Exception {
        startBroker("ca-client-not-revoked.crl");
        basicSendReceive();
    }

    @Test(timeout = 60000)
    public void testRevokedCertificate() throws Exception {
        startBroker("ca-client-revoked.crl");
        assertThrows(JMSException.class, this::basicSendReceive);
    }

    private void basicSendReceive() throws Exception {
        // the certificate of the broker is not for localhost
        final ActiveMQSslConnectionFactory factory = new ActiveMQSslConnectionFactory(
            broker.getTransportConnectors().get(0).getPublishableConnectString() + "?socket.verifyHostName=false");
        factory.setKeyStore(DIR + "ca-client.ks");
        factory.setKeyStorePassword("password");
        factory.setTrustStore(DIR + "client.ts");
        factory.setTrustStorePassword("password");

        final Connection connection = factory.createConnection();
        try {
            connection.start();
            final Session session = connection.createSession(false, Session.AUTO_ACKNOWLEDGE);
            final Queue destination = session.createQueue("TEST");
            session.createProducer(destination).send(session.createTextMessage("hello world!"));
            final TextMessage received = (TextMessage) session.createConsumer(destination).receive(5000);
            assertNotNull(received);
            assertEquals("hello world!", received.getText());
        } finally {
            connection.close();
        }
    }
}
