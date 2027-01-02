# wasm3

[wasm3](https://github.com/wasm3/wasm3), an interpreter for WebAssembly, under the MIT License ([LICENSE](LICENSE)): its
`source/` at commit `ac3c1dd1386e83be7de548211efd02805eb1dcee` (v0.9.1-beta.1), without what the apps don't use (WASI, the
tracing, the hosts). It runs the FM-1's pages of other releases than the app's own ([../wasm](../wasm)).

One line is changed, [spool.patch](spool.patch), which is applied here already: Apple's clang for Android knows
`preserve_none` and then refuses it. The settings it's built with are in [../build.py](../build.py) (`WASM3_FLAGS`).

For a newer one: its `source/` over these files, `git apply spool.patch`, then `tests/mirror/run.py` (both editions) and the
app's tests.
