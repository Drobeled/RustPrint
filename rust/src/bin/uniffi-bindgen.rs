use camino::Utf8PathBuf;
use uniffi_bindgen::bindings::KotlinBindingGenerator;
use uniffi_bindgen::library_mode::generate_bindings;
use uniffi_bindgen::EmptyCrateConfigSupplier;

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 3 {
        eprintln!("Usage: uniffi-bindgen <library_path> <out_dir> [config_path]");
        std::process::exit(1);
    }

    let library_path = Utf8PathBuf::from(&args[1]);
    let out_dir = Utf8PathBuf::from(&args[2]);
    let config_path = args.get(3).map(Utf8PathBuf::from);

    generate_bindings(
        &library_path,
        None,
        &KotlinBindingGenerator,
        &EmptyCrateConfigSupplier,
        config_path.as_deref(),
        &out_dir,
        false,
    )
    .expect("Failed to generate UniFFI Kotlin bindings");

    println!("Generated UniFFI Kotlin bindings in {out_dir}");
}
