use jni::objects::{JClass, JString};
use jni::sys::jlong;
use jni::JNIEnv;
use std::fs;
use std::path::{Path, PathBuf};

/// Iterative, symlink-safe directory sizing for app-owned cache locations.
/// It never follows symlinks and returns zero for unreadable entries.
fn directory_bytes(root: &Path) -> u64 {
    let mut pending = vec![root.to_path_buf()];
    let mut total = 0_u64;

    while let Some(path) = pending.pop() {
        let metadata = match fs::symlink_metadata(&path) {
            Ok(value) => value,
            Err(_) => continue,
        };
        let kind = metadata.file_type();

        if kind.is_symlink() {
            continue;
        }
        if kind.is_file() {
            total = total.saturating_add(metadata.len());
            continue;
        }
        if !kind.is_dir() {
            continue;
        }

        let entries = match fs::read_dir(&path) {
            Ok(value) => value,
            Err(_) => continue,
        };
        for entry in entries.flatten() {
            pending.push(entry.path());
        }
    }

    total
}

#[no_mangle]
pub extern "system" fn Java_dev_rustite_RustiteNative_directoryBytesNative(
    mut env: JNIEnv,
    _receiver: JClass,
    path: JString,
) -> jlong {
    let raw: String = match env.get_string(&path) {
        Ok(value) => value.into(),
        Err(_) => return 0,
    };
    if raw.is_empty() {
        return 0;
    }
    directory_bytes(&PathBuf::from(raw)).min(i64::MAX as u64) as jlong
}

#[cfg(test)]
mod tests {
    use super::directory_bytes;
    use std::fs;
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_root() -> PathBuf {
        let stamp = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        std::env::temp_dir().join(format!("rustite-native-test-{}-{stamp}", std::process::id()))
    }

    #[test]
    fn counts_regular_files_recursively() {
        let root = temp_root();
        fs::create_dir_all(root.join("nested")).unwrap();
        fs::write(root.join("a.bin"), [1_u8; 7]).unwrap();
        fs::write(root.join("nested").join("b.bin"), [2_u8; 11]).unwrap();

        assert_eq!(directory_bytes(&root), 18);
        fs::remove_dir_all(root).unwrap();
    }

    #[cfg(unix)]
    #[test]
    fn does_not_follow_symlinks() {
        use std::os::unix::fs::symlink;
        let root = temp_root();
        let outside = temp_root().with_extension("outside");
        fs::create_dir_all(&root).unwrap();
        fs::create_dir_all(&outside).unwrap();
        fs::write(outside.join("secret.bin"), [3_u8; 23]).unwrap();
        symlink(&outside, root.join("linked")).unwrap();

        assert_eq!(directory_bytes(&root), 0);
        fs::remove_dir_all(root).unwrap();
        fs::remove_dir_all(outside).unwrap();
    }
}
