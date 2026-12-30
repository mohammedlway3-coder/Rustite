use jni::objects::{JClass, JString};
use jni::sys::jlong;
use jni::EnvUnowned;
use std::fs;
use std::path::{Path, PathBuf};

fn directory_bytes(root: &Path) -> std::io::Result<u64> {
    let mut pending = vec![root.to_path_buf()];
    let mut total = 0_u64;
    while let Some(path) = pending.pop() {
        let metadata = match fs::symlink_metadata(&path) {
            Ok(value) => value,
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {
                if path == root { return Ok(0); }
                continue;
            }
            Err(error) => return Err(error),
        };
        let kind = metadata.file_type();
        if kind.is_symlink() { continue; }
        if kind.is_file() {
            total = total.saturating_add(metadata.len());
            continue;
        }
        if !kind.is_dir() { continue; }
        for entry in fs::read_dir(&path)? {
            pending.push(entry?.path());
        }
    }
    Ok(total)
}

#[no_mangle]
pub extern "system" fn Java_dev_rustite_RustiteNative_directoryBytesNative<'local>(
    mut unowned_env: EnvUnowned<'local>, _receiver: JClass<'local>, path: JString<'local>,
) -> jlong {
    unowned_env.with_env(|env| -> jni::errors::Result<jlong> {
        let raw = match path.try_to_string(env) {
            Ok(value) => value,
            Err(_) => return Ok(-1),
        };
        if raw.is_empty() { return Ok(0); }
        match directory_bytes(&PathBuf::from(raw)) {
            Ok(bytes) => Ok(bytes.min(i64::MAX as u64) as jlong),
            Err(_) => Ok(-1),
        }
    }).resolve::<jni::errors::LogErrorAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::directory_bytes;
    use std::fs;
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};
    fn temp_root() -> PathBuf {
        let stamp = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos();
        std::env::temp_dir().join(format!("rustite-native-test-{}-{stamp}", std::process::id()))
    }
    #[test]
    fn counts_regular_files_recursively() {
        let root = temp_root();
        fs::create_dir_all(root.join("nested")).unwrap();
        fs::write(root.join("a.bin"), [1_u8; 7]).unwrap();
        fs::write(root.join("nested").join("b.bin"), [2_u8; 11]).unwrap();
        assert_eq!(directory_bytes(&root).unwrap(), 18);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn missing_root_is_zero_bytes() {
        let root = temp_root();
        assert_eq!(directory_bytes(&root).unwrap(), 0);
    }

    #[cfg(unix)]
    #[test]
    fn does_not_follow_or_delete_symlink_targets() {
        use std::os::unix::fs::symlink;
        let root = temp_root();
        let outside = temp_root().with_extension("outside");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(outside.join("secret.bin"), [3_u8; 23]).unwrap();
        fs::write(root.join("owned.bin"), [4_u8; 1]).unwrap();
        symlink(&outside, root.join("linked")).unwrap();
        assert_eq!(directory_bytes(&root).unwrap(), 1);
        assert!(outside.join("secret.bin").exists());
        assert!(root.join("linked").exists());
        assert!(root.is_dir());
        fs::remove_dir_all(root).unwrap();
        fs::remove_dir_all(outside).unwrap();
    }
}
