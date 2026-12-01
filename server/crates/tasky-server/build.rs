//! With the `web` feature, embeds the built web client (`web/dist`, or `TASKY_WEB_DIST`) into
//! the binary: generates `$OUT_DIR/web_assets.rs` with one `include_bytes!` per file.

use std::{env, fs, path::Path, path::PathBuf};

fn main() {
    println!("cargo:rerun-if-changed=build.rs");
    println!("cargo:rerun-if-env-changed=TASKY_WEB_DIST");
    if env::var_os("CARGO_FEATURE_WEB").is_none() {
        return;
    }
    let dist = env::var_os("TASKY_WEB_DIST")
        .map(PathBuf::from)
        .unwrap_or_else(|| {
            Path::new(&env::var("CARGO_MANIFEST_DIR").unwrap()).join("../../../web/dist")
        });
    let dist = dist.canonicalize().unwrap_or(dist);
    if !dist.join("index.html").is_file() {
        panic!(
            "the `web` feature embeds the web client, but {} has no index.html. \
             Build it first: cd web && npm ci && npm run build (or set TASKY_WEB_DIST).",
            dist.display()
        );
    }
    println!("cargo:rerun-if-changed={}", dist.display());

    let mut files = Vec::new();
    collect(&dist, &dist, &mut files);
    files.sort();
    let mut out = String::from("pub static ASSETS: &[(&str, &[u8])] = &[\n");
    for (rel, abs) in files {
        out.push_str(&format!("    ({rel:?}, include_bytes!({abs:?})),\n"));
    }
    out.push_str("];\n");
    let dest = Path::new(&env::var("OUT_DIR").unwrap()).join("web_assets.rs");
    fs::write(dest, out).unwrap();
}

fn collect(root: &Path, dir: &Path, out: &mut Vec<(String, String)>) {
    for entry in fs::read_dir(dir).unwrap() {
        let path = entry.unwrap().path();
        if path.is_dir() {
            collect(root, &path, out);
        } else {
            let rel = path.strip_prefix(root).unwrap();
            let rel = rel
                .components()
                .map(|c| c.as_os_str().to_string_lossy())
                .collect::<Vec<_>>()
                .join("/");
            out.push((rel, path.to_string_lossy().into_owned()));
        }
    }
}
