// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.

package org.apache.cloudstack.ca.provider;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyManagementException;
import java.security.KeyPair;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.NoSuchProviderException;
import java.security.SecureRandom;
import java.security.Security;
import java.security.SignatureException;
import java.security.UnrecoverableKeyException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.security.spec.InvalidKeySpecException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import jakarta.inject.Inject;
import javax.naming.ConfigurationException;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.xml.bind.DatatypeConverter;

import org.apache.cloudstack.ca.CAManager;
import org.apache.cloudstack.framework.ca.CAProvider;
import org.apache.cloudstack.framework.ca.Certificate;
import org.apache.cloudstack.framework.config.ConfigKey;
import org.apache.cloudstack.framework.config.Configurable;
import org.apache.cloudstack.framework.config.ValidatedConfigKey;
import org.apache.cloudstack.framework.config.dao.ConfigurationDao;
import org.apache.cloudstack.utils.security.CertUtils;
import org.apache.cloudstack.utils.security.KeyStoreUtils;
import org.apache.commons.collections.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.bouncycastle.asn1.pkcs.Attribute;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.operator.OperatorCreationException;
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequest;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemReader;

import com.cloud.certificate.dao.CrlDao;
import com.cloud.configuration.Config;
import com.cloud.utils.component.AdapterBase;
import com.cloud.utils.db.GlobalLock;
import com.cloud.utils.exception.CloudRuntimeException;
import com.cloud.utils.net.NetUtils;

public final class RootCAProvider extends AdapterBase implements CAProvider, Configurable {

    public static final Integer caValidityYears = 30;
    public static final String caAlias = "root";
    public static final String managementAlias = "management";

    private static KeyPair caKeyPair = null;
    private static X509Certificate caCertificate = null;
    private static List<X509Certificate> caCertificates = null;
    private static KeyStore managementKeyStore = null;

    @Inject
    private ConfigurationDao configDao;
    @Inject
    private CrlDao crlDao;

    ////////////////////////////////////////////////////
    /////////////// Root CA Settings ///////////////////
    ////////////////////////////////////////////////////

    private static ConfigKey<String> rootCAPrivateKey = new ValidatedConfigKey<>("Hidden", String.class,
            "ca.plugin.root.private.key", null,
            "The ROOT CA private key in PEM format. " +
            "When set along with the public key and certificate, CloudStack uses this custom CA instead of auto-generating one. " +
            "All three ca.plugin.root.* keys must be set together. Restart management server(s) when changed.",
            false, ConfigKey.Scope.Global, null, RootCAProvider::validatePrivateKeyPem);

    private static ConfigKey<String> rootCAPublicKey = new ValidatedConfigKey<>("Hidden", String.class,
            "ca.plugin.root.public.key", null,
            "The ROOT CA public key in PEM format (X.509/SPKI: must start with '-----BEGIN PUBLIC KEY-----'). " +
            "Required when providing a custom CA. Restart management server(s) when changed.",
            false, ConfigKey.Scope.Global, null, RootCAProvider::validatePublicKeyPem);

    private static ConfigKey<String> rootCACertificate = new ValidatedConfigKey<>("Hidden", String.class,
            "ca.plugin.root.ca.certificate", null,
            "The CA certificate(s) in PEM format (must start with '-----BEGIN CERTIFICATE-----'). " +
            "For intermediate CAs, concatenate the signing cert first, followed by intermediate(s) and root. " +
            "Required when providing a custom CA. Restart management server(s) when changed.",
            false, ConfigKey.Scope.Global, null, RootCAProvider::validateCACertificatePem);

    private static ConfigKey<String> rootCAIssuerDN = new ConfigKey<>("Advanced", String.class,
            "ca.plugin.root.issuer.dn",
            "CN=ca.cloudstack.apache.org",
            "The ROOT CA issuer distinguished name.", true);

    protected static ConfigKey<Boolean> rootCAAuthStrictness = new ConfigKey<>("Advanced", Boolean.class,
            "ca.plugin.root.auth.strictness",
            "false",
            "Set client authentication strictness, setting to true will enforce and require client certificate for authentication in applicable CA providers.", true);

    private static ConfigKey<Boolean> rootCAAllowExpiredCert = new ConfigKey<>("Advanced", Boolean.class,
            "ca.plugin.root.allow.expired.cert",
            "true",
            "When set to true, it will allow expired client certificate during SSL handshake.", true);

    protected static ConfigKey<Boolean> rootCACertSignatureVerification = new ConfigKey<>("Advanced", Boolean.class,
            "ca.plugin.root.ca.signature.verification",
            "false",
            "Verify that agent, server and peer management certificates are signed by the CloudStack root CA. Enforced only when ca.plugin.root.auth.strictness is true; " +
            "otherwise signature failures are only logged and the connection is allowed. Enable only after all agents use CA-signed certificates.", true);

    private static String managementCertificateCustomSAN;


    ///////////////////////////////////////////////////////////
    /////////////// Root CA Private Methods ///////////////////
    ///////////////////////////////////////////////////////////

    private Certificate generateCertificate(final List<String> domainNames, final List<String> ipAddresses, final int validityDays) throws NoSuchAlgorithmException, InvalidKeyException, NoSuchProviderException, CertificateException, SignatureException, IOException, OperatorCreationException {
        if (domainNames == null || domainNames.size() < 1 || StringUtils.isEmpty(domainNames.get(0))) {
            throw new CloudRuntimeException("No domain name is specified, cannot generate certificate");
        }
        final String subject = "CN=" + domainNames.get(0);

        final KeyPair keyPair = CertUtils.generateRandomKeyPair(CAManager.CertKeySize.value());
        final X509Certificate clientCertificate = CertUtils.generateV3Certificate(
                caCertificate, caKeyPair, keyPair.getPublic(),
                subject, CAManager.CertSignatureAlgorithm.value(),
                validityDays, domainNames, ipAddresses);
        return new Certificate(clientCertificate, keyPair.getPrivate(), caCertificates);
    }

    private Certificate generateCertificateUsingCsr(final String csr, final List<String> names, final List<String> ips, final int validityDays) throws NoSuchAlgorithmException, InvalidKeyException, NoSuchProviderException, CertificateException, SignatureException, IOException, OperatorCreationException {
        final List<String> dnsNames = new ArrayList<>();
        final List<String> ipAddresses = new ArrayList<>();

        if (names != null) {
            dnsNames.addAll(names);
        }
        if (ips != null) {
            ipAddresses.addAll(ips);
        }

        PemObject pemObject = null;

        try {
            final PemReader pemReader = new PemReader(new StringReader(csr));
            pemObject = pemReader.readPemObject();
        } catch (IOException e) {
            logger.error("Failed to read provided CSR string as a PEM object", e);
        }

        if (pemObject == null) {
            throw new CloudRuntimeException("Unable to read/process CSR: " + csr);
        }

        final JcaPKCS10CertificationRequest request = new JcaPKCS10CertificationRequest(pemObject.getContent());
        final String subject = request.getSubject().toString();
        for (final Attribute attribute : request.getAttributes()) {
            if (attribute == null) {
                continue;
            }
            if (attribute.getAttrType().equals(PKCSObjectIdentifiers.pkcs_9_at_extensionRequest)) {
                final Extensions extensions = Extensions.getInstance(attribute.getAttrValues().getObjectAt(0));
                final GeneralNames gns = GeneralNames.fromExtensions(extensions, Extension.subjectAlternativeName);
                if (gns != null && gns.getNames() != null && gns.getNames().length > 0) {
                    for (final GeneralName name : gns.getNames()) {
                        if (name.getTagNo() == GeneralName.dNSName) {
                            dnsNames.add(name.getName().toString());
                        }
                        if (name.getTagNo() == GeneralName.iPAddress) {
                            final InetAddress address = InetAddress.getByAddress(DatatypeConverter.parseHexBinary(name.getName().toString().substring(1)));
                            ipAddresses.add(address.toString().replace("/", ""));
                        }
                    }
                }
            }
        }

        final X509Certificate clientCertificate = CertUtils.generateV3Certificate(
                caCertificate, caKeyPair, request.getPublicKey(),
                subject, CAManager.CertSignatureAlgorithm.value(),
                validityDays, dnsNames, ipAddresses);
        return new Certificate(clientCertificate, null, caCertificates);
    }

    ////////////////////////////////////////////////////////
    /////////////// Root CA API Handlers ///////////////////
    ////////////////////////////////////////////////////////

    @Override
    public boolean canProvisionCertificates() {
        return true;
    }

    @Override
    public List<X509Certificate> getCaCertificate() {
        return caCertificates;
    }

    @Override
    public Certificate issueCertificate(final List<String> domainNames, final List<String> ipAddresses, final int validityDays) {
        try {
            return generateCertificate(domainNames, ipAddresses, validityDays);
        } catch (final CertificateException | IOException | SignatureException | NoSuchAlgorithmException | NoSuchProviderException | InvalidKeyException | OperatorCreationException e) {
            logger.error("Failed to create client certificate, due to: ", e);
            throw new CloudRuntimeException("Failed to generate certificate due to:" + e.getMessage());
        }
    }

    @Override
    public Certificate issueCertificate(final String csr, final List<String> domainNames, final List<String> ipAddresses, final int validityDays) {
        try {
            return generateCertificateUsingCsr(csr, domainNames, ipAddresses, validityDays);
        } catch (final CertificateException | IOException | SignatureException | NoSuchAlgorithmException | NoSuchProviderException | InvalidKeyException | OperatorCreationException e) {
            logger.error("Failed to generate certificate from CSR: ", e);
            throw new CloudRuntimeException("Failed to generate certificate using CSR due to:" + e.getMessage());
        }
    }

    @Override
    public boolean revokeCertificate(final BigInteger certSerial, final String certCn) {
        return true;
    }

    ////////////////////////////////////////////////////////////
    /////////////// Root CA Trust Management ///////////////////
    ////////////////////////////////////////////////////////////

    private KeyStore getCaKeyStore() throws CertificateException, NoSuchAlgorithmException, IOException, KeyStoreException {
        final KeyStore ks = KeyStore.getInstance("JKS");
        ks.load(null, null);
        if (caKeyPair != null && CollectionUtils.isNotEmpty(caCertificates)) {
            ks.setKeyEntry(caAlias, caKeyPair.getPrivate(), getKeyStorePassphrase(), caCertificates.toArray(new X509Certificate[0]));
        } else {
            return null;
        }
        return ks;
    }

    @Override
    public SSLEngine createSSLEngine(final SSLContext sslContext, final String remoteAddress, final Map<String, X509Certificate> certMap) throws KeyManagementException, UnrecoverableKeyException, NoSuchAlgorithmException, KeyStoreException, IOException, CertificateException {
        final KeyManagerFactory kmf = KeyManagerFactory.getInstance("SunX509");
        final TrustManagerFactory tmf = TrustManagerFactory.getInstance("SunX509");

        final KeyStore ks = getCaKeyStore();
        kmf.init(ks, getKeyStorePassphrase());
        tmf.init(ks);

        final boolean authStrictness = rootCAAuthStrictness.value();
        final boolean allowExpiredCertificate = rootCAAllowExpiredCert.value();
        final boolean certSignatureVerification = rootCACertSignatureVerification.value();

        TrustManager[] tms = new TrustManager[]{new RootCACustomTrustManager(remoteAddress, authStrictness, allowExpiredCertificate, certSignatureVerification, certMap, caCertificates, crlDao)};

        sslContext.init(kmf.getKeyManagers(), tms, new SecureRandom());
        final SSLEngine sslEngine = sslContext.createSSLEngine();
        // If authStrictness require SSL and validate client cert, otherwise prefer SSL but don't validate client cert
        if (authStrictness) {
            sslEngine.setNeedClientAuth(true);  // Require SSL and client cert validation
        } else {
            sslEngine.setWantClientAuth(true);  // Prefer SSL but don't validate client cert
        }

        return sslEngine;
    }

    @Override
    public KeyStore getManagementKeyStore() throws KeyStoreException {
        return managementKeyStore;
    }

    @Override
    public char[] getKeyStorePassphrase() {
        return KeyStoreUtils.DEFAULT_KS_PASSPHRASE;
    }

    /////////////////////////////////////////////////
    /////////////// Root CA Setup ///////////////////
    /////////////////////////////////////////////////

    private int getCaValidityDays() {
        return 365 * caValidityYears;
    }

    private boolean saveNewRootCAKeypair() {
        try {
            logger.debug("Generating root CA public/private keys");
            final KeyPair keyPair = CertUtils.generateRandomKeyPair(2 * CAManager.CertKeySize.value());
            if (!configDao.update(rootCAPublicKey.key(), rootCAPublicKey.category(), CertUtils.publicKeyToPem(keyPair.getPublic()))) {
                logger.error("Failed to save RootCA public key");
            }
            if (!configDao.update(rootCAPrivateKey.key(), rootCAPrivateKey.category(), CertUtils.privateKeyToPem(keyPair.getPrivate()))) {
                logger.error("Failed to save RootCA private key");
            }
            caKeyPair = keyPair;
        } catch (final NoSuchProviderException | NoSuchAlgorithmException | IOException e) {
            logger.error("Failed to generate/save RootCA private/public keys due to exception:", e);
        }
        return caKeyPair != null && caKeyPair.getPrivate() != null && caKeyPair.getPublic() != null;
    }

    boolean saveNewRootCACertificate() {
        if (caKeyPair == null) {
            throw new CloudRuntimeException("Cannot issue self-signed root CA certificate as CA keypair is not initialized");
        }
        try {
            logger.debug("Generating root CA certificate");
            final X509Certificate generatedCACert = CertUtils.generateV3Certificate(
                    null, caKeyPair, caKeyPair.getPublic(),
                    rootCAIssuerDN.value(), CAManager.CertSignatureAlgorithm.value(),
                    getCaValidityDays(), null, null);
            if (!configDao.update(rootCACertificate.key(), rootCACertificate.category(), CertUtils.x509CertificateToPem(generatedCACert))) {
                logger.error("Failed to update RootCA public/x509 certificate");
            }
            caCertificates = new ArrayList<>(java.util.Collections.singletonList(generatedCACert));
            caCertificate = generatedCACert;
        } catch (final CertificateException | NoSuchAlgorithmException | NoSuchProviderException | SignatureException | InvalidKeyException | OperatorCreationException | IOException e) {
            logger.error("Failed to generate RootCA certificate from private/public keys due to exception:", e);
            return false;
        }
        return caCertificate != null;
    }

    private boolean loadRootCAKeyPair() {
        if (caKeyPair != null) {
            return true;
        }
        if (StringUtils.isAnyEmpty(rootCAPublicKey.value(), rootCAPrivateKey.value())) {
            return false;
        }
        try {
            caKeyPair = new KeyPair(CertUtils.pemToPublicKey(rootCAPublicKey.value()), CertUtils.pemToPrivateKey(rootCAPrivateKey.value()));
        } catch (InvalidKeySpecException | IOException e) {
            logger.error("Failed to load saved RootCA private/public keys due to exception:", e);
            return false;
        }
        return caKeyPair.getPrivate() != null && caKeyPair.getPublic() != null;
    }

    boolean loadRootCACertificate() {
        if (caCertificate != null && CollectionUtils.isNotEmpty(caCertificates)) {
            return true;
        }
        caCertificate = null;
        caCertificates = null;
        if (StringUtils.isEmpty(rootCACertificate.value())) {
            return false;
        }
        try {
            final List<X509Certificate> loadedCerts = CertUtils.pemToX509Certificates(rootCACertificate.value());
            if (CollectionUtils.isEmpty(loadedCerts)) {
                logger.error("No certificates found in ca.plugin.root.ca.certificate");
                return false;
            }
            final X509Certificate loadedCACert = loadedCerts.get(0);

            // Verify key ownership without enforcing self-signature
            if (!loadedCACert.getPublicKey().equals(caKeyPair.getPublic())) {
                logger.error("The public key in the CA certificate does not match the configured CA public key");
                return false;
            }

            if (loadedCerts.size() > 1) {
                logger.info("Loaded CA certificate chain with {} certificate(s)", loadedCerts.size());
            }
            caCertificates = loadedCerts;
            caCertificate = loadedCACert;
        } catch (final IOException | CertificateException e) {
            logger.error("Failed to load saved RootCA certificate due to exception:", e);
            return false;
        }
        return caCertificate != null;
    }

    private boolean loadManagementKeyStore() {
        if (managementKeyStore != null) {
            return true;
        }
        List<String> nicIps = NetUtils.getAllDefaultNicIps();
        addConfiguredManagementIp(nicIps);
        nicIps = new ArrayList<>(new HashSet<>(nicIps));
        List<String> domainNames = new ArrayList<>();
        domainNames.add(NetUtils.getHostName());
        domainNames.add(CAManager.CertManagementCustomSubjectAlternativeName.value());

        final Certificate serverCertificate = issueCertificate(domainNames, nicIps, getCaValidityDays());

        if (serverCertificate == null || serverCertificate.getPrivateKey() == null) {
            throw new CloudRuntimeException("Failed to generate management server certificate and load management server keystore");
        }
        logger.info("Creating new management server certificate and keystore");
        try {
            managementKeyStore = KeyStore.getInstance("JKS");
            managementKeyStore.load(null, null);
            int caIndex = 0;
            for (final X509Certificate cert : caCertificates) {
                managementKeyStore.setCertificateEntry(caAlias + "-" + caIndex++, cert);
            }
            final List<X509Certificate> fullChain = new ArrayList<>();
            fullChain.add(serverCertificate.getClientCertificate());
            fullChain.addAll(caCertificates);
            managementKeyStore.setKeyEntry(managementAlias, serverCertificate.getPrivateKey(), getKeyStorePassphrase(),
                    fullChain.toArray(new X509Certificate[0]));
        } catch (final CertificateException | NoSuchAlgorithmException | KeyStoreException | IOException  e) {
            logger.error("Failed to load root CA management-server keystore due to exception: ", e);
            return false;
        }
        return managementKeyStore != null;
    }

    protected void addConfiguredManagementIp(List<String> ipList) {
        String msNetworkCidr = configDao.getValue(Config.ManagementNetwork.key());
        try {
            logger.debug(String.format("Trying to find management IP in CIDR range [%s].", msNetworkCidr));
            Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();

            networkInterfaces.asIterator().forEachRemaining(networkInterface -> {
                networkInterface.getInetAddresses().asIterator().forEachRemaining(inetAddress -> {
                    if (NetUtils.isIpWithInCidrRange(inetAddress.getHostAddress(), msNetworkCidr)) {
                        ipList.add(inetAddress.getHostAddress());
                        logger.debug(String.format("Added IP [%s] to the list of IPs in the management server's certificate.", inetAddress.getHostAddress()));
                    }
                });
            });
        } catch (SocketException e) {
            String msg = "Exception while trying to gather the management server's network interfaces.";
            logger.error(msg, e);
            throw new CloudRuntimeException(msg, e);
        }
    }


    private static void validatePrivateKeyPem(String value) {
        if (StringUtils.isEmpty(value)) return;
        try {
            CertUtils.pemToPrivateKey(value);
        } catch (InvalidKeySpecException | IOException e) {
            throw new IllegalArgumentException(
                    "ca.plugin.root.private.key is not a valid PEM private key: " + e.getMessage());
        }
    }

    private static void validatePublicKeyPem(String value) {
        if (StringUtils.isEmpty(value)) return;
        try {
            CertUtils.pemToPublicKey(value);
        } catch (InvalidKeySpecException | IOException e) {
            throw new IllegalArgumentException(
                    "ca.plugin.root.public.key is not a valid PEM public key: " + e.getMessage());
        }
    }

    static void validateCACertificatePem(String value) {
        if (StringUtils.isEmpty(value)) return;
        try {
            final List<X509Certificate> certs = CertUtils.pemToX509Certificates(value);
            if (CollectionUtils.isEmpty(certs)) {
                throw new IllegalArgumentException(
                        "ca.plugin.root.ca.certificate contains no certificates");
            }
        } catch (IOException | CertificateException e) {
            throw new IllegalArgumentException(
                    "ca.plugin.root.ca.certificate is not a valid PEM certificate: " + e.getMessage());
        }
    }

    private boolean setupCA() {
        if (!loadRootCAKeyPair()) {
            if (hasUserProvidedCAKeys()) {
                logger.error("Failed to load user-provided CA keys from configuration. " +
                    "Check that ca.plugin.root.private.key, ca.plugin.root.public.key, and " +
                    "ca.plugin.root.ca.certificate are all set and in the correct PEM format. " +
                    "Overwriting with auto-generated keys.");
            }
            if (!saveNewRootCAKeypair()) {
                logger.error("Failed to save and load root CA keypair");
                return false;
            }
        }
        if (!loadRootCACertificate()) {
            if (hasUserProvidedCAKeys()) {
                logger.error("Failed to load user-provided CA certificate. " +
                    "Check that ca.plugin.root.ca.certificate is set and in PEM format. " +
                    "Overwriting with auto-generated certificate.");
            }
            if (!saveNewRootCACertificate()) {
                logger.error("Failed to save and load root CA certificate");
                return false;
            }
        }
        if (!loadManagementKeyStore()) {
            logger.error("Failed to check and configure management server keystore");
            return false;
        }
        return true;
    }

    private boolean hasUserProvidedCAKeys() {
        return StringUtils.isNotEmpty(rootCAPublicKey.value())
            || StringUtils.isNotEmpty(rootCAPrivateKey.value())
            || StringUtils.isNotEmpty(rootCACertificate.value());
    }

    @Override
    public boolean start() {
        managementCertificateCustomSAN = CAManager.CertManagementCustomSubjectAlternativeName.value();
        return loadRootCAKeyPair() && loadRootCACertificate() && loadManagementKeyStore();
    }

    @Override
    public boolean configure(String name, Map<String, Object> params) throws ConfigurationException {
        super.configure(name, params);
        Security.addProvider(new BouncyCastleProvider());
        final GlobalLock caLock = GlobalLock.getInternLock("RootCAProviderSetup");
        try {
            if (caLock.lock(5 * 60)) {
                try {
                    return setupCA();
                } finally {
                    caLock.unlock();
                }
            } else {
                logger.error("Failed to grab lock and setup CA, startup method will try to load the CA certificate and keypair.");
            }
        } finally {
            caLock.releaseRef();
        }
        return true;
    }

    ///////////////////////////////////////////////////////
    /////////////// Root CA Descriptors ///////////////////
    ///////////////////////////////////////////////////////

    @Override
    public String getConfigComponentName() {
        return RootCAProvider.class.getSimpleName();
    }

    @Override
    public ConfigKey<?>[] getConfigKeys() {
        return new ConfigKey<?>[]{
                rootCAPrivateKey,
                rootCAPublicKey,
                rootCACertificate,
                rootCAIssuerDN,
                rootCAAuthStrictness,
                rootCAAllowExpiredCert,
                rootCACertSignatureVerification
        };
    }

    @Override
    public String getProviderName() {
        return "root";
    }

    @Override
    public String getDescription() {
        return "CloudStack's Root CA provider plugin";
    }

    @Override
    public boolean isManagementCertificate(java.security.cert.Certificate certificate) throws CertificateParsingException {
        if (!(certificate instanceof X509Certificate)) {
            return false;
        }
        X509Certificate x509Certificate = (X509Certificate) certificate;

        // When signature verification is enabled, confirm the certificate was issued by one of our root CAs
        // before trusting its SAN. Otherwise any self-signed certificate carrying the management SAN
        // would qualify as a peer management node.
        if (rootCACertSignatureVerification.value()) {
            if (CollectionUtils.isEmpty(caCertificates)) {
                logger.warn("Cannot verify management certificate signature because no root CA certificate is available");
                return false;
            }
            boolean signedByCA = false;
            for (final X509Certificate ca : caCertificates) {
                try {
                    x509Certificate.verify(ca.getPublicKey());
                    signedByCA = true;
                    break;
                } catch (final GeneralSecurityException e) {
                    logger.debug(String.format("Management certificate is not signed by CA [%s], trying the next CA certificate: %s",
                            ca.getSubjectX500Principal(), e.getMessage()));
                }
            }
            if (!signedByCA) {
                logger.warn("Management certificate is not signed by the root CA");
                return false;
            }
        }

        // Check for alternative names
        Collection<List<?>> altNames = x509Certificate.getSubjectAlternativeNames();
        if (CollectionUtils.isEmpty(altNames)) {
            return false;
        }
        for (List<?> altName : altNames) {
            int type = (Integer) altName.get(0);
            String name = (String) altName.get(1);
            if (type == GeneralName.dNSName && managementCertificateCustomSAN.equals(name)) {
                return true;
            }
        }
        return false;
    }
}
