use super::{
    Arc, AtomicBool, Client, ClientContext, Duration, HashMap, Instant, Ordering,
    Result, RwLockExt, Search, SearchResult, ServerMessage, SoulseekRs, sleep,
};
use std::sync::atomic::AtomicU32;
static NEXT_SEARCH_TOKEN: AtomicU32 = AtomicU32::new(1);
fn next_search_token() -> u32 { NEXT_SEARCH_TOKEN.fetch_add(1, Ordering::Relaxed).max(1) }

impl ClientContext {
    fn begin_query(&mut self, query: &str) -> Result<u32> {
        if self.searches.len() >= 4 {
            return Err(SoulseekRs::InvalidMessage("Finish an active search before starting another (four-query limit)".into()));
        }
        let mut token = next_search_token();
        while self.searches.contains_key(&token) { token = next_search_token(); }
        self.searches.insert(token, Search { token, results: Vec::new() });
        self.search_queries.insert(token, query.to_string());
        Ok(token)
    }
    pub(super) fn receive_search_result(&mut self, result: SearchResult, actor_id: u64) {
        let username = result.username.clone();
        if let Some(search) = self.searches.get_mut(&result.token) {
            search.add_result(result, self.cleanup_search_peers);
        }
        if self.cleanup_search_peers {
            self.search_peer_responses.insert(username, (actor_id, Instant::now()));
        }
    }
    fn end_query(&mut self, token: u32) -> Option<Vec<SearchResult>> {
        self.search_queries.remove(&token);
        self.searches.remove(&token).map(|search| search.results)
    }
    /// Do not clear connection tokens or queued messages when a query starts or
    /// ends. A late peer can still answer any other registered search token.
    pub(super) fn clean_quiet_search_peers(&mut self) {
        if !self.cleanup_search_peers { return; }
        let retired: Vec<_> = self.search_peer_responses.iter()
            .filter(|(user, (_, received))| received.elapsed() >= Duration::from_millis(400)
                && !self.transfer_peer_in_use(user))
            .map(|(user, (id, _))| (user.clone(), *id)).collect();
        for (username, _) in retired {
            if let Some(handle) = self.peer_registry.as_ref().and_then(|r| r.get_peer(&username)) {
                let _ = handle.send(super::PeerMessage::RetireSearchIfIdle);
            } else { self.search_peer_responses.remove(&username); }
        }
    }
    pub(super) fn retire_drained_search_peer(&mut self, id: u64, username: &str) {
        let quiet = self.search_peer_responses.get(username).is_some_and(|(seen_id, received)|
            *seen_id == id && received.elapsed() >= Duration::from_millis(400));
        if quiet && !self.transfer_peer_in_use(username) {
            self.search_peer_responses.remove(username);
            if let Some(handle) = self.peer_registry.as_ref().and_then(|r| r.remove_peer_if(username, id)) {
                let _ = handle.stop();
            }
        }
    }
    fn latest_query(&self, query: &str) -> Option<&Search> {
        self.search_queries.iter().filter(|(_, text)| text.as_str() == query)
            .max_by_key(|(token, _)| *token).and_then(|(token, _)| self.searches.get(token))
    }
}

impl Client {
    pub fn set_search_peer_cleanup(&self, enabled: bool) -> Result<()> {
        self.context.write_safe()?.cleanup_search_peers = enabled;
        Ok(())
    }
    /// Register one asynchronous query without disturbing any other query,
    /// pending peer handshake, folder request, or transfer connection.
    pub fn begin_search(&self, query: &str) -> Result<u32> {
        if query.trim().is_empty() || query.len() > 256 {
            return Err(SoulseekRs::InvalidMessage("Invalid search query".into()));
        }
        let handle = self.server_handle.as_ref().ok_or(SoulseekRs::NotConnected)?;
        let token = {
            let mut context = self.context.write_safe()?;
            context.clean_quiet_search_peers();
            context.begin_query(query)?
        };
        if handle.send(ServerMessage::FileSearch { token, query: query.to_string() }).is_err() {
            self.context.write_safe()?.end_query(token);
            return Err(SoulseekRs::NotConnected);
        }
        Ok(token)
    }
    pub fn poll_search(&self, token: u32) -> Result<Vec<SearchResult>> {
        let mut context = self.context.write_safe()?;
        context.clean_quiet_search_peers();
        context.searches.get(&token).map(|search| search.results.clone())
            .ok_or_else(|| SoulseekRs::InvalidMessage("Search token is no longer active".into()))
    }
    pub fn end_search(&self, token: u32) -> Result<Vec<SearchResult>> {
        let mut context = self.context.write_safe()?;
        let result = context.end_query(token)
            .ok_or_else(|| SoulseekRs::InvalidMessage("Search token is no longer active".into()))?;
        context.clean_quiet_search_peers();
        Ok(result)
    }
    pub fn search(&self, query: &str, timeout: Duration) -> Result<Vec<SearchResult>> {
        self.search_with_cancel(query, timeout, None)
    }
    pub fn search_with_cancel(&self, query: &str, timeout: Duration,
        cancel_flag: Option<Arc<AtomicBool>>) -> Result<Vec<SearchResult>> {
        let token = self.begin_search(query)?;
        let start = Instant::now();
        while start.elapsed() < timeout {
            if cancel_flag.as_ref().is_some_and(|flag| flag.load(Ordering::Relaxed)) { break; }
            sleep(Duration::from_millis(100));
            self.context.write_safe()?.clean_quiet_search_peers();
        }
        self.end_search(token)
    }
    #[must_use]
    pub fn get_search_results_count(&self, query: &str) -> usize {
        self.context.read_safe().ok().and_then(|ctx| ctx.latest_query(query).map(|s| s.results.len())).unwrap_or(0)
    }
    #[must_use]
    pub fn get_search_results(&self, query: &str) -> Vec<SearchResult> {
        self.context.read_safe().ok().and_then(|ctx| ctx.latest_query(query).map(|s| s.results.clone())).unwrap_or_default()
    }
    #[must_use]
    pub fn try_get_search_results(&self, query: &str) -> Option<Vec<SearchResult>> {
        self.context.try_read().ok().and_then(|ctx| ctx.latest_query(query).map(|s| s.results.clone()))
    }
    #[must_use]
    pub fn get_all_searches(&self) -> HashMap<String, Search> {
        self.context.read_safe().map(|ctx| ctx.search_queries.iter()
            .filter_map(|(token, query)| ctx.searches.get(token).map(|s| (query.clone(), s.clone()))).collect()).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::types::File;
    fn reply(token: u32, user: &str, name: &str) -> SearchResult {
        SearchResult { token, username: user.into(), slots: 1, speed: 100,
            files: vec![File { username: user.into(), name: name.into(), size: 100, attribs: HashMap::new() }] }
    }
    #[test]
    fn overlapping_tokens_replies_and_end_stay_independent() {
        let mut ctx = ClientContext::new(); ctx.cleanup_search_peers = true;
        let first = ctx.begin_query("artist one").unwrap();
        let second = ctx.begin_query("artist two").unwrap();
        ctx.receive_search_result(reply(second, "second", "two.mp3"), 2);
        ctx.receive_search_result(reply(first, "first", "one.flac"), 1);
        ctx.receive_search_result(reply(second, "third", "another.mp3"), 3);
        assert_eq!(ctx.end_query(first).unwrap()[0].files[0].name, "one.flac");
        assert_eq!(ctx.searches[&second].results.len(), 2);
        assert_eq!(ctx.latest_query("artist two").unwrap().token, second);
        ctx.receive_search_result(reply(first, "late", "wrong.mp3"), 4);
        assert_eq!(ctx.searches.len(), 1);
        assert_eq!(ctx.end_query(second).unwrap()[0].files[0].name, "two.mp3");
    }
    #[test]
    fn four_queries_bound_and_repeated_names_use_unique_tokens() {
        let mut ctx = ClientContext::new();
        let tokens: Vec<_> = (0..4).map(|_| ctx.begin_query("same query").unwrap()).collect();
        assert!(ctx.begin_query("fifth").is_err());
        assert_eq!(tokens.iter().collect::<std::collections::HashSet<_>>().len(), 4);
        ctx.end_query(tokens[1]);
        assert!(ctx.begin_query("replacement").is_ok());
        assert_eq!(ctx.searches.len(), 4);
    }
    #[test]
    fn beginning_and_ending_keep_other_pending_connections() {
        let mut ctx = ClientContext::new();
        ctx.pending_connect_tokens.insert(99, "latepeer".into());
        ctx.pending_peer_messages.insert("controlpeer".into(), vec![crate::message::Message::new()]);
        let token = ctx.begin_query("one").unwrap(); ctx.end_query(token);
        assert_eq!(ctx.pending_connect_tokens[&99], "latepeer");
        assert_eq!(ctx.pending_peer_messages["controlpeer"].len(), 1);
    }
    #[test]
    fn snapshot_is_fair_and_bounded_across_peers() {
        let mut ctx = ClientContext::new(); ctx.cleanup_search_peers = true;
        let token = ctx.begin_query("album").unwrap();
        for peer in 0..140 {
            let user = format!("peer{peer}");
            let mut result = reply(token, &user, "song.mp3");
            result.files = (0..600).map(|i| File { username: user.clone(), name: format!("Album{i}/Song.mp3"), size: 100, attribs: HashMap::new() }).collect();
            ctx.receive_search_result(result, peer);
        }
        let search = &ctx.searches[&token];
        assert_eq!(search.results.len(), 128);
        assert_eq!(search.results.iter().map(|p| p.files.len()).sum::<usize>(), 400);
        assert!(search.results.iter().all(|p| !p.files.is_empty()));
    }
    #[test]
    fn retirement_rechecks_latest_reply_and_pending_folder() {
        let mut ctx = ClientContext::new(); ctx.cleanup_search_peers = true;
        let token = ctx.begin_query("song").unwrap();
        ctx.receive_search_result(reply(token, "peer", "song.mp3"), 7);
        ctx.retire_drained_search_peer(7, "peer");
        assert!(ctx.search_peer_responses.contains_key("peer"));
        ctx.search_peer_responses.insert("peer".into(), (7, Instant::now() - Duration::from_secs(1)));
        ctx.folder_requests.insert(9, super::super::FolderPending { username: "peer".into(), folder: "Release".into(), result: None });
        ctx.retire_drained_search_peer(7, "peer");
        assert!(ctx.search_peer_responses.contains_key("peer"));
        ctx.folder_requests.clear(); ctx.retire_drained_search_peer(7, "peer");
        assert!(!ctx.search_peer_responses.contains_key("peer"));
    }
    #[test]
    fn loopback_retirement_drains_both_overlapping_query_replies() {
        use crate::actor::peer_registry::PeerRegistry;
        use crate::client::ClientOperation;
        use crate::message::peer::{FileEntry, build_file_search_response};
        use crate::peer::{ConnectionType, Peer};
        use std::io::Write;
        use std::net::{TcpListener, TcpStream};
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = listener.local_addr().unwrap();
        let stream = TcpStream::connect(address).unwrap(); stream.set_nonblocking(true).unwrap();
        let mut remote = listener.accept().unwrap().0;
        let (tx, rx) = std::sync::mpsc::channel();
        let mut ctx = ClientContext::new(); ctx.cleanup_search_peers = true;
        let one = ctx.begin_query("one").unwrap(); let two = ctx.begin_query("two").unwrap();
        let registry = PeerRegistry::new(ctx.actor_system.clone(), tx, "me".into());
        let handle = registry.register_peer(Peer::new("peer".into(), ConnectionType::P, "127.0.0.1".into(), address.port().into(), None, 0, 0, 0), Some(stream), None).unwrap();
        let attributes: &[(u32, u32)] = &[];
        let entries = [FileEntry { name: "Song.mp3", size: 1234, attribs: attributes }];
        let mut packet = build_file_search_response("peer", two, &entries, 1, 100).get_buffer();
        packet.extend_from_slice(&build_file_search_response("peer", one, &entries, 1, 100).get_buffer());
        remote.write_all(&packet).unwrap();
        handle.send(super::super::PeerMessage::RetireSearchIfIdle).unwrap();
        let mut tokens = Vec::new();
        loop {
            match rx.recv_timeout(Duration::from_secs(2)).unwrap() {
                ClientOperation::SearchResult(result, id) => { tokens.push(result.token); ctx.receive_search_result(result, id); }
                ClientOperation::RetireSearchPeer(_, _) => break,
                other => panic!("Unexpected operation: {other:?}"),
            }
        }
        assert_eq!(tokens, vec![two, one]);
        assert_eq!(ctx.end_query(one).unwrap().len(), 1);
        assert_eq!(ctx.searches[&two].results.len(), 1);
        let _ = handle.stop(); registry.clear();
    }
}
