use std::borrow::Cow;

use russh::keys::{Algorithm, EcdsaCurve, HashAlg};
use russh::{cipher, kex, mac, Preferred};

// Same lists as core's buildSSHAlgorithms in src/backend/utils/ssh-algorithms.ts.
const KEX: &[kex::Name] = &[
    kex::MLKEM768X25519_SHA256,
    kex::CURVE25519,
    kex::CURVE25519_PRE_RFC_8731,
    kex::ECDH_SHA2_NISTP521,
    kex::ECDH_SHA2_NISTP384,
    kex::ECDH_SHA2_NISTP256,
    kex::DH_GEX_SHA256,
    kex::DH_G18_SHA512,
    kex::DH_G17_SHA512,
    kex::DH_G16_SHA512,
    kex::DH_G15_SHA512,
    kex::DH_G14_SHA256,
    kex::EXTENSION_SUPPORT_AS_CLIENT,
    kex::EXTENSION_OPENSSH_STRICT_KEX_AS_CLIENT,
];

const KEX_LEGACY: &[kex::Name] = &[kex::DH_G14_SHA1, kex::DH_GEX_SHA1, kex::DH_G1_SHA1];

const CIPHERS: &[cipher::Name] = &[
    cipher::CHACHA20_POLY1305,
    cipher::AES_256_GCM,
    cipher::AES_128_GCM,
    cipher::AES_256_CTR,
    cipher::AES_192_CTR,
    cipher::AES_128_CTR,
    cipher::AES_256_CBC,
    cipher::AES_192_CBC,
    cipher::AES_128_CBC,
];

const CIPHERS_LEGACY: &[cipher::Name] = &[cipher::TRIPLE_DES_CBC];

const MACS: &[mac::Name] = &[
    mac::HMAC_SHA512_ETM,
    mac::HMAC_SHA256_ETM,
    mac::HMAC_SHA512,
    mac::HMAC_SHA256,
];

const MACS_LEGACY: &[mac::Name] = &[mac::HMAC_SHA1_ETM, mac::HMAC_SHA1];

/// The kind of key already trusted comes first. Else a server that got one more kind would offer that,
/// and it would look like a changed key.
fn host_keys(legacy: bool, known: Option<&str>) -> Vec<Algorithm> {
    let mut keys = vec![
        Algorithm::Ed25519,
        Algorithm::Ecdsa { curve: EcdsaCurve::NistP521 },
        Algorithm::Ecdsa { curve: EcdsaCurve::NistP384 },
        Algorithm::Ecdsa { curve: EcdsaCurve::NistP256 },
        Algorithm::Rsa { hash: Some(HashAlg::Sha512) },
        Algorithm::Rsa { hash: Some(HashAlg::Sha256) },
    ];
    if legacy {
        keys.push(Algorithm::Rsa { hash: None });
    }
    if let Some(known) = known {
        // By the name in the key itself, which is "ssh-rsa" for every RSA signature.
        keys.sort_by_key(|k| if matches!(k, Algorithm::Rsa { .. }) { !known.starts_with("ssh-rsa") && !known.starts_with("rsa-") } else { k.as_str() != known });
    }
    keys
}

/// Lets a server prove itself with a host certificate; the app decides trust. They go before all plain
/// keys, so a server that is trusted by its plain key is not asked for one: it would look like a changed key.
fn host_certificates(known: Option<&str>) -> Vec<Algorithm> {
    if known.is_some_and(|k| !k.contains("-cert-")) {
        return vec![];
    }
    vec![
        Algorithm::Ed25519,
        Algorithm::Ecdsa { curve: EcdsaCurve::NistP256 },
        Algorithm::Rsa { hash: Some(HashAlg::Sha512) },
    ]
}

fn pick<T: Clone>(base: &[T], extra: &[T], legacy: bool) -> Vec<T> {
    let mut v = base.to_vec();
    if legacy {
        v.extend_from_slice(extra);
    }
    v
}

pub fn preferred(legacy: bool, known: Option<&str>) -> Preferred {
    Preferred {
        kex: Cow::Owned(pick(KEX, KEX_LEGACY, legacy)),
        key: Cow::Owned(host_keys(legacy, known)),
        host_key_certificates: Cow::Owned(host_certificates(known)),
        cipher: Cow::Owned(pick(CIPHERS, CIPHERS_LEGACY, legacy)),
        mac: Cow::Owned(pick(MACS, MACS_LEGACY, legacy)),
        compression: Preferred::DEFAULT.compression,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_trusted_kind_of_key_comes_first() {
        let first = |known| host_keys(false, known)[0].to_string();
        assert_eq!(first(None), "ssh-ed25519");
        assert_eq!(first(Some("something-new")), "ssh-ed25519");
        assert_eq!(first(Some("ecdsa-sha2-nistp256")), "ecdsa-sha2-nistp256");
        assert_eq!(first(Some("ssh-rsa")), "rsa-sha2-512");
        assert_eq!(host_keys(false, Some("ssh-rsa")).len(), host_keys(false, None).len());
        assert!(host_certificates(Some("ssh-ed25519")).is_empty());
        assert_eq!(host_certificates(None).len(), 3);
        assert_eq!(host_certificates(Some("ssh-ed25519-cert-v01@openssh.com")).len(), 3);
    }
}
