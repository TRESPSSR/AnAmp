use super::{Client, ClientContext, FolderPending, FolderReply, PeerMessage, Result, RwLockExt, ServerMessage, SoulseekRs};
use crate::message::peer::{build_folder_contents_request, normalize_folder};
use std::sync::atomic::{AtomicU32, Ordering};
static NEXT_FOLDER_TOKEN: AtomicU32 = AtomicU32::new(0x2000_0000);

impl ClientContext {
    fn register_folder(&mut self, username: &str, folder: &str) -> Result<u32> {
        if self.folder_requests.len() >= 4 {
            return Err(SoulseekRs::InvalidMessage("Too many active folder requests".into()));
        }
        let mut token = NEXT_FOLDER_TOKEN.fetch_add(1, Ordering::Relaxed).max(1);
        while self.folder_requests.contains_key(&token) {
            token = NEXT_FOLDER_TOKEN.fetch_add(1, Ordering::Relaxed).max(1);
        }
        self.folder_requests.insert(token, FolderPending { username: username.into(), folder: folder.into(), result: None });
        Ok(token)
    }
    pub(super) fn store_folder_result(&mut self, username: &str, result: std::result::Result<FolderReply, String>) {
        match result {
            Ok(mut reply) => {
                let Some(pending) = self.folder_requests.get_mut(&reply.token) else { return; };
                if pending.username != username || pending.result.is_some() { return; }
                if normalize_folder(&reply.folder).ok().as_deref() != Some(pending.folder.as_str()) {
                    pending.result = Some(Err("The peer returned a different folder; no album was queued".into()));
                    return;
                }
                for file in &mut reply.files { file.username = username.into(); }
                pending.result = Some(Ok(reply));
            }
            Err(error) => {
                // Decompression/truncation can precede its token. Only requests
                // to the authenticated socket's expected peer may be failed.
                for pending in self.folder_requests.values_mut() {
                    if pending.username == username && pending.result.is_none() {
                        pending.result = Some(Err(error.clone()));
                    }
                }
            }
        }
    }
    fn cancel_folder_request(&mut self, username: &str, token: u32) {
        if !self.folder_requests.get(&token).is_some_and(|r| r.username == username) { return; }
        self.folder_requests.remove(&token);
        if let Some(messages) = self.pending_peer_messages.get_mut(username) {
            messages.retain(|message| {
                let data = message.get_data();
                !(data.len() >= 8 && u32::from_le_bytes(data[0..4].try_into().unwrap()) == 36
                    && u32::from_le_bytes(data[4..8].try_into().unwrap()) == token)
            });
            if messages.is_empty() { self.pending_peer_messages.remove(username); }
        }
    }
}

impl Client {
    /// Request exactly one release directory, without browsing an entire peer
    /// library or mistaking a bounded search sample for a complete folder.
    pub fn request_folder(&self, username: &str, folder: &str) -> Result<u32> {
        if username.is_empty() || username.len() > 255 || username.chars().any(char::is_control) {
            return Err(SoulseekRs::InvalidMessage("Invalid peer username".into()));
        }
        let original_folder = folder.trim_end_matches(['/', '\\']);
        let folder = normalize_folder(folder).map_err(SoulseekRs::InvalidMessage)?;
        let server = self.server_handle.as_ref().ok_or(SoulseekRs::NotConnected)?;
        let (token, registry, connected) = {
            let mut context = self.context.write_safe()?;
            let token = context.register_folder(username, &folder)?;
            let registry = context.peer_registry.clone();
            let connected = registry.as_ref().is_some_and(|r| r.contains(username));
            (token, registry, connected)
        };
        let request = build_folder_contents_request(token, original_folder);
        if connected {
            if registry.as_ref().is_some_and(|r| r.send_to_peer(username, PeerMessage::SendMessage(request.clone())).is_ok()) {
                return Ok(token);
            }
        }
        self.context.write_safe()?.queue_peer_message(username, request);
        if server.send(ServerMessage::GetPeerAddress(username.into())).is_err() {
            self.context.write_safe()?.cancel_folder_request(username, token);
            return Err(SoulseekRs::NotConnected);
        }
        Ok(token)
    }
    pub fn take_folder_result(&self, username: &str, token: u32) -> Option<std::result::Result<FolderReply, String>> {
        let mut context = self.context.write_safe().ok()?;
        let pending = context.folder_requests.get_mut(&token)?;
        if pending.username != username || pending.result.is_none() { return None; }
        let result = pending.result.take();
        context.folder_requests.remove(&token);
        result
    }
    pub fn cancel_folder(&self, username: &str, token: u32) {
        if let Ok(mut context) = self.context.write_safe() { context.cancel_folder_request(username, token); }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::File;
    use std::collections::HashMap;
    fn reply(token: u32, folder: &str) -> FolderReply {
        FolderReply { token, folder: folder.into(), files: vec![File { username: String::new(), name: format!("{folder}\\01 Song.flac"), size: 123, attribs: HashMap::new() }] }
    }
    #[test]
    fn folder_response_requires_expected_peer_token_and_path() {
        let mut ctx = ClientContext::new();
        let token = ctx.register_folder("wanted", "Music\\Album").unwrap();
        ctx.store_folder_result("wrongpeer", Ok(reply(token, "Music\\Album")));
        ctx.store_folder_result("wanted", Ok(reply(token + 1, "Music\\Album")));
        assert!(ctx.folder_requests[&token].result.is_none());
        ctx.store_folder_result("wanted", Ok(reply(token, "Music\\Other Album")));
        assert!(ctx.folder_requests[&token].result.as_ref().unwrap().is_err());
    }
    #[test]
    fn pending_folder_and_browse_protect_control_socket_cleanup() {
        let mut ctx = ClientContext::new();
        let token = ctx.register_folder("peer", "Music\\Album").unwrap();
        assert!(ctx.transfer_peer_in_use("peer"));
        ctx.cancel_folder_request("peer", token);
        assert!(!ctx.transfer_peer_in_use("peer"));
        ctx.pending_browses.insert("peer".into());
        assert!(ctx.transfer_peer_in_use("peer"));
    }
    #[test]
    fn cancellation_removes_only_its_queued_folder_message() {
        let mut ctx = ClientContext::new();
        let one = ctx.register_folder("peer", "Music\\Album").unwrap();
        let two = ctx.register_folder("peer", "Music\\Other").unwrap();
        ctx.queue_peer_message("peer", build_folder_contents_request(one, "Music\\Album"));
        ctx.queue_peer_message("peer", build_folder_contents_request(two, "Music\\Other"));
        ctx.queue_peer_message("peer", crate::message::Message::new().write_int32(43).clone());
        ctx.cancel_folder_request("peer", one);
        assert_eq!(ctx.pending_peer_messages["peer"].len(), 2);
        assert!(ctx.folder_requests.contains_key(&two));
    }
    #[test]
    fn malformed_reply_cannot_fail_another_peer_request() {
        let mut ctx = ClientContext::new();
        let one = ctx.register_folder("one", "Music\\Album").unwrap();
        let two = ctx.register_folder("two", "Music\\Album").unwrap();
        ctx.store_folder_result("one", Err("Incomplete folder reply".into()));
        assert!(ctx.folder_requests[&one].result.as_ref().unwrap().is_err());
        assert!(ctx.folder_requests[&two].result.is_none());
    }
    #[test]
    fn loopback_directory_response_reaches_actor_with_complete_attributes() {
        use crate::actor::peer_registry::PeerRegistry;
        use crate::client::ClientOperation;
        use crate::message::Message;
        use crate::peer::{ConnectionType, Peer};
        use crate::utils::zlib::compress_stored;
        use std::io::Write;
        use std::net::{TcpListener, TcpStream};
        use std::time::Duration;
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let stream = TcpStream::connect(address).unwrap(); stream.set_nonblocking(true).unwrap();
        let mut remote = listener.accept().unwrap().0;
        let (tx, rx) = std::sync::mpsc::channel();
        let mut context = ClientContext::new();
        let token = context.register_folder("peer", "Music/Release").unwrap();
        let registry = PeerRegistry::new(context.actor_system.clone(), tx, "me".into());
        let handle = registry.register_peer(Peer::new("peer".into(), ConnectionType::P, "127.0.0.1".into(), address.port().into(), None, 0, 0, 0), Some(stream), None).unwrap();
        let mut body = Message::new();
        body.write_int32(token).write_string("Music\\Release").write_int32(1).write_string("Music\\Release").write_int32(2);
        for name in ["01 First.mp3", "02 Second.mp3"] {
            body.write_int8(1).write_string(name).write_int64(1234).write_string("mp3").write_int32(2)
                .write_int32(0).write_int32(320).write_int32(1).write_int32(210);
        }
        let packet = Message::new().write_int32(37).write_raw_bytes(compress_stored(&body.get_data())).get_buffer();
        remote.write_all(&packet[..7]).unwrap();
        std::thread::sleep(Duration::from_millis(20));
        remote.write_all(&packet[7..]).unwrap();
        let received = rx.recv_timeout(Duration::from_secs(2)).unwrap();
        match received {
            ClientOperation::FolderResult { username, result } => context.store_folder_result(&username, result),
            other => panic!("Unexpected operation: {other:?}"),
        }
        let reply = context.folder_requests.get_mut(&token).unwrap().result.take().unwrap().unwrap();
        assert_eq!(reply.files.len(), 2);
        assert_eq!(reply.files[1].name, "Music\\Release\\02 Second.mp3");
        assert_eq!(reply.files[0].username, "peer");
        assert_eq!(reply.files[0].attribs[&0], 320);
        assert_eq!(reply.files[0].attribs[&1], 210);
        let _ = handle.stop(); registry.clear();
    }
}
