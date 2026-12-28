# Experimental native terrain compute — ABI 1

Dependency-free Rust `cdylib`, not included in the default Maven reactor/runtime.
Minimum Rust 1.85 (edition 2024); tested with Rust/Cargo 1.90.0 on Linux x86_64.

```sh
cargo test --locked --offline
cargo build --release --locked --offline
sha256sum target/release/libmeteor_compute_rust.so
```

On Windows the file is `meteor_compute_rust.dll`, on macOS
`libmeteor_compute_rust.dylib`. Those platforms still need actual build/load tests.
The digest identifies a trusted operator-provided binary; do not trust an arbitrary
binary simply because it has a digest. The Java adapter stages the verified bytes,
checks ABI version and requires explicit native-access permission. It never searches
system paths or auto-installs executables.

`meteor_compute.h` defines the C-facing signatures. Coordinates are native-endian
signed i32 X,Z pairs; result is one i32 per coordinate. Both buffers are owned by
the caller and must be allocated, aligned and valid for the entire call. Max 16,384
points; status 0 success, 1 invalid parameters, 2 buffer shape/pointer check, 3 caught
panic. Validate expected count and discard all output after failure.
FFM is not a sandbox: native code can access the process and a corrupt caller can still
cause undefined behavior. No JNI, native thread retention, callback or cross-call pointer.

Integer lattice hashing (SplitMix finalizer) plus bilinear interpolation with
nonnegative offset arithmetic gives deterministic reference heights across signed
coordinates (including negative chunk edges). This is a terrain **sampling primitive**,
not a Minecraft world/chunk/structure/biome engine, and is not cryptographic randomness.
See `docs/Gameplay-and-World-Generation.md` for test commands, runtime ownership and limits.
