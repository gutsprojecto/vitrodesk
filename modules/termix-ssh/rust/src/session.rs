use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use russh::client::{self, AuthResult, DisconnectReason, KeyboardInteractiveAuthResponse, Msg};
use russh::keys::{
    decode_secret_key, Certificate, HashAlg, PrivateKey, PrivateKeyWithHashAlg,
    PublicKeyOrCertificate,
};
use russh::{Channel, MethodKind, SshId};
use tokio::io::{AsyncRead, AsyncWrite};
use tokio_util::sync::CancellationToken;
use zeroize::Zeroize;

use crate::cancel::{cancellable, CancelToken};
use crate::{
    algorithms, proxy, ConnectConfig, DisconnectKind, HostKeyInfo, KbdPrompt, KbdRequest,
    NegotiatedAlgorithms, SessionCallbacks, SshError,
};

/// Remote forwards on this connection: the port the server listens on, mapped to where we send it.
pub(crate) type RemoteForwards = Arc<Mutex<HashMap<u32, RemoteTarget>>>;

#[derive(Clone)]
pub(crate) struct RemoteTarget {
    pub host: String,
    pub port: u16,
    pub stop: CancellationToken,
}

pub(crate) struct ClientHandler {
    cb: Arc<dyn SessionCallbacks>,
    host: String,
    port: u16,
    host_key: Arc<Mutex<Option<HostKeyInfo>>>,
    names: Arc<Mutex<Option<NegotiatedAlgorithms>>>,
    remote: RemoteForwards,
    closing: Arc<AtomicBool>,
    asking: Asking,
}

/// How many questions the user has open. The login clock stands still meanwhile.
#[derive(Clone, Default)]
struct Asking(Arc<AtomicUsize>);

impl Asking {
    async fn during<T>(&self, question: impl Future<Output = T>) -> T {
        struct Done<'a>(&'a AtomicUsize);
        impl Drop for Done<'_> {
            fn drop(&mut self) {
                self.0.fetch_sub(1, Ordering::SeqCst);
            }
        }
        self.0.fetch_add(1, Ordering::SeqCst);
        let _done = Done(&self.0);
        question.await
    }

    /// Ends once `limit` has passed without counting the time questions were open.
    async fn expire(&self, limit: Duration) {
        const TICK: Duration = Duration::from_millis(200);
        let mut left = limit;
        while !left.is_zero() {
            tokio::time::sleep(TICK.min(left)).await;
            if self.0.load(Ordering::SeqCst) == 0 {
                left = left.saturating_sub(TICK);
            }
        }
    }
}

fn host_key_info(host: &str, port: u16, key: &PublicKeyOrCertificate) -> HostKeyInfo {
    match key {
        PublicKeyOrCertificate::PublicKey { key, .. } => HostKeyInfo {
            host: host.into(),
            port,
            key_type: key.algorithm().to_string(),
            blob_hex: hex::encode(key.to_bytes().unwrap_or_default()),
            sha256: key.fingerprint(HashAlg::Sha256).to_string(),
            is_certificate: false,
            ca_sha256: None,
            principals: vec![],
        },
        PublicKeyOrCertificate::Certificate(cert) => {
            let inner = russh::keys::PublicKey::from(cert.public_key().clone());
            let ca = russh::keys::PublicKey::from(cert.signature_key().clone());
            HostKeyInfo {
                host: host.into(),
                port,
                key_type: cert.algorithm().to_certificate_type(),
                blob_hex: hex::encode(inner.to_bytes().unwrap_or_default()),
                sha256: inner.fingerprint(HashAlg::Sha256).to_string(),
                is_certificate: true,
                ca_sha256: Some(ca.fingerprint(HashAlg::Sha256).to_string()),
                principals: cert.valid_principals().to_vec(),
            }
        }
    }
}

impl client::Handler for ClientHandler {
    type Error = russh::Error;

    async fn auth_banner(
        &mut self,
        banner: &str,
        _session: &mut client::Session,
    ) -> Result<(), Self::Error> {
        self.cb.on_banner(banner.to_string());
        Ok(())
    }

    async fn check_server_key(
        &mut self,
        key: &PublicKeyOrCertificate,
    ) -> Result<bool, Self::Error> {
        let info = host_key_info(&self.host, self.port, key);
        *self.host_key.lock().unwrap() = Some(info.clone());
        Ok(self.asking.during(self.cb.verify_host_key(info)).await)
    }

    async fn kex_done(
        &mut self,
        _secret: Option<&[u8]>,
        names: &russh::Names,
        _session: &mut client::Session,
    ) -> Result<(), Self::Error> {
        *self.names.lock().unwrap() = Some(NegotiatedAlgorithms {
            kex: names.kex.as_ref().to_string(),
            host_key: names.key.to_string(),
            cipher: names.client_cipher.as_ref().to_string(),
            mac: names.client_mac.as_ref().to_string(),
        });
        Ok(())
    }

    async fn server_channel_open_forwarded_tcpip(
        &mut self,
        channel: Channel<Msg>,
        _connected_address: &str,
        connected_port: u32,
        _originator_address: &str,
        _originator_port: u32,
        reply: client::ChannelOpenHandle,
        _session: &mut client::Session,
    ) -> Result<(), Self::Error> {
        let target = self.remote.lock().unwrap().get(&connected_port).cloned();
        // Dropping `reply` rejects a port we never asked for.
        let Some(t) = target else { return Ok(()) };
        reply.accept().await;
        tokio::spawn(async move {
            let Ok(mut tcp) = tokio::net::TcpStream::connect((t.host.as_str(), t.port)).await else {
                return;
            };
            crate::no_sigpipe(&tcp);
            let mut stream = channel.into_stream();
            tokio::select! {
                _ = t.stop.cancelled() => {}
                _ = tokio::io::copy_bidirectional(&mut tcp, &mut stream) => {}
            }
        });
        Ok(())
    }

    async fn disconnected(
        &mut self,
        reason: DisconnectReason<Self::Error>,
    ) -> Result<(), Self::Error> {
        let local = self.closing.load(Ordering::SeqCst);
        match reason {
            DisconnectReason::ReceivedDisconnect(info) => {
                let kind = if local { DisconnectKind::Local } else { DisconnectKind::Server };
                self.cb.on_disconnect(kind, format!("server closed: {}", info.message));
                Ok(())
            }
            DisconnectReason::Error(e) => {
                let kind = match &e {
                    _ if local => DisconnectKind::Local,
                    russh::Error::KeepaliveTimeout | russh::Error::InactivityTimeout => {
                        DisconnectKind::Keepalive
                    }
                    _ => DisconnectKind::Network,
                };
                self.cb.on_disconnect(kind, e.to_string());
                Err(e)
            }
        }
    }
}

/// The login config, wiped from memory once the login is through.
pub(crate) struct Held(ConnectConfig);

impl Drop for Held {
    fn drop(&mut self) {
        let c = &mut self.0;
        for s in [&mut c.password, &mut c.private_key, &mut c.passphrase].into_iter().flatten() {
            s.zeroize();
        }
        for p in &mut c.proxies {
            if let Some(s) = p.password.as_mut() {
                s.zeroize();
            }
        }
    }
}

#[derive(uniffi::Object)]
pub struct Session {
    pub(crate) handle: client::Handle<ClientHandler>,
    host_key: HostKeyInfo,
    algorithms: Option<NegotiatedAlgorithms>,
    /// The jump host stays open as long as something goes through it.
    _parent: Option<Arc<Session>>,
    pub(crate) remote: RemoteForwards,
    closing: Arc<AtomicBool>,
}

fn client_config(cfg: &ConnectConfig) -> client::Config {
    let keepalive = (cfg.keepalive_interval_secs > 0)
        .then(|| Duration::from_secs(cfg.keepalive_interval_secs as u64));
    let mut config = client::Config::default();
    config.client_id = SshId::Standard("SSH-2.0-Termix".into());
    config.preferred = algorithms::preferred(cfg.allow_legacy_algorithms, cfg.known_key_type.as_deref());
    config.keepalive_interval = keepalive;
    config.keepalive_max = cfg.keepalive_count_max as usize;
    config.nodelay = true;
    config
}

pub(crate) fn load_key(text: &str, passphrase: Option<&str>) -> Result<PrivateKey, SshError> {
    match decode_secret_key(text, passphrase) {
        Ok(k) => Ok(k),
        Err(russh::keys::Error::KeyIsEncrypted) => Err(SshError::PassphraseRequired),
        Err(e) => {
            if passphrase.is_some()
                && matches!(decode_secret_key(text, None), Err(russh::keys::Error::KeyIsEncrypted))
            {
                Err(SshError::BadPassphrase)
            } else {
                Err(SshError::InvalidKey { msg: e.to_string() })
            }
        }
    }
}

fn names(methods: &russh::MethodSet) -> String {
    let list: Vec<&str> = methods.iter().map(<&str>::from).collect();
    if list.is_empty() { "none".into() } else { list.join(", ") }
}

/// RSA signature hashes to try, best first. SHA-1 only when the host allows old algorithms.
fn rsa_hashes(announced: Option<Option<HashAlg>>, legacy: bool) -> Vec<Option<HashAlg>> {
    match announced {
        Some(Some(hash)) => vec![Some(hash)],
        Some(None) if legacy => vec![None],
        // Said nothing, or only SHA-1: servers since 2016 take SHA-512 either way.
        None if legacy => vec![Some(HashAlg::Sha512), None],
        _ => vec![Some(HashAlg::Sha512)],
    }
}

/// Same order as ssh2 on the server: none, key, password, then keyboard-interactive.
async fn authenticate(
    handle: &mut client::Handle<ClientHandler>,
    cfg: &ConnectConfig,
    cb: &Arc<dyn SessionCallbacks>,
    asking: &Asking,
) -> Result<(), SshError> {
    let user = cfg.username.clone();
    let mut methods = match handle.authenticate_none(&user).await? {
        AuthResult::Success => return Ok(()),
        AuthResult::Failure { remaining_methods, .. } => remaining_methods,
    };
    let mut tried = false;
    let mut last = String::from("no methods left");

    if let Some(text) = cfg.private_key.as_deref().filter(|k| !k.trim().is_empty()) {
        // Parse first so a passphrase problem shows even when the server would refuse keys.
        let key = load_key(text, cfg.passphrase.as_deref())?;
        if methods.contains(&MethodKind::PublicKey) {
            tried = true;
            let hashes = if key.algorithm().is_rsa() {
                rsa_hashes(handle.best_supported_rsa_hash().await?, cfg.allow_legacy_algorithms)
            } else {
                vec![None]
            };
            let key = Arc::new(key);
            if let Some(cert_text) = cfg.certificate.as_deref().filter(|c| !c.trim().is_empty()) {
                let cert = Certificate::from_openssh(cert_text.trim())
                    .map_err(|e| SshError::InvalidKey { msg: e.to_string() })?;
                // Like core's applyCertificateAuth, a certificate login stops here.
                for hash in hashes {
                    let key = PrivateKeyWithHashAlg::new(key.clone(), hash);
                    if let AuthResult::Success =
                        handle.authenticate_openssh_cert(&user, key, cert.clone()).await?
                    {
                        return Ok(());
                    }
                }
                return Err(SshError::Auth { msg: "certificate refused".into() });
            }
            for hash in hashes {
                let key = PrivateKeyWithHashAlg::new(key.clone(), hash);
                match handle.authenticate_publickey(&user, key).await? {
                    AuthResult::Success => return Ok(()),
                    AuthResult::Failure { remaining_methods, partial_success } => {
                        last = format!("key refused, server allows {}", names(&remaining_methods));
                        methods = remaining_methods;
                        // The key was right and the server wants a second step.
                        if partial_success || !methods.contains(&MethodKind::PublicKey) {
                            break;
                        }
                    }
                }
            }
        }
    }

    if let Some(pw) = cfg.password.as_deref().filter(|p| !p.is_empty())
        && !cfg.force_keyboard_interactive && methods.contains(&MethodKind::Password) {
            tried = true;
            match handle.authenticate_password(&user, pw).await? {
                AuthResult::Success => return Ok(()),
                AuthResult::Failure { remaining_methods, .. } => {
                    last = format!("password refused, server allows {}", names(&remaining_methods));
                    methods = remaining_methods;
                }
            }
        }

    if cfg.try_keyboard && methods.contains(&MethodKind::KeyboardInteractive) {
        return keyboard_interactive(handle, &user, cb, asking).await;
    }
    if tried {
        Err(SshError::Auth { msg: last })
    } else {
        Err(SshError::AuthMethodNotAvailable { msg: format!("server allows {}", names(&methods)) })
    }
}

// Every round goes to the app, which knows TOTP, push and saved passwords.
async fn keyboard_interactive(
    handle: &mut client::Handle<ClientHandler>,
    user: &str,
    cb: &Arc<dyn SessionCallbacks>,
    asking: &Asking,
) -> Result<(), SshError> {
    let mut round = 0u32;
    let mut reply = handle.authenticate_keyboard_interactive_start(user, None).await?;
    loop {
        match reply {
            KeyboardInteractiveAuthResponse::Success => return Ok(()),
            KeyboardInteractiveAuthResponse::Failure { .. } => {
                return Err(SshError::Auth { msg: "keyboard-interactive refused".into() });
            }
            KeyboardInteractiveAuthResponse::InfoRequest { name, instructions, prompts } => {
                let answers = if prompts.is_empty() {
                    vec![]
                } else {
                    let req = KbdRequest {
                        name,
                        instructions,
                        prompts: prompts
                            .into_iter()
                            .map(|p| KbdPrompt { prompt: p.prompt, echo: p.echo })
                            .collect(),
                        round,
                    };
                    round += 1;
                    asking.during(cb.keyboard_interactive(req)).await.ok_or(SshError::AuthCancelled)?
                };
                reply = handle.authenticate_keyboard_interactive_respond(answers).await?;
            }
        }
    }
}

async fn handshake<S>(
    stream: S,
    cfg: Held,
    cb: Arc<dyn SessionCallbacks>,
    parent: Option<Arc<Session>>,
    asking: Asking,
) -> Result<Arc<Session>, SshError>
where
    S: AsyncRead + AsyncWrite + Unpin + Send + 'static,
{
    let host_key = Arc::new(Mutex::new(None));
    let names = Arc::new(Mutex::new(None));
    let remote: RemoteForwards = Default::default();
    let closing = Arc::new(AtomicBool::new(false));
    let handler = ClientHandler {
        cb: cb.clone(),
        host: cfg.0.host.clone(),
        port: cfg.0.port,
        host_key: host_key.clone(),
        names: names.clone(),
        remote: remote.clone(),
        closing: closing.clone(),
        asking: asking.clone(),
    };
    let mut handle =
        match client::connect_stream(Arc::new(client_config(&cfg.0)), stream, handler).await {
            Ok(h) => h,
            Err(russh::Error::UnknownKey) => return Err(SshError::HostKeyRejected),
            Err(e) => {
                if host_key.lock().unwrap().is_some() && names.lock().unwrap().is_none() {
                    return Err(SshError::HostKeyRejected);
                }
                return Err(SshError::Connect { msg: e.to_string() });
            }
        };
    authenticate(&mut handle, &cfg.0, &cb, &asking).await?;
    let host_key = host_key.lock().unwrap().clone().ok_or(SshError::HostKeyRejected)?;
    let algorithms = names.lock().unwrap().clone();
    Ok(Arc::new(Session { handle, host_key, algorithms, _parent: parent, remote, closing }))
}

async fn open(
    cfg: Held,
    cb: Arc<dyn SessionCallbacks>,
    parent: Option<Arc<Session>>,
) -> Result<Arc<Session>, SshError> {
    let c = &cfg.0;
    let timeout = Duration::from_secs(c.connect_timeout_secs.max(1) as u64);
    let login = timeout * 4;
    let timed_out = |what: &str| SshError::Connect { msg: format!("{what} timed out") };
    let asking = Asking::default();
    match parent.clone() {
        Some(p) => {
            if p.handle.is_closed() {
                return Err(SshError::Disconnected);
            }
            let channel = tokio::time::timeout(
                timeout,
                p.handle.channel_open_direct_tcpip(c.host.clone(), c.port as u32, "127.0.0.1", 0),
            )
            .await
            .map_err(|_| timed_out("jump host channel"))??;
            tokio::select! {
                r = handshake(channel.into_stream(), cfg, cb, parent, asking.clone()) => r,
                _ = asking.expire(login) => Err(timed_out("login")),
            }
        }
        None => {
            proxy::knock(&c.host, &c.port_knock).await;
            let tcp = tokio::time::timeout(timeout, proxy::dial(&c.host, c.port, &c.proxies))
                .await
                .map_err(|_| timed_out("connect"))??;
            tokio::select! {
                r = handshake(tcp, cfg, cb, None, asking.clone()) => r,
                _ = asking.expire(login) => Err(timed_out("login")),
            }
        }
    }
}

/// Opens a connection (knocking and through proxies when set) and logs in.
#[uniffi::export(async_runtime = "tokio")]
pub async fn connect(
    config: ConnectConfig,
    callbacks: Arc<dyn SessionCallbacks>,
    cancel: Option<Arc<CancelToken>>,
) -> Result<Arc<Session>, SshError> {
    cancellable(cancel.as_deref(), open(Held(config), callbacks, None)).await
}

#[uniffi::export(async_runtime = "tokio")]
impl Session {
    pub fn host_key(&self) -> HostKeyInfo {
        self.host_key.clone()
    }

    pub fn algorithms(&self) -> Option<NegotiatedAlgorithms> {
        self.algorithms.clone()
    }

    pub fn is_closed(&self) -> bool {
        self.handle.is_closed()
    }

    /// Logs in to another host through this one (a jump host hop).
    pub async fn connect_via(
        self: Arc<Self>,
        config: ConnectConfig,
        callbacks: Arc<dyn SessionCallbacks>,
        cancel: Option<Arc<CancelToken>>,
    ) -> Result<Arc<Session>, SshError> {
        cancellable(cancel.as_deref(), open(Held(config), callbacks, Some(self))).await
    }

    pub async fn disconnect(&self) -> Result<(), SshError> {
        self.closing.store(true, Ordering::SeqCst);
        for t in self.remote.lock().unwrap().drain() {
            t.1.stop.cancel();
        }
        if !self.handle.is_closed() {
            self.handle.disconnect(russh::Disconnect::ByApplication, "bye", "en").await?;
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha1_signatures_need_the_legacy_switch() {
        let (sha256, sha512) = (Some(HashAlg::Sha256), Some(HashAlg::Sha512));
        assert_eq!(rsa_hashes(Some(sha256), true), [sha256]);
        assert_eq!(rsa_hashes(None, false), [sha512]);
        assert_eq!(rsa_hashes(Some(None), false), [sha512]);
        assert_eq!(rsa_hashes(None, true), [sha512, None]);
        assert_eq!(rsa_hashes(Some(None), true), [None]);
    }

    #[tokio::test(start_paused = true)]
    async fn login_clock_stops_while_the_user_is_asked() {
        let asking = Asking::default();
        let begin = tokio::time::Instant::now();
        tokio::join!(
            asking.during(tokio::time::sleep(Duration::from_secs(120))),
            asking.expire(Duration::from_secs(60)),
        );
        let took = begin.elapsed();
        assert!(took >= Duration::from_secs(179) && took < Duration::from_secs(182), "{took:?}");
    }
}
