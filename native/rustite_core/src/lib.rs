use jni::objects::{JClass, JString};
use jni::sys::jlong;
use jni::{Env, EnvUnowned};
use std::fs;
use std::path::{Path, PathBuf};

fn directory_bytes(root: &Path) -> u64 {
    let mut pending = vec![root.to_path_buf()];
    let mut total = 0_u64;
    while let Some(path) = pending.pop() {
        let metadata = match fs::symlink_metadata(&path) { Ok(v) => v, Err(_) => continue };
        let kind = metadata.file_type();
        if kind.is_symlink() { continue; }
        if kind.is_file() { total = total.saturating_add(metadata.len()); continue; }
        if !kind.is_dir() { continue; }
        if let Ok(entries) = fs::read_dir(&path) {
            for entry in entries.flatten() { pending.push(entry.path()); }
        }
    }
    total
}

/// Delete children of an app-owned directory, never following symlinks.
/// The root directory is retained. Returns bytes successfully removed.
fn delete_children(directory: &Path) -> u64 {
    match fs::symlink_metadata(directory) {
        Ok(m) if m.file_type().is_dir() => {},
        _ => return 0,
    }
    let entries = match fs::read_dir(directory) { Ok(v) => v, Err(_) => return 0 };
    let mut reclaimed = 0_u64;
    for entry in entries.flatten() {
        let path = entry.path();
        let child = match fs::symlink_metadata(&path) { Ok(v) => v, Err(_) => continue };
        let kind = child.file_type();
        if kind.is_symlink() || kind.is_file() {
            if fs::remove_file(&path).is_ok() && kind.is_file() {
                reclaimed = reclaimed.saturating_add(child.len());
            }
        } else if kind.is_dir() {
            reclaimed = reclaimed.saturating_add(delete_children(&path));
            let _ = fs::remove_dir(&path);
        }
    }
    reclaimed
}

fn clean_if_over_budget(first: &Path, second: Option<&Path>, limit: u64) -> u64 {
    let mut total = directory_bytes(first);
    if let Some(path) = second { total = total.saturating_add(directory_bytes(path)); }
    if total <= limit { return 0; }
    let mut reclaimed = delete_children(first);
    if let Some(path) = second { reclaimed = reclaimed.saturating_add(delete_children(path)); }
    reclaimed
}

fn java_path(env: &mut Env<'_>, value: &JString<'_>) -> Option<PathBuf> {
    let raw: String = env.get_string(value).ok()?.into();
    if raw.is_empty() { None } else { Some(PathBuf::from(raw)) }
}

#[no_mangle]
pub extern "system" fn Java_dev_rustite_RustiteNative_directoryBytesNative<'local>(
    mut unowned_env: EnvUnowned<'local>, _receiver: JClass<'local>, path: JString<'local>,
) -> jlong {
    unowned_env.with_env(|env| -> jni::errors::Result<jlong> {
        let raw: String = match env.get_string(&path) {
            Ok(value) => value.into(),
            Err(_) => return Ok(0),
        };
        if raw.is_empty() { return Ok(0); }
        Ok(directory_bytes(&PathBuf::from(raw)).min(i64::MAX as u64) as jlong)
    }).resolve::<jni::errors::LogErrorAndDefault>()
}

#[no_mangle]
pub extern "system" fn Java_dev_rustite_RustiteNative_cleanDirectoriesIfOverBudgetNative<'local>(
    mut unowned_env: EnvUnowned<'local>, _receiver: JClass<'local>,
    first_path: JString<'local>, second_path: JString<'local>, limit_bytes: jlong,
) -> jlong {
    unowned_env.with_env(|env| -> jni::errors::Result<jlong> {
        if limit_bytes < 0 { return Ok(0); }
        let first = match java_path(env, &first_path) { Some(v) => v, None => return Ok(0) };
        let second = java_path(env, &second_path);
        Ok(clean_if_over_budget(&first, second.as_deref(), limit_bytes as u64)
            .min(i64::MAX as u64) as jlong)
    }).resolve::<jni::errors::LogErrorAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::{clean_if_over_budget, directory_bytes};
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
        assert_eq!(directory_bytes(&root), 18);
        fs::remove_dir_all(root).unwrap();
    }
    #[test]
    fn cleans_only_when_combined_budget_is_exceeded() {
        let first = temp_root();
        let second = temp_root().with_extension("second");
        fs::create_dir_all(&first).unwrap();
        fs::create_dir_all(&second).unwrap();
        fs::write(first.join("a.bin"), [1_u8; 7]).unwrap();
        fs::write(second.join("b.bin"), [2_u8; 11]).unwrap();
        assert_eq!(clean_if_over_budget(&first, Some(&second), 18), 0);
        assert_eq!(directory_bytes(&first) + directory_bytes(&second), 18);
        assert_eq!(clean_if_over_budget(&first, Some(&second), 17), 18);
        assert_eq!(directory_bytes(&first) + directory_bytes(&second), 0);
        assert!(first.is_dir() && second.is_dir());
        fs::remove_dir_all(first).unwrap();
        fs::remove_dir_all(second).unwrap();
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
        assert_eq!(directory_bytes(&root), 1);
        assert_eq!(clean_if_over_budget(&root, None, 0), 1);
        assert!(outside.join("secret.bin").exists());
        assert!(!root.join("linked").exists());
        assert!(root.is_dir());
        fs::remove_dir_all(root).unwrap();
        fs::remove_dir_all(outside).unwrap();
    }
}
