fn main() {
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("android") {
        // Oboe is C++; append the static C++ runtime after all crate libraries so its
        // symbols resolve in the final Android cdylib without packaging libc++_shared.so.
        println!("cargo:rustc-link-arg=-lc++_static");
        println!("cargo:rustc-link-arg=-lc++abi");
    }
}
