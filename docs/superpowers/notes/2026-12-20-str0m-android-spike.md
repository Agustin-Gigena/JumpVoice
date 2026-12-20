# Spike de `str0m` en Android físico (2026-12-20)

## Estado

**Validación en dispositivo Android: PENDIENTE.** No había ningún teléfono Android 10+
`arm64-v8a` conectado por USB en el entorno de ejecución, por lo que el binario no se
ejecutó ni se pudo emitir una decisión `GO`/`NO-GO` de hardware. El spike de host sí se
verificó y la API de `str0m` 0.26.0 es compatible con el ejemplo.

No se ejecutó `scripts/spike-str0m-android.sh` en dispositivo. Antes de dar por cerrado el
gate físico hay que:

1. Conectar un dispositivo Android 10+ `arm64-v8a` con depuración USB.
2. Ejecutar `bash scripts/spike-str0m-android.sh` (opcionalmente con `ANDROID_SERIAL`).
3. Comprobar que la salida es `str0m self-test passed`, sin `SIGILL`/`SIGSEGV`.
4. Comprobar con `file` y, si está disponible, `llvm-readelf -d` que el binario no depende
   de `libssl`/`libcrypto` del host.
5. Sustituir este estado por la decisión explícita `GO` o `NO-GO` con modelo, versión de
   Android/API, ABI y salida observada.

## Versión y features

- `str0m` estable publicada verificada: `0.26.0` (no existe `0.33.x` en el registro).
- Dependencia en `core/Cargo.toml`:
  `str0m = { version = "0.26", default-features = false, features = ["rust-crypto"] }`.
- `Cargo.lock` registra una sola versión de `str0m` (`0.26.0`).
- `cargo tree -p jumpvoice-core -e features` muestra `str0m feature "rust-crypto"` y
  `str0m-rust-crypto`; no se activa el feature `default` de `str0m` (`examples` /
  `aws-lc-rs` directo). Sin embargo, `str0m-rust-crypto 0.7.0` depende de `dimpl` con
  las features `rust-crypto` y `rcgen`, y `rcgen` habilita `aws-lc-rs`, por lo que
  `aws-lc-sys` se compila igualmente (observado en la compilación de host Linux). Hay
  que confirmar en el dispositivo Android que ese build nativo cruzado funciona.
- El ejemplo compila y ejecuta en host Linux con Rust 1.96.1.

## Comandos ejecutados en host

```bash
cargo search str0m --limit 5
cargo tree -p jumpvoice-core -e features | rg 'str0m|rust-crypto'
cargo run -p jumpvoice-core --example str0m_spike -- --self-test
```

## Salida del autotest de host

```text
str0m self-test passed
```

El autotest loopback de `core/examples/str0m_spike.rs` crea dos instancias `Rtc`, las une
por dos sockets UDP no bloqueantes en `127.0.0.1`, negocia un DataChannel
`spike-control` fiable y ordenado mediante cadenas SDP y transfiere `spike-ping` antes del
límite de 5 segundos.

## Decisión

- Host Linux: **GO** (autotest loopback verificado).
- Android 10+ físico: **PENDIENTE DE VALIDACIÓN**; no se reclama como aprobado. La
  implementación portable de las Tareas 2–8 se completó sobre la API verificada de
  `str0m` 0.26.0.
