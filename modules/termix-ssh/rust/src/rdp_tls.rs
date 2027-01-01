//! TLS for RDP with a pinned certificate. A certificate is public, so its fingerprint alone proves
//! nothing: the handshake signature is checked too, which only the holder of its key can make.

use std::io;
use std::sync::{Arc, Mutex};

use tokio::io::{AsyncRead, AsyncWrite, AsyncWriteExt};
use tokio_rustls::client::TlsStream;
use tokio_rustls::rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use tokio_rustls::rustls::client::Resumption;
use tokio_rustls::rustls::crypto::{ring, verify_tls12_signature, verify_tls13_signature, CryptoProvider};
use tokio_rustls::rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use tokio_rustls::rustls::{self, CertificateError, ClientConfig, DigitallySignedStruct, SignatureScheme};
use x509_cert::der::Decode;

use crate::rdp::cert_fingerprint;
use crate::SshError;

#[expect(clippy::large_enum_variant, reason = "made once per login and moved on at once")]
pub(crate) enum Upgrade<S> {
    Trusted { stream: TlsStream<S>, public_key: Vec<u8> },
    /// Not the pinned certificate. The handshake stopped there.
    Untrusted { fingerprint: String },
}

#[derive(Debug)]
struct Pinned {
    trusted: Option<String>,
    refused: Arc<Mutex<Option<String>>>,
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for Pinned {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _: &[CertificateDer<'_>],
        _: &ServerName<'_>,
        _: &[u8],
        _: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        let fingerprint = cert_fingerprint(end_entity);
        if self.trusted.as_deref() == Some(fingerprint.as_str()) {
            return Ok(ServerCertVerified::assertion());
        }
        *self.refused.lock().unwrap() = Some(fingerprint);
        Err(CertificateError::ApplicationVerificationFailure.into())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls12_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        verify_tls13_signature(message, cert, dss, &self.provider.signature_verification_algorithms)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider.signature_verification_algorithms.supported_schemes()
    }
}

fn tls_error(e: impl std::fmt::Display) -> SshError {
    SshError::Connect { msg: format!("RDP TLS: {e}") }
}

/// ring like the SSH side, so the app carries one crypto library.
#[expect(deprecated, reason = "rustls prefers aws-lc for post-quantum keys, which RDP servers don't have")]
fn provider() -> CryptoProvider {
    ring::default_provider()
}

pub(crate) async fn upgrade<S>(stream: S, host: &str, trusted: Option<&str>) -> Result<Upgrade<S>, SshError>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let provider = Arc::new(provider());
    let refused = Arc::new(Mutex::new(None));
    let verifier =
        Pinned { trusted: trusted.map(str::to_owned), refused: refused.clone(), provider: provider.clone() };
    let mut config = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(tls_error)?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(verifier))
        .with_no_client_auth();
    config.resumption = Resumption::disabled();
    let name = ServerName::try_from(host.to_owned()).map_err(tls_error)?;
    let handshake = async {
        let mut tls = tokio_rustls::TlsConnector::from(Arc::new(config)).connect(name, stream).await?;
        tls.flush().await?;
        Ok::<_, io::Error>(tls)
    }
    .await;
    if let Some(fingerprint) = refused.lock().unwrap().take() {
        return Ok(Upgrade::Untrusted { fingerprint });
    }
    let stream = handshake.map_err(tls_error)?;
    let public_key = stream
        .get_ref()
        .1
        .peer_certificates()
        .and_then(|certs| certs.first())
        .and_then(|der| x509_cert::Certificate::from_der(der).ok())
        .and_then(|cert| {
            cert.tbs_certificate().subject_public_key_info().subject_public_key.as_bytes().map(<[u8]>::to_vec)
        })
        .ok_or_else(|| SshError::Connect { msg: "RDP: no public key in the server certificate".into() })?;
    Ok(Upgrade::Trusted { stream, public_key })
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio_rustls::rustls::pki_types::PrivateKeyDer;
    use tokio_rustls::rustls::server::{ClientHello, ResolvesServerCert};
    use tokio_rustls::rustls::sign::CertifiedKey;
    use tokio_rustls::rustls::ServerConfig;

    /// Serves a certificate with any key, as a machine in the middle would.
    #[derive(Debug)]
    struct Serve(Arc<CertifiedKey>);

    impl ResolvesServerCert for Serve {
        fn resolve(&self, _: ClientHello<'_>) -> Option<Arc<CertifiedKey>> {
            Some(self.0.clone())
        }
    }

    type Tls = Result<Upgrade<tokio::io::DuplexStream>, SshError>;

    async fn run(
        cert: &CertificateDer<'static>,
        key: &rcgen::KeyPair,
        trusted: Option<&str>,
        version: &'static rustls::SupportedProtocolVersion,
    ) -> Tls {
        let provider = Arc::new(provider());
        let key = PrivateKeyDer::Pkcs8(key.serialize_der().into());
        let key = provider.key_provider.load_private_key(key).unwrap();
        let config = ServerConfig::builder_with_provider(provider)
            .with_protocol_versions(&[version])
            .unwrap()
            .with_no_client_auth()
            .with_cert_resolver(Arc::new(Serve(Arc::new(CertifiedKey::new(vec![cert.clone()], key)))));
        let (client, server) = tokio::io::duplex(64 * 1024);
        tokio::spawn(async move {
            let tls = tokio_rustls::TlsAcceptor::from(Arc::new(config)).accept(server).await;
            tokio::time::sleep(std::time::Duration::from_secs(5)).await;
            drop(tls);
        });
        upgrade(client, "192.168.1.5", trusted).await
    }

    #[tokio::test]
    async fn only_the_pinned_certificate_with_its_own_key_goes_on() {
        let own = rcgen::KeyPair::generate().unwrap();
        let other = rcgen::KeyPair::generate().unwrap();
        let cert = rcgen::CertificateParams::new(vec!["rdp".into()]).unwrap().self_signed(&own).unwrap();
        let cert = cert.der().clone();
        let pin = cert_fingerprint(&cert);
        for version in [&rustls::version::TLS12, &rustls::version::TLS13] {
            let good = run(&cert, &own, Some(&pin), version).await;
            assert!(matches!(good, Ok(Upgrade::Trusted { public_key, .. }) if !public_key.is_empty()));
            let new = run(&cert, &own, None, version).await;
            assert!(matches!(new, Ok(Upgrade::Untrusted { fingerprint }) if fingerprint == pin));
            let changed = run(&cert, &own, Some("other"), version).await;
            assert!(matches!(changed, Ok(Upgrade::Untrusted { .. })));
            // The right certificate, copied by someone without its key.
            assert!(run(&cert, &other, Some(&pin), version).await.is_err());
        }
    }
}
