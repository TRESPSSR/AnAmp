//! Loaded only by the isolated Android import worker. No player callbacks or global startup hooks.
use serde_json::{Value, json};
use soulseek_rs::{Client, ClientSettings, DownloadStatus, SearchResult};
use std::{sync::{Mutex, OnceLock}, time::{Duration, Instant}, path::Path};
static CLIENT: OnceLock<Mutex<Option<Client>>> = OnceLock::new();

/// A large early reply must not consume the output budget before other users
/// get a turn. Each peer's folder sample was already bounded by the client.
fn search_files(results: Vec<SearchResult>) -> Vec<Value> {
    use std::collections::{HashSet, VecDeque};
    let mut peers: Vec<_> = results.into_iter().map(|result| {
        (result.username, result.slots, result.speed, VecDeque::from(result.files))
    }).collect();
    let mut files = Vec::new();
    let mut seen = HashSet::new();
    loop {
        let mut added = false;
        for (user, slots, speed, peer_files) in &mut peers {
            while let Some(file) = peer_files.pop_front() {
                let extension = file.name.rsplit('.').next().unwrap_or("").to_lowercase();
                if !["flac", "mp3", "m4a", "ogg", "opus", "wav", "aiff", "aif", "aac"].contains(&extension.as_str())
                    || file.size == 0 || file.size > 512 * 1024 * 1024
                    || !seen.insert((user.clone(), file.name.clone())) { continue; }
                files.push(json!({"user":user,"path":file.name,"size":file.size,
                    "duration":file.attribs.get(&1).copied().unwrap_or(0) as u64 * 1000,
                    "bitrate":file.attribs.get(&0).copied().unwrap_or(0),"slots":slots,"speed":speed}));
                added = true; break;
            }
            if files.len() >= 400 { return files; }
        }
        if !added { return files; }
    }
}

fn text<'a>(v: &'a Value, key: &str) -> Result<&'a str, String> {
    v.get(key).and_then(Value::as_str).filter(|s| !s.is_empty() && s.len() < 4096)
        .ok_or_else(|| format!("Missing {key}"))
}
fn request(v: Value) -> Result<Value, String> {
    let mut state = CLIENT.get_or_init(|| Mutex::new(None)).lock().map_err(|_| "Restart the import".to_string())?;
    let op = text(&v, "op")?;
    if op == "version" {return Ok(json!({"ok":true,"engine":"soulseek-rs","version":"7.1.0","diskTransfers":true,"resume":true}));}
    if op == "connection" {
        return Ok(json!({"ok":true,"connected":state.as_ref().map(Client::authenticated).unwrap_or(false)}));
    }
    if op == "disconnect" {
        *state = None;
        return Ok(json!({"ok":true,"connected":false}));
    }
    if op == "connect" {
        if let Some(client) = state.as_ref() {
            if client.authenticated() { return Ok(json!({"ok":true,"connected":true})); }
            *state = None;
        }
        let user = text(&v, "user")?;
        let pass = text(&v, "password")?;
        let mut settings=ClientSettings::new(user,pass);
        let listener=std::net::TcpListener::bind("0.0.0.0:0").map_err(|e|e.to_string())?;
        settings.listen_port=listener.local_addr().map_err(|e|e.to_string())?.port();drop(listener);
        let mut client = Client::with_settings(settings);
        client.connect().map_err(|e| e.to_string())?;
        if !client.login().map_err(|e| e.to_string())? { return Err("Soulseek sign-in failed. Check your username and password.".into()); }
        client.set_search_peer_cleanup(true).map_err(|e| e.to_string())?;
        *state = Some(client);
        return Ok(json!({"ok":true,"connected":true}));
    }
    let client = state.as_ref().ok_or("Sign in to Soulseek first")?;
    match op {
        "search_begin" => {
            let token = client.begin_search(text(&v, "query")?).map_err(|e| e.to_string())?;
            Ok(json!({"ok":true,"token":token}))
        }
        "search_poll" | "search_end" => {
            let token = v.get("token").and_then(Value::as_u64)
                .filter(|token| *token > 0 && *token <= u32::MAX as u64).ok_or("Missing search token")? as u32;
            let results = if op == "search_end" { client.end_search(token) } else { client.poll_search(token) }
                .map_err(|e| e.to_string())?;
            Ok(json!({"ok":true,"token":token,"files":search_files(results)}))
        }
        "folder" => {
            let user = text(&v, "user")?;
            let folder = text(&v, "folder")?;
            let token = client.request_folder(user, folder).map_err(|e| e.to_string())?;
            let started = Instant::now();
            loop {
                if let Some(result) = client.take_folder_result(user, token) {
                    let reply = result?;
                    let files: Vec<_> = reply.files.into_iter().map(|file| json!({
                        "user":user,"path":file.name,"size":file.size,
                        "duration":file.attribs.get(&1).copied().unwrap_or(0) as u64 * 1000,
                        "bitrate":file.attribs.get(&0).copied().unwrap_or(0),"slots":0,"speed":0
                    })).collect();
                    return Ok(json!({"ok":true,"complete":true,"user":user,"folder":reply.folder,"files":files}));
                }
                if started.elapsed() >= Duration::from_secs(10) {
                    client.cancel_folder(user, token);
                    return Err("The peer did not return its complete album folder. Retry when the peer is available; no album was queued.".into());
                }
                std::thread::sleep(Duration::from_millis(100));
            }
        }
        "search" => {
            let query = text(&v, "query")?;
            if query.len() > 256 { return Err("Search is too long".into()); }
            let token = client.begin_search(query).map_err(|e| e.to_string())?;
            for _ in 0..32 {
                std::thread::sleep(Duration::from_millis(250));
                let _ = client.poll_search(token);
            }
            let mut results = client.poll_search(token).map_err(|e| e.to_string())?;
            if results.is_empty() {
                // Keep the same token registered for delayed peers; retrying
                // would clear their pending handshakes and start over.
                for _ in 0..16 {
                    std::thread::sleep(Duration::from_millis(250));
                    let _ = client.poll_search(token);
                }
                results = client.poll_search(token).map_err(|e| e.to_string())?;
            }
            let final_results = client.end_search(token).map_err(|e| e.to_string())?;
            let files = search_files(if final_results.is_empty() { results } else { final_results });
            Ok(json!({"ok":true,"files":files}))
        }
        "download" => {
            let user = text(&v,"user")?;
            let path = text(&v,"path")?;
            let dir = text(&v,"directory")?;
            let size = v.get("size").and_then(Value::as_u64).ok_or("Missing size")?;
            let basename = path.rsplit(['/', '\\']).next().unwrap_or("");
            if basename.is_empty() || basename == "." || basename == ".." || basename.contains('\0') || size == 0 || size > 512*1024*1024 || !Path::new(dir).is_absolute() {
                return Err("Invalid download".into());
            }
            std::fs::create_dir_all(dir).map_err(|e| e.to_string())?;
            let _ = client.remove_download(user,path);
            let (dl, _) = client.download(path.to_string(),user.to_string(),size,dir.to_string()).map_err(|e| e.to_string())?;
            Ok(json!({"ok":true,"token":dl.token,"file":Path::new(dir).join(basename).to_string_lossy()}))
        }
        "status" => {
            let user = text(&v,"user")?;
            let path = text(&v,"path")?;
            let dl = client.get_all_downloads().into_iter().find(|d| d.username == user && d.filename == path).ok_or("Transfer not found")?;
            let (state, error) = match &dl.status {
                DownloadStatus::Queued => ("queued",String::new()),
                DownloadStatus::InProgress{..} => ("downloading",String::new()),
                DownloadStatus::Paused{..} => ("paused",String::new()),
                DownloadStatus::Completed => ("done",String::new()),
                DownloadStatus::Failed(reason) => ("failed",reason.clone().unwrap_or("Peer refused the transfer".into())),
                DownloadStatus::TimedOut => ("failed","Peer timed out".into()),
            };
            Ok(json!({"ok":true,"state":state,"bytes":dl.bytes_downloaded(),"size":dl.size,"error":error,"queue":dl.queue_position}))
        }
        "pause" => { let _ = client.pause_download(text(&v,"user")?,text(&v,"path")?); Ok(json!({"ok":true})) }
        "remove" => { let _ = client.remove_download(text(&v,"user")?,text(&v,"path")?); Ok(json!({"ok":true})) }
        _ => Err("Unknown operation".into()),
    }
}
#[repr(C)]
pub struct Response { pub ptr: *mut u8, pub len: usize }
#[unsafe(no_mangle)]
pub unsafe extern "C" fn amp_request(ptr: *const u8, len: usize) -> Response {
    let answer = std::panic::catch_unwind(|| {
        if ptr.is_null() || len == 0 || len > 65536 { return Err("Invalid request".into()); }
        let bytes = unsafe { std::slice::from_raw_parts(ptr,len) };
        let v: Value = serde_json::from_slice(bytes).map_err(|_| "Invalid request".to_string())?;
        request(v)
    }).unwrap_or_else(|_| Err("Import engine stopped unexpectedly. Retry the import.".into()));
    let output = match answer { Ok(v) => v, Err(e) => json!({"ok":false,"error":e}) };
    let bytes = output.to_string().into_bytes().into_boxed_slice();
    let len = bytes.len();
    Response{ptr:Box::into_raw(bytes) as *mut u8,len}
}
#[unsafe(no_mangle)]
pub unsafe extern "C" fn amp_free(response: Response) {
    if !response.ptr.is_null() { unsafe { drop(Box::from_raw(std::ptr::slice_from_raw_parts_mut(response.ptr,response.len))); } }
}

#[cfg(test)]
mod tests {
    use super::*;
    use soulseek_rs::File;
    use std::collections::HashMap;
    fn result(user: &str, names: Vec<String>) -> SearchResult {
        SearchResult { token: 1, username: user.into(), slots: 1, speed: 1000,
            files: names.into_iter().map(|name| File { username: user.into(), name, size: 1024, attribs: HashMap::new() }).collect() }
    }
    #[test]
    fn search_output_keeps_later_peers_within_four_hundred_files() {
        let large = result("first", (0..600).map(|i| format!("Album\\{i:03}.flac")).collect());
        let later = result("later", vec!["Other Album\\Wanted.mp3".into()]);
        let files = search_files(vec![large, later]);
        assert_eq!(files.len(), 400);
        assert_eq!(files[1]["user"], "later");
        assert!(files.iter().any(|file| file["path"] == "Other Album\\Wanted.mp3"));
    }
    #[test]
    fn search_output_skips_invalid_files_and_duplicate_paths() {
        let mut peer = result("peer", vec!["cover.jpg".into(), "song.aac".into(), "song.aac".into(), "song.aif".into(), "empty.mp3".into(), "huge.flac".into()]);
        peer.files[4].size = 0; peer.files[5].size = 512 * 1024 * 1024 + 1;
        let files = search_files(vec![peer]);
        assert_eq!(files.len(), 2);
        assert_eq!(files[0]["path"], "song.aac");
        assert_eq!(files[1]["path"], "song.aif");
    }
}
