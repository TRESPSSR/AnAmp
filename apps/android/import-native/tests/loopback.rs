use std::{io::{Read,Write},net::{TcpListener,TcpStream},sync::mpsc,time::{Duration,Instant}};
use soulseek_rs::{Client,ClientSettings,PeerAddress,DownloadStatus};
use soulseek_rs::message::Message;
use soulseek_rs::message::peer::{build_file_search_response,FileEntry};
/// Build a `PeerInit` (peer code 1) frame: `[len][1][username][conn_type][token]`.
fn peer_init_bytes(username: &str, conn_type: &str, token: u32) -> Vec<u8> {
    let mut m = Message::new();
    m.write_int8(1)
        .write_string(username)
        .write_string(conn_type)
        .write_int32(token);
    m.get_buffer()
}

/// Read one length-prefixed peer message (`[len:4 LE][payload]`) from a blocking
/// stream. The returned `Message` keeps the length prefix, so `get_message_code`
/// and `set_pointer(8)` behave exactly as they do inside the library.
fn read_framed(stream: &mut TcpStream) -> std::io::Result<Message> {
    let mut len_buf = [0u8; 4];
    stream.read_exact(&mut len_buf)?;
    let len = u32::from_le_bytes(len_buf) as usize;
    let mut payload = vec![0u8; len];
    stream.read_exact(&mut payload)?;
    let mut data = len_buf.to_vec();
    data.extend_from_slice(&payload);
    Ok(Message::new_with_data(data))
}

fn connect_retry(addr: &str, timeout: Duration) -> std::io::Result<TcpStream> {
    let deadline = Instant::now() + timeout;
    loop {
        match TcpStream::connect(addr) {
            Ok(stream) => return Ok(stream),
            Err(e) => {
                if Instant::now() >= deadline {
                    return Err(e);
                }
                std::thread::sleep(Duration::from_millis(50));
            }
        }
    }
}

/// Open an F (file transfer) connection to `downloader_addr` and stream
/// `content`. PeerInit(F) and the 4-byte transfer token are written together so
/// the token lands in the listener's read buffer, where the download is looked
/// up by token; the downloader then sends an 8-byte START_DOWNLOAD offset before
/// we send the bytes.
fn serve_file_over_f(
    downloader_addr: &str,
    username: &str,
    token: u32,
    content: &[u8],
) -> std::io::Result<()> {
    let mut f = connect_retry(downloader_addr, Duration::from_secs(5))?;
    f.set_read_timeout(Some(Duration::from_secs(10)))?;
    let mut init = peer_init_bytes(username, "F", token);
    init.extend_from_slice(&token.to_le_bytes());
    f.write_all(&init)?;
    f.flush()?;

    let mut start = [0u8; 8];
    f.read_exact(&mut start)?;
    let offset=u64::from_le_bytes(start) as usize;
    f.write_all(&content[offset..])?;
    f.flush()?;

    // Keep the connection open briefly so the reader drains everything.
    std::thread::sleep(Duration::from_millis(500));
    Ok(())
}


#[test]
fn login_search_download_and_disk_resume_without_external_accounts(){
    let server=TcpListener::bind("127.0.0.1:0").unwrap();let server_port=server.local_addr().unwrap().port();
    let listener=TcpListener::bind("127.0.0.1:0").unwrap();let port=listener.local_addr().unwrap().port();drop(listener);
    let content:Vec<u8>=(0..400007).map(|i|(i%251) as u8).collect();let filename="Artist\\Chanson é.flac";let advertised=content.len() as u64;
    let (ready_tx,ready_rx)=mpsc::channel();let (search_tx,search_rx)=mpsc::channel();
    let uploader=std::thread::spawn(move || {
        let token=search_rx.recv_timeout(Duration::from_secs(8)).unwrap();let address=format!("127.0.0.1:{port}");
        let mut p=connect_retry(&address,Duration::from_secs(5)).unwrap();p.set_read_timeout(Some(Duration::from_secs(8))).unwrap();p.write_all(&peer_init_bytes("loop_peer","P",0)).unwrap();
        let response=build_file_search_response("loop_peer",token,&[FileEntry{name:filename,size:advertised,attribs:&[(0,320),(1,180)]}],1,1000000);
        p.write_all(&response.get_buffer()).unwrap();ready_tx.send(()).unwrap();
        loop{let message=read_framed(&mut p).unwrap();if message.get_message_code()==43{break;}}
        let mut offer=Message::new();offer.write_int32(40).write_int32(1).write_int32(424242).write_string(filename).write_int64(advertised);p.write_all(&offer.get_buffer()).unwrap();
        loop{let message=read_framed(&mut p).unwrap();if message.get_message_code()==41{break;}}
        serve_file_over_f(&address,"loop_peer",424242,&content).unwrap();content
    });
    std::thread::spawn(move ||{let(mut socket,_)=server.accept().unwrap();loop{let Ok(mut message)=read_framed(&mut socket) else{break;};match message.get_message_code(){
        1=>{let mut response=Message::new();response.write_int32(1).write_int8(1).write_string("Loopback test");socket.write_all(&response.get_buffer()).unwrap();},
        26=>{message.set_pointer(8);let token=message.read_int32();search_tx.send(token).unwrap();},_=>{}
    }}});
    let mut client=Client::with_settings(ClientSettings{username:"loop_client".into(),password:"offline-test".into(),server_address:PeerAddress::new("127.0.0.1".into(),server_port),enable_listen:true,listen_port:port,shared_directories:Vec::new()});
    assert!(!client.authenticated());client.connect().unwrap();assert!(client.login().unwrap());assert!(client.authenticated());let results=client.search("Artist Chanson",Duration::from_secs(2)).unwrap();ready_rx.recv_timeout(Duration::from_secs(3)).unwrap();
    assert_eq!(results.len(),1);assert_eq!(results[0].username,"loop_peer");assert_eq!(results[0].files[0].name,filename);
    let root=std::env::temp_dir().join(format!("amp-e2e-{port}"));std::fs::create_dir_all(&root).unwrap();let partial:Vec<u8>=(0..123003).map(|i|(i%251) as u8).collect();std::fs::write(root.join("Chanson é.flac.part"),partial).unwrap();
    let(_,status)=client.download(filename.into(),"loop_peer".into(),advertised,root.to_string_lossy().into()).unwrap();let deadline=Instant::now()+Duration::from_secs(10);let mut complete=false;
    while Instant::now()<deadline{if matches!(status.recv_timeout(Duration::from_millis(200)),Ok(DownloadStatus::Completed)){complete=true;break;}}
    assert!(complete,"Transfer must reach Completed");let expected=uploader.join().unwrap();assert_eq!(std::fs::read(root.join("Chanson é.flac")).unwrap(),expected);assert!(!root.join("Chanson é.flac.part").exists());std::fs::remove_dir_all(root).unwrap();
}

#[test]
fn authentication_rejection_and_server_disconnect_are_visible(){
    for accepted in [false,true] {
        let server=TcpListener::bind("127.0.0.1:0").unwrap();let server_port=server.local_addr().unwrap().port();
        let (close_tx,close_rx)=mpsc::channel();
        let thread=std::thread::spawn(move || {
            let(mut socket,_)=server.accept().unwrap();socket.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
            loop{let message=read_framed(&mut socket).unwrap();if message.get_message_code()==1{break;}}
            let mut response=Message::new();response.write_int32(1).write_int8(if accepted {1}else{0}).write_string(if accepted {"Test"}else{"INVALIDPASS"});socket.write_all(&response.get_buffer()).unwrap();
            close_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        });
        let mut client=Client::with_settings(ClientSettings{username:"auth_test".into(),password:"offline".into(),server_address:PeerAddress::new("127.0.0.1".into(),server_port),enable_listen:false,listen_port:0,shared_directories:Vec::new()});
        assert!(!client.authenticated());client.connect().unwrap();let login=client.login();if accepted{assert!(login.unwrap());}else{assert!(login.is_err());}assert_eq!(client.authenticated(),accepted);
        close_tx.send(()).unwrap();thread.join().unwrap();let deadline=Instant::now()+Duration::from_secs(4);
        while client.authenticated()&&Instant::now()<deadline {std::thread::sleep(Duration::from_millis(50));}
        assert!(!client.authenticated(),"A closed server socket must never be displayed as authenticated");
    }
}

#[test]
fn search_cleanup_accepts_more_than_six_peers_and_reconnects_for_transfer() {
    use std::sync::{Arc, atomic::{AtomicBool, Ordering}};
    let server = TcpListener::bind("127.0.0.1:0").unwrap();
    let server_port = server.local_addr().unwrap().port();
    let listen = TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listen.local_addr().unwrap().port(); drop(listen);
    let control = TcpListener::bind("127.0.0.1:0").unwrap();
    let control_port = control.local_addr().unwrap().port();
    let phase = Arc::new(AtomicBool::new(false)); let server_phase = phase.clone();
    let (token_tx, token_rx) = mpsc::channel(); let (retired_tx, retired_rx) = mpsc::channel();
    std::thread::spawn(move || {
        let (mut socket, _) = server.accept().unwrap();
        while let Ok(mut message) = read_framed(&mut socket) {
            match message.get_message_code() {
                1 => { let mut response = Message::new(); response.write_int32(1).write_int8(1).write_string("Test"); socket.write_all(&response.get_buffer()).unwrap(); }
                26 => { message.set_pointer(8); token_tx.send(message.read_int32()).unwrap(); }
                3 => {
                    message.set_pointer(8); let username = message.read_string();
                    if server_phase.load(Ordering::Relaxed) && username == "retired_peer_0" {
                        let mut response = Message::new();
                        response.write_int32(3).write_string(&username).write_raw_bytes(vec![1, 0, 0, 127])
                            .write_int32(u32::from(control_port)).write_int32(0).write_int32(0);
                        socket.write_all(&response.get_buffer()).unwrap();
                    }
                }
                _ => {}
            }
        }
    });
    let content: Vec<u8> = (0..180007).map(|i| (i % 251) as u8).collect();
    let expected = content.clone(); let filename = "Album\\Wanted.flac";
    let uploader = std::thread::spawn(move || {
        let token = token_rx.recv_timeout(Duration::from_secs(5)).unwrap();
        let address = format!("127.0.0.1:{port}");
        for index in 0..10 {
            let username = format!("retired_peer_{index}");
            let mut socket = connect_retry(&address, Duration::from_secs(5)).unwrap();
            socket.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
            socket.write_all(&peer_init_bytes(&username, "P", 0)).unwrap();
            let response = build_file_search_response(&username, token,
                &[FileEntry { name: filename, size: content.len() as u64, attribs: &[(0, 320), (1, 180)] }], 1, 1000000);
            socket.write_all(&response.get_buffer()).unwrap();
            assert_eq!(socket.read(&mut [0u8; 1]).unwrap(), 0, "Completed search socket must retire to admit other peers");
        }
        retired_tx.send(()).unwrap();
        let (mut socket, _) = control.accept().unwrap();
        socket.set_read_timeout(Some(Duration::from_secs(8))).unwrap();
        // This is a fresh outbound control connection, not any old response
        // socket; its PeerInit and queue request prove that reconnect works.
        let _peer_init = read_framed(&mut socket).unwrap();
        loop { if read_framed(&mut socket).unwrap().get_message_code() == 43 { break; } }
        // A late search response on a transfer-related control connection must
        // not close it while a download is queued.
        let response = build_file_search_response("retired_peer_0", token,
            &[FileEntry { name: filename, size: content.len() as u64, attribs: &[] }], 1, 1000000);
        socket.write_all(&response.get_buffer()).unwrap();
        let mut offer = Message::new(); offer.write_int32(40).write_int32(1).write_int32(424243).write_string(filename).write_int64(content.len() as u64);
        socket.write_all(&offer.get_buffer()).unwrap();
        loop { if read_framed(&mut socket).unwrap().get_message_code() == 41 { break; } }
        serve_file_over_f(&address, "retired_peer_0", 424243, &content).unwrap();
    });
    let mut client = Client::with_settings(ClientSettings { username: "cleanup_test".into(), password: "offline".into(),
        server_address: PeerAddress::new("127.0.0.1".into(), server_port), enable_listen: true, listen_port: port, shared_directories: Vec::new() });
    client.set_search_peer_cleanup(true).unwrap(); client.connect().unwrap(); assert!(client.login().unwrap());
    let results = client.search("Album Wanted", Duration::from_secs(5)).unwrap();
    retired_rx.recv_timeout(Duration::from_secs(3)).unwrap();
    assert_eq!(results.len(), 10, "Search must collect users beyond the old six-peer limit");
    phase.store(true, Ordering::Relaxed);
    let root = std::env::temp_dir().join(format!("amp-cleanup-e2e-{port}"));
    let (_, status) = client.download(filename.into(), "retired_peer_0".into(), expected.len() as u64, root.to_string_lossy().into()).unwrap();
    let deadline = Instant::now() + Duration::from_secs(10); let mut complete = false;
    while Instant::now() < deadline {
        if matches!(status.recv_timeout(Duration::from_millis(200)), Ok(DownloadStatus::Completed)) { complete = true; break; }
    }
    assert!(complete, "A retired search responder must reconnect and complete its download");
    uploader.join().unwrap(); assert_eq!(std::fs::read(root.join("Wanted.flac")).unwrap(), expected);
    std::fs::remove_dir_all(root).unwrap();
}
