fn main() {
    let source_root = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("native/argon2");
    let source_dir = source_root.join("src");

    cc::Build::new()
        .files([
            source_dir.join("argon2.c"),
            source_dir.join("core.c"),
            source_dir.join("encoding.c"),
            source_dir.join("ref.c"),
            source_dir.join("thread.c"),
            source_dir.join("blake2/blake2b.c"),
        ])
        .include(source_root.join("include"))
        .include(&source_dir)
        .flag_if_supported("-std=c89")
        .flag_if_supported("-O3")
        .flag_if_supported("-pthread")
        .define("A2_VISCTL", Some("1"))
        .compile("monica_argon2_ref");

    println!("cargo:rerun-if-changed=native/argon2");
}
