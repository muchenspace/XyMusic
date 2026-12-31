use keyring::{Entry, Error as KeyringError};

const SERVICE_NAME: &str = "com.xymusic.desktop";

fn validate_key(key: &str) -> Result<&str, String> {
    let key = key.trim();
    if key.is_empty() || key.len() > 128 {
        return Err("credential key must contain 1 to 128 characters".into());
    }
    Ok(key)
}

fn entry(key: &str) -> Result<Entry, String> {
    Entry::new(SERVICE_NAME, validate_key(key)?).map_err(|error| error.to_string())
}

fn read_credential_sync(key: &str) -> Result<Option<String>, String> {
    match entry(key)?.get_password() {
        Ok(value) => Ok(Some(value)),
        Err(KeyringError::NoEntry) => Ok(None),
        Err(error) => Err(error.to_string()),
    }
}

fn write_credential_sync(key: &str, value: &str) -> Result<(), String> {
    // Windows CredWriteW enforces CRED_MAX_CREDENTIAL_BLOB_SIZE = 2560 bytes in UTF-16LE.
    if value.encode_utf16().count() * 2 > 2560 {
        return Err("credential payload exceeds 2560 UTF-16 bytes".into());
    }
    entry(key)?
        .set_password(value)
        .map_err(|error| error.to_string())
}

fn delete_credential_sync(key: &str) -> Result<(), String> {
    match entry(key)?.delete_credential() {
        Ok(()) | Err(KeyringError::NoEntry) => Ok(()),
        Err(error) => Err(error.to_string()),
    }
}

#[tauri::command]
pub async fn credential_read(key: String) -> Result<Option<String>, String> {
    tauri::async_runtime::spawn_blocking(move || read_credential_sync(&key))
        .await
        .map_err(|error| error.to_string())?
}

#[tauri::command]
pub async fn credential_write(key: String, value: String) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || write_credential_sync(&key, &value))
        .await
        .map_err(|error| error.to_string())?
}

#[tauri::command]
pub async fn credential_delete(key: String) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || delete_credential_sync(&key))
        .await
        .map_err(|error| error.to_string())?
}

#[cfg(test)]
mod tests {
    use super::{
        delete_credential_sync, read_credential_sync, validate_key, write_credential_sync,
    };

    #[test]
    fn credential_keys_and_payloads_are_bounded() {
        assert_eq!(validate_key(" session ").unwrap(), "session");
        assert!(validate_key("").is_err());
        assert!(validate_key(&"x".repeat(129)).is_err());
        assert!(write_credential_sync("session", &"x".repeat(1281)).is_err());
    }

    #[cfg(windows)]
    #[test]
    fn windows_credential_manager_round_trip() {
        let key = format!("xymusic.test.{}", std::process::id());
        let value = "temporary-test-credential";
        delete_credential_sync(&key).unwrap();
        write_credential_sync(&key, value).unwrap();
        assert_eq!(read_credential_sync(&key).unwrap().as_deref(), Some(value));
        delete_credential_sync(&key).unwrap();
        assert_eq!(read_credential_sync(&key).unwrap(), None);
    }
}
