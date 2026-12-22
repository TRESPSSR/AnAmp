use std::fs::{self, OpenOptions};
use std::io::{self, Read, Write};
use std::net::TcpStream;
use std::net::ToSocketAddrs;
use std::path::{Path, PathBuf};
use std::sync::{Arc, RwLock};
use std::thread;
use std::time::{Duration, Instant};

use crate::client::ClientContext;
use crate::message::server::MessageFactory;
use crate::trace;
use crate::types::{Download, DownloadStatus};
use crate::utils::path::expand_tilde;

const READ_BUFFER_SIZE: usize = 8192;

#[derive(Debug)]
pub enum DownloadError {
    ConnectionFailed(io::Error),
    InvalidAddress(String),
    HandshakeFailed(io::Error),
    StreamReadError(io::Error),
    StreamWriteError(io::Error),
    TokenNotFound(u32),
    DownloadInfoMissing(u32),
    FileWriteError(io::Error),
    PathResolutionError(String),
    InvalidTokenBytes,
    LockPoisoned,
    IncompleteDownload { received: usize, expected: usize },
}

impl std::fmt::Display for DownloadError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::ConnectionFailed(e) => write!(f, "Connection failed: {e}"),
            Self::InvalidAddress(addr) => {
                write!(f, "Invalid address: {addr}")
            }
            Self::HandshakeFailed(e) => write!(f, "Handshake failed: {e}"),
            Self::StreamReadError(e) => write!(f, "Stream read error: {e}"),
            Self::StreamWriteError(e) => write!(f, "Stream write error: {e}"),
            Self::TokenNotFound(token) => {
                write!(f, "Token not found: {token}")
            }
            Self::DownloadInfoMissing(token) => {
                write!(f, "Download info missing for token: {token}")
            }
            Self::FileWriteError(e) => write!(f, "File write error: {e}"),
            Self::PathResolutionError(msg) => {
                write!(f, "Path resolution error: {msg}")
            }
            Self::InvalidTokenBytes => {
                write!(f, "Invalid token bytes received")
            }
            Self::LockPoisoned => write!(f, "Lock poisoned"),
            Self::IncompleteDownload { received, expected } => write!(
                f,
                "Incomplete download: received {received} of {expected} bytes"
            ),
        }
    }
}

impl std::error::Error for DownloadError {}

impl From<io::Error> for DownloadError {
    fn from(error: io::Error) -> Self {
        Self::StreamReadError(error)
    }
}

struct FileManager;

impl FileManager {
    fn extract_filename_from_path(full_path: &str) -> &str {
        full_path
            .split(['/', '\\'])
            .next_back()
            .unwrap_or(full_path)
    }

    fn create_download_path_from_filename(
        output_directory: PathBuf,
        filename: &str,
    ) -> PathBuf {
        let filename_only = Self::extract_filename_from_path(filename);
        output_directory.join(filename_only)
    }
}

pub struct DownloadPeer {
    username: String,
    host: String,
    port: u32,
    #[allow(dead_code)]
    own_username: String,
    token: u32,
    no_pierce: bool,
}

impl DownloadPeer {
    #[must_use]
    pub const fn new(
        username: String,
        host: String,
        port: u32,
        token: u32,
        no_pierce: bool,
        own_username: String,
    ) -> Self {
        Self {
            username,
            host,
            port,
            own_username,
            token,
            no_pierce,
        }
    }

    fn establish_connection(&self) -> Result<TcpStream, DownloadError> {
        let socket_address = format!("{}:{}", self.host, self.port)
            .to_socket_addrs()
            .map_err(DownloadError::ConnectionFailed)?
            .next()
            .ok_or_else(|| {
                DownloadError::InvalidAddress(format!(
                    "{}:{}",
                    self.host, self.port
                ))
            })?;

        let stream = TcpStream::connect_timeout(
            &socket_address,
            Duration::from_secs(20),
        )
        .map_err(DownloadError::ConnectionFailed)?;

        stream
            .set_read_timeout(Some(Duration::from_secs(30)))
            .map_err(DownloadError::ConnectionFailed)?;
        stream
            .set_write_timeout(Some(Duration::from_secs(5)))
            .map_err(DownloadError::ConnectionFailed)?;
        stream
            .set_nodelay(true)
            .map_err(DownloadError::ConnectionFailed)?;

        Ok(stream)
    }

    fn perform_handshake(
        &self,
        stream: &mut TcpStream,
    ) -> Result<(), DownloadError> {
        trace!(
            "[download_peer:{}] performing handshake no_pierce: {}",
            self.username, self.no_pierce
        );

        if !self.no_pierce {
            let message =
                MessageFactory::build_pierce_firewall_message(self.token);
            stream
                .write_all(&message.get_buffer())
                .map_err(DownloadError::HandshakeFailed)?;
            trace!(
                "[download_peer:{}] sending pierce firewall message token: {}: {:?}",
                self.username,
                self.token,
                &message.get_buffer()
            );
            stream.flush().map_err(DownloadError::HandshakeFailed)?;
        }
        Ok(())
    }

    // Android AMP: bounded-memory disk transfer, exact token reads and resumable offsets.
    fn read_download_stream(
        &self,
        stream: &mut TcpStream,
        client_context: &Arc<RwLock<ClientContext>>,
        download: Option<Download>,
    ) -> Result<Download, DownloadError> {
        let download = if self.no_pierce {
            download.ok_or(DownloadError::DownloadInfoMissing(self.token))?
        } else {
            let mut token = [0u8; 4];
            stream.read_exact(&mut token)?;
            let token = u32::from_le_bytes(token);
            client_context.read().map_err(|_| DownloadError::LockPoisoned)?
                .get_download_by_token(token).cloned().ok_or(DownloadError::TokenNotFound(token))?
        };
        if download.size == 0 || download.size > 512 * 1024 * 1024 {
            return Err(DownloadError::PathResolutionError("File exceeds import limit".into()));
        }
        let path = Self::resolve_download_path(&download)?;
        let partial = format!("{path}.part");
        fs::create_dir_all(Path::new(&path).parent().unwrap()).map_err(DownloadError::FileWriteError)?;
        let mut file = OpenOptions::new().create(true).append(true).open(&partial)
            .map_err(DownloadError::FileWriteError)?;
        let mut total = file.metadata().map_err(DownloadError::FileWriteError)?.len();
        if total > download.size {
            file.set_len(0).map_err(DownloadError::FileWriteError)?;
            total = 0;
        }
        stream.write_all(&total.to_le_bytes()).map_err(DownloadError::StreamWriteError)?;
        stream.flush().map_err(DownloadError::StreamWriteError)?;
        let mut buffer = [0u8; READ_BUFFER_SIZE];
        let mut last = Instant::now();
        let mut since = 0u64;
        Self::send_download_status(client_context, &download, DownloadStatus::InProgress {
            bytes_downloaded: total, total_bytes: download.size, speed_bytes_per_sec: 0.0,
        });
        while total < download.size {
            Self::wait_while_paused(client_context, &download)?;
            let limit = buffer.len().min((download.size - total) as usize);
            let count = stream.read(&mut buffer[..limit])?;
            if count == 0 {
                return Err(DownloadError::IncompleteDownload { received: total as usize, expected: download.size as usize });
            }
            file.write_all(&buffer[..count]).map_err(DownloadError::FileWriteError)?;
            total += count as u64;
            since += count as u64;
            if last.elapsed() >= Duration::from_millis(500) || total == download.size {
                Self::send_download_status(client_context, &download, DownloadStatus::InProgress {
                    bytes_downloaded: total, total_bytes: download.size,
                    speed_bytes_per_sec: since as f64 / last.elapsed().as_secs_f64().max(0.001),
                });
                since = 0;
                last = Instant::now();
            }
        }
        file.sync_data().map_err(DownloadError::FileWriteError)?;
        drop(file);
        fs::rename(&partial, &path).map_err(DownloadError::FileWriteError)?;
        Ok(download)
    }

    fn send_download_status(
        client_context: &Arc<RwLock<ClientContext>>,
        download: &Download,
        status: DownloadStatus,
    ) {
        let _ = download.sender.send(status.clone());
        if let Ok(mut context) = client_context.write() {
            context.update_download_with_status(download.token, status);
        }
    }

    fn wait_while_paused(
        client_context: &Arc<RwLock<ClientContext>>,
        download: &Download,
    ) -> Result<(), DownloadError> {
        loop {
            let status = client_context
                .read()
                .map_err(|_| DownloadError::LockPoisoned)?
                .get_download_by_token(download.token)
                .map(|download| download.status.clone())
                .ok_or(DownloadError::TokenNotFound(download.token))?;

            if !matches!(status, DownloadStatus::Paused { .. }) {
                return Ok(());
            }

            thread::sleep(Duration::from_millis(200));
        }
    }

    fn resolve_download_path(
        download: &Download,
    ) -> Result<String, DownloadError> {
        let download_directory = &download.download_directory;
        let expanded_path = expand_tilde(download_directory);

        let name = FileManager::extract_filename_from_path(&download.filename);
        if name.is_empty() || name == "." || name == ".." || name.contains('\0') {
            return Err(DownloadError::PathResolutionError("Invalid peer filename".into()));
        }
        fs::create_dir_all(&expanded_path).map_err(DownloadError::FileWriteError)?;

        let final_path = FileManager::create_download_path_from_filename(
            expanded_path,
            &download.filename,
        );

        final_path
            .to_str()
            .ok_or_else(|| {
                DownloadError::PathResolutionError(format!(
                    "Path contains invalid UTF-8: {}",
                    final_path.display()
                ))
            })
            .map(String::from)
    }

    /// Validate and normalize a fully-read download buffer against the size the
    /// peer promised in the transfer request. A peer that closes the connection
    /// early yields fewer bytes than expected — that must be reported as a
    /// failure, not silently saved as a truncated "completed" file. A peer that
    /// sends trailing bytes past the expected size has them trimmed off.
    #[cfg(test)]
    fn finalize_download_buffer(
        mut buffer: Vec<u8>,
        expected_size: usize,
    ) -> Result<Vec<u8>, DownloadError> {
        if buffer.len() < expected_size {
            return Err(DownloadError::IncompleteDownload {
                received: buffer.len(),
                expected: expected_size,
            });
        }
        buffer.truncate(expected_size);
        Ok(buffer)
    }

    pub fn download_file(
        self,
        client_context: Arc<RwLock<ClientContext>>,
        download: Option<Download>,
        stream: Option<TcpStream>,
    ) -> Result<(Download, String), DownloadError> {
        trace!(
            "[download_peer:{}] download_file: download is present?: {:?}, stream is present?: {:?}, no_pierce: {}",
            self.username,
            download.is_some(),
            stream.is_some(),
            self.no_pierce
        );

        if let Some(ref dl) = download {
            let _ = dl.sender.send(DownloadStatus::Queued);
            client_context
                .write()
                .map_err(|_| DownloadError::LockPoisoned)?
                .update_download_with_status(dl.token, DownloadStatus::Queued);
        }

        let mut stream = match stream {
            Some(s) => s,
            None => self.establish_connection()?,
        };

        trace!("[download_peer:{}] connected", self.username);

        self.perform_handshake(&mut stream)?;
        trace!("[download_peer:{}] handshake completed", self.username);

        let download = self.read_download_stream(&mut stream, &client_context, download)?;
        let final_path = Self::resolve_download_path(&download)?;

        Ok((download, final_path))
    }
}

#[cfg(test)]
mod tests {
    use super::{DownloadError, DownloadPeer, FileManager};

    fn disk_transfer(resume: usize, truncate: bool, pierce: bool) {
        use std::{fs,io::{Read,Write},net::{TcpListener,TcpStream},sync::{Arc,RwLock,mpsc},thread,time::{SystemTime,UNIX_EPOCH}};
        use crate::{client::ClientContext,types::{Download,DownloadMetadata,DownloadStatus}};
        let root=std::env::temp_dir().join(format!("amp-transfer-{}-{}-{}",SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos(),resume,pierce));
        fs::create_dir_all(&root).unwrap();
        let bytes: Vec<u8>=(0..262147).map(|i|(i%251) as u8).collect();
        if resume>0 { fs::write(root.join("song.flac.part"),&bytes[..resume]).unwrap(); }
        let listener=TcpListener::bind("127.0.0.1:0").unwrap();let address=listener.local_addr().unwrap();let sending=bytes.clone();
        let peer=thread::spawn(move ||{let(mut stream,_)=listener.accept().unwrap();if pierce{for b in 123u32.to_le_bytes(){stream.write_all(&[b]).unwrap();}}
            let mut offset=[0u8;8];stream.read_exact(&mut offset).unwrap();assert_eq!(u64::from_le_bytes(offset),resume as u64);
            let end=if truncate{sending.len()-111}else{sending.len()};for data in sending[resume..end].chunks(777){stream.write_all(data).unwrap();}
        });
        let (sender,_)=mpsc::channel();let download=Download{username:"peer".into(),filename:"folder\\song.flac".into(),token:123,size:bytes.len() as u64,download_directory:root.to_string_lossy().into(),status:DownloadStatus::Queued,sender,queue_position:None,metadata:DownloadMetadata::default()};
        let context=Arc::new(RwLock::new(ClientContext::new()));context.write().unwrap().add_download(download.clone());let mut stream=TcpStream::connect(address).unwrap();
        let result=DownloadPeer::new("peer".into(),"127.0.0.1".into(),address.port() as u32,123,!pierce,"self".into()).read_download_stream(&mut stream,&context,if pierce{None}else{Some(download)});
        peer.join().unwrap();
        if truncate {assert!(result.is_err());assert!(!root.join("song.flac").exists());assert_eq!(fs::read(root.join("song.flac.part")).unwrap(),bytes[..bytes.len()-111]);}
        else {assert!(result.is_ok());assert_eq!(fs::read(root.join("song.flac")).unwrap(),bytes);assert!(!root.join("song.flac.part").exists());}
        fs::remove_dir_all(root).unwrap();
    }
    #[test] fn disk_download_is_exact_and_handles_fragmented_token(){disk_transfer(0,false,true);}
    #[test] fn disk_download_resumes_partial_bytes(){disk_transfer(170003,false,false);}
    #[test] fn disk_download_keeps_truncated_partial_for_retry(){disk_transfer(37,true,false);}

    #[test]
    fn finalize_rejects_truncated_download() {
        // Peer closed early: 5 of 10 promised bytes. Must be a failure so the
        // partial file is never reported as Completed.
        let result =
            DownloadPeer::finalize_download_buffer(vec![1, 2, 3, 4, 5], 10);
        assert!(matches!(
            result,
            Err(DownloadError::IncompleteDownload {
                received: 5,
                expected: 10
            })
        ));
    }

    #[test]
    fn finalize_trims_overshoot_to_expected_size() {
        // Peer sent 12 bytes for a 10-byte file (trailing bytes coalesced in).
        let result =
            DownloadPeer::finalize_download_buffer((0..12).collect(), 10);
        assert_eq!(result.unwrap(), (0..10).collect::<Vec<u8>>());
    }

    #[test]
    fn finalize_accepts_exact_size() {
        let result =
            DownloadPeer::finalize_download_buffer((0..10).collect(), 10);
        assert_eq!(result.unwrap(), (0..10).collect::<Vec<u8>>());
    }

    #[test]
    fn test_establish_connection_invalid_address() {
        let download_peer = DownloadPeer::new(
            "user".to_string(),
            "invalid-host".to_string(),
            9999,
            123,
            false,
            "own_user".to_string(),
        );
        let result = download_peer.establish_connection();
        assert!(result.is_err());
    }

    #[test]
    fn test_extract_filename_from_path() {
        assert_eq!(
            FileManager::extract_filename_from_path("/path/to/file.mp3"),
            "file.mp3"
        );
        assert_eq!(
            FileManager::extract_filename_from_path("C:\\path\\to\\file.mp3"),
            "file.mp3"
        );
        assert_eq!(
            FileManager::extract_filename_from_path(
                "@@bhfrv\\Soulseek Downloads\\complete\\Beatport Top Deep House (2021)\\michel test file.mp3"
            ),
            "michel test file.mp3"
        );
        assert_eq!(
            FileManager::extract_filename_from_path("file.mp3"),
            "file.mp3"
        );
    }
}
