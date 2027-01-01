# termix-ssh

The engine of the app: a Rust core on [russh](https://github.com/warp-tech/russh) and
[russh-sftp](https://github.com/AspectUnk/russh-sftp), reached from Kotlin through
[UniFFI](https://github.com/mozilla/uniffi-rs). It comes from
[Termix Mobile](https://github.com/Termix-SSH/Mobile) (see LICENSE) and is developed on its own here.

## What it does

- Login: `none`, key, password, keyboard-interactive and OpenSSH certificates. Keys can be OpenSSH, PEM,
  PKCS8 or PuTTY PPK. The login data is wiped as soon as the login is through.
- Host key check before the login. The kind of key that is trusted already is asked for first.
- Proxies (SOCKS4, SOCKS5, HTTP CONNECT, in a row), port knocking, jump hosts, keepalive.
- Shell, commands with a time limit and an output cap, and streamed commands. Shell output goes straight
  into the terminal through `termix-pipe`; when that falls behind, the server is slowed down.
- SFTP. An existing file is swapped in whole, so a full disk or a dropped connection never leaves half of it.
- Local, remote and dynamic forwards.
- Old algorithms only with `allowLegacyAlgorithms`.
- Telnet, VNC (RFB 3.3 to 3.8) and RDP ([IronRDP](https://github.com/Devolutions/IronRDP)), each a cargo
  feature. The app is built without `rdp` for now, which saves about 4 MB for each kind of processor.

## Layout

| Path           | What                                              |
| -------------- | ------------------------------------------------- |
| `rust/`        | The crate `termix_ssh_core` and its tests         |
| `bindgen/`     | Makes the Kotlin bindings, which are committed    |
| `android/`     | The Android module; `uniffi/` is generated        |
| `test-server/` | OpenSSH servers in Docker that the tests run with |

## Build

The library is not in git. Bindings and library belong together: after a change in `rust/` make both.

```sh
scripts/gen-bindings.sh
ANDROID_NDK_HOME=… scripts/build-android.sh   # needs cargo-ndk
```

## Tests

```sh
docker compose -f test-server/compose.yml up -d --build
cd rust && SSH_TEST_DOCKER=1 cargo test --release
```
