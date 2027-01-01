//! What a passphrase keeps closed: backups and the key of the app lock. scrypt makes the key,
//! XChaCha20-Poly1305 seals with it.

use chacha20poly1305::aead::{Aead, KeyInit};
use chacha20poly1305::XChaCha20Poly1305;
use scrypt::{scrypt, Params};
use zeroize::Zeroizing;

use crate::SshError;

/// Bigger ones would only be there to fill the memory.
const MAX_N: u32 = 1 << 20;

#[derive(Debug, Clone, uniffi::Record)]
pub struct Sealed {
    pub salt: Vec<u8>,
    pub nonce: Vec<u8>,
    pub data: Vec<u8>,
    pub n: u32,
    pub r: u32,
    pub p: u32,
}

fn broken(msg: &str) -> SshError {
    SshError::InvalidKey { msg: msg.into() }
}

fn cipher(passphrase: &[u8], salt: &[u8], n: u32, r: u32, p: u32) -> Result<XChaCha20Poly1305, SshError> {
    if !n.is_power_of_two() || !(2..=MAX_N).contains(&n) || !(1..=16).contains(&r) || !(1..=4).contains(&p) {
        return Err(broken("bad scrypt numbers"));
    }
    let params = Params::new(n.trailing_zeros() as u8, r, p).map_err(|_| broken("bad scrypt numbers"))?;
    let mut key = Zeroizing::new([0u8; 32]);
    scrypt(passphrase, salt, &params, key.as_mut()).map_err(|_| broken("bad scrypt numbers"))?;
    XChaCha20Poly1305::new_from_slice(key.as_ref()).map_err(|_| broken("bad key"))
}

/// Closes `data` with a passphrase. Takes about a second on a tablet, so guessing is slow.
#[uniffi::export]
pub fn seal_with(passphrase: Vec<u8>, data: Vec<u8>, n: u32) -> Result<Sealed, SshError> {
    let (passphrase, data) = (Zeroizing::new(passphrase), Zeroizing::new(data));
    let (salt, nonce): ([u8; 16], [u8; 24]) = (rand::random(), rand::random());
    let (r, p) = (8, 1);
    let data = cipher(&passphrase, &salt, n, r, p)?
        .encrypt(&nonce.into(), data.as_slice())
        .map_err(|_| broken("could not seal"))?;
    Ok(Sealed { salt: salt.into(), nonce: nonce.into(), data, n, r, p })
}

/// Opens what `seal_with` closed. `BadPassphrase` when the passphrase is wrong or something was changed.
#[uniffi::export]
pub fn open_with(passphrase: Vec<u8>, sealed: Sealed) -> Result<Vec<u8>, SshError> {
    let passphrase = Zeroizing::new(passphrase);
    let nonce: [u8; 24] = sealed.nonce.as_slice().try_into().map_err(|_| broken("bad nonce"))?;
    cipher(&passphrase, &sealed.salt, sealed.n, sealed.r, sealed.p)?
        .decrypt(&nonce.into(), sealed.data.as_slice())
        .map_err(|_| SshError::BadPassphrase)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opens_only_with_the_same_words() {
        let sealed = seal_with(b"hunter22".to_vec(), b"hosts".to_vec(), 1 << 10).unwrap();
        assert_eq!(open_with(b"hunter22".to_vec(), sealed.clone()).unwrap(), b"hosts");
        assert!(matches!(open_with(b"hunter23".to_vec(), sealed.clone()), Err(SshError::BadPassphrase)));
        let mut changed = sealed.clone();
        changed.data[0] ^= 1;
        assert!(matches!(open_with(b"hunter22".to_vec(), changed), Err(SshError::BadPassphrase)));
        for n in [0, 3, 1 << 21] {
            assert!(matches!(open_with(b"x".to_vec(), Sealed { n, ..sealed.clone() }), Err(SshError::InvalidKey { .. })));
        }
    }

    /// Made by the @noble libraries, so that both agree on the form.
    #[test]
    fn opens_what_another_library_sealed() {
        let sealed = Sealed {
            salt: hex::decode(OLD_SALT).unwrap(),
            nonce: hex::decode(OLD_NONCE).unwrap(),
            data: hex::decode(OLD_BOX).unwrap(),
            n: 1 << 14, r: 8, p: 1,
        };
        assert_eq!(open_with("p\u{e4}ss1234".as_bytes().to_vec(), sealed).unwrap(), "Größe".as_bytes());
    }

    const OLD_SALT: &str = "07070707070707070707070707070707";
    const OLD_NONCE: &str = "000102030405060708090a0b0c0d0e0f1011121314151617";
    const OLD_BOX: &str = "23a286d763a8b136622b90d3778b4bcc21bdccd8653580";
}
