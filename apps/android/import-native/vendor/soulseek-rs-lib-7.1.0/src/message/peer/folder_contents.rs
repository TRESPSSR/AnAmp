//! Targeted directory listings (peer codes 36/37), not the peer's whole library.
//! Decode every declared record before accepting a complete release listing.
use crate::message::{Message, MessageHandler};
use crate::peer::PeerMessage;
use crate::types::File;
use crate::utils::zlib::deflate_strict;
use std::collections::{HashMap, HashSet};
use std::sync::mpsc::Sender;

const MAX_MESSAGE: usize = 4 * 1024 * 1024;
const MAX_STRING: usize = 4096;
const MAX_DIRECTORIES: u32 = 128;
const MAX_RECORDS: u32 = 4000;
const MAX_AUDIO: usize = 500;
const MAX_FILE_SIZE: u64 = 512 * 1024 * 1024;
const MAX_TOTAL_SIZE: u64 = 8 * 1024 * 1024 * 1024;

#[derive(Debug, Clone)]
pub struct FolderReply {
    pub token: u32,
    /// The response's requested-directory header, before normalization.
    pub folder: String,
    /// Original virtual paths, with all audio formats retained for review.
    pub files: Vec<File>,
}

#[must_use]
pub fn build_folder_contents_request(token: u32, folder: &str) -> Message {
    Message::new().write_int32(36).write_int32(token).write_string(folder).clone()
}

/// Only separators are normalized: a similarly named sibling is never included.
pub fn normalize_folder(folder: &str) -> Result<String, String> {
    if folder.is_empty() || folder.len() >= MAX_STRING || folder.chars().any(|c| c == '\0' || c.is_control()) {
        return Err("Invalid peer directory".into());
    }
    let clean = folder.replace('\\', "/");
    let clean = clean.trim_end_matches('/');
    if clean.is_empty() || clean.split('/').any(|part| part == "." || part == "..") {
        return Err("Invalid peer directory".into());
    }
    // One leading slash or the customary UNC prefix is valid; empty interior
    // components otherwise create an ambiguous virtual namespace.
    if clean.trim_start_matches('/').split('/').any(str::is_empty) {
        return Err("Ambiguous peer directory".into());
    }
    Ok(clean.to_string())
}

#[must_use]
pub fn folder_within_release(root: &str, directory: &str) -> bool {
    let (Ok(root), Ok(directory)) = (normalize_folder(root), normalize_folder(directory)) else { return false; };
    if directory == root { return true; }
    directory.strip_prefix(&(root + "/"))
        .is_some_and(|tail| !tail.is_empty() && tail.split('/').all(technical_directory))
}

fn artwork_directory(root: &str, directory: &str) -> bool {
    let (Ok(root), Ok(directory)) = (normalize_folder(root), normalize_folder(directory)) else { return false; };
    let Some(tail) = directory.strip_prefix(&(root + "/")) else { return false; };
    for part in tail.split('/') {
        if ["artwork", "covers", "scans"].contains(&part.to_ascii_lowercase().as_str()) { return true; }
        if !technical_directory(part) { return false; }
    }
    false
}

fn technical_directory(name: &str) -> bool {
    let normalized: String = name.chars().map(|c| if c.is_alphanumeric() { c.to_ascii_lowercase() } else { ' ' }).collect();
    let words: Vec<_> = normalized.split_whitespace().collect();
    if words.is_empty() { return false; }
    let joined = words.join(" ");
    for prefix in ["disc", "disk", "cd"] {
        if let Some(tail) = joined.strip_prefix(prefix) {
            let tail = tail.trim_start();
            let digits = tail.chars().take_while(char::is_ascii_digit).count();
            if digits > 0 && digits <= 3 {
                let rest = tail[digits..].trim_start();
                if rest.is_empty() || ["bonus", "bonus disc", "bonus tracks"].contains(&rest) { return true; }
                if let Some(total) = rest.strip_prefix("of ") {
                    if !total.is_empty() && total.len() <= 3 && total.bytes().all(|c| c.is_ascii_digit()) { return true; }
                }
                return quality_words(rest.split_whitespace());
            }
        }
    }
    quality_words(words.into_iter())
}

fn quality_words<'a>(words: impl Iterator<Item = &'a str>) -> bool {
    let mut count = 0;
    for word in words {
        count += 1;
        if ["flac", "mp3", "m4a", "ogg", "opus", "wav", "aiff", "aif", "alac", "aac", "wma", "lossless", "lossy", "web", "cd", "rip", "cdrip", "vinyl", "digital", "hi", "res", "hires", "hd", "hq", "v0", "v2", "cbr", "vbr", "bit", "bits", "khz", "hz", "kbps"].contains(&word) { continue; }
        let number = word.trim_end_matches(|c: char| c.is_ascii_alphabetic());
        let suffix = &word[number.len()..];
        if !["", "bit", "bits", "khz", "hz", "kbps"].contains(&suffix)
            || !["0", "1", "2", "16", "24", "32", "44", "48", "64", "88", "96", "128", "160", "176", "192", "224", "256", "320"].contains(&number) { return false; }
    }
    count > 0
}

struct Cursor<'a> { data: &'a [u8], offset: usize }
impl<'a> Cursor<'a> {
    fn take(&mut self, length: usize) -> Result<&'a [u8], String> {
        let end = self.offset.checked_add(length).ok_or("Invalid folder reply length")?;
        let bytes = self.data.get(self.offset..end).ok_or("Incomplete folder reply; retry this release")?;
        self.offset = end; Ok(bytes)
    }
    fn byte(&mut self) -> Result<u8, String> { Ok(self.take(1)?[0]) }
    fn u32(&mut self) -> Result<u32, String> { Ok(u32::from_le_bytes(self.take(4)?.try_into().map_err(|_| "Invalid folder reply")?)) }
    fn u64(&mut self) -> Result<u64, String> { Ok(u64::from_le_bytes(self.take(8)?.try_into().map_err(|_| "Invalid folder reply")?)) }
    fn string(&mut self) -> Result<String, String> {
        let length = self.u32()? as usize;
        if length >= MAX_STRING { return Err("Folder reply contains an oversized name".into()); }
        let bytes = self.take(length)?;
        // Legacy peers use Latin-1, as they do in ordinary search responses.
        let text = std::str::from_utf8(bytes).map_or_else(|_| bytes.iter().map(|&byte| char::from(byte)).collect(), str::to_string);
        if text.chars().any(|c| c == '\0' || c.is_control()) { return Err("Folder reply contains an invalid name".into()); }
        Ok(text)
    }
}

fn virtual_file_path(directory: &str, name: &str) -> Result<String, String> {
    let dir = normalize_folder(directory)?;
    let normalized_name = normalize_folder(name)?;
    if name.ends_with(['/', '\\']) { return Err("Folder reply contains an invalid filename".into()); }
    let full = if normalized_name.starts_with(&(dir.clone() + "/")) {
        name.to_string()
    } else {
        if normalized_name.starts_with('/') || normalized_name.contains(':') { return Err("File is outside its advertised directory".into()); }
        let separator = if directory.contains('/') && !directory.contains('\\') { '/' } else { '\\' };
        format!("{}{separator}{name}", directory.trim_end_matches(['/', '\\']))
    };
    let normalized = normalize_folder(&full)?;
    let parent = normalized.rsplit_once('/').map(|(folder, _)| folder).ok_or("Invalid peer filename")?;
    if !folder_within_release(&dir, parent) { return Err("File is outside its advertised directory".into()); }
    Ok(full)
}

fn audio(path: &str) -> bool {
    let extension = path.rsplit('.').next().unwrap_or("").to_ascii_lowercase();
    ["mp3", "flac", "m4a", "ogg", "opus", "wav", "aiff", "aif", "alac", "aac", "wma"].contains(&extension.as_str())
}

/// Fail instead of accepting a sample, a foreign folder, or a truncated listing.
pub fn parse_folder_contents(message: &mut Message) -> Result<FolderReply, String> {
    let pointer = message.get_pointer(); let size = message.get_size();
    if pointer > size || size - pointer > MAX_MESSAGE { return Err("Folder reply is too large".into()); }
    let compressed = message.get_slice(pointer, size);
    let data = deflate_strict(&compressed).map_err(|_| "Invalid compressed folder reply".to_string())?;
    let mut cursor = Cursor { data: &data, offset: 0 };
    let token = cursor.u32()?; let folder = cursor.string()?; let root = normalize_folder(&folder)?;
    let directories = cursor.u32()?;
    if directories > MAX_DIRECTORIES { return Err("Release has too many directories (128 limit)".into()); }
    let mut files = Vec::new(); let mut seen = HashSet::new(); let mut total_size = 0u64; let mut records = 0u32;
    for _ in 0..directories {
        let directory = cursor.string()?;
        let artwork = artwork_directory(&root, &directory);
        if !folder_within_release(&root, &directory) && !artwork { return Err("Peer returned a directory outside the selected release".into()); }
        let count = cursor.u32()?;
        records = records.checked_add(count).ok_or("Invalid folder file count")?;
        if records > MAX_RECORDS { return Err("Release listing has too many entries (4,000 limit)".into()); }
        for _ in 0..count {
            if cursor.byte()? != 1 { return Err("Unsupported folder file record".into()); }
            let name = cursor.string()?; let size = cursor.u64()?; let _extension = cursor.string()?;
            let attribute_count = cursor.u32()?;
            if attribute_count > 64 { return Err("Folder file has too many attributes".into()); }
            let mut attribs = HashMap::new();
            for _ in 0..attribute_count { let key = cursor.u32()?; let value = cursor.u32()?; if attribs.insert(key, value).is_some() { return Err("Folder file has duplicate attributes".into()); } }
            let path = virtual_file_path(&directory, &name)?;
            if !audio(&path) { continue; }
            if artwork { return Err("Artwork directory contains unexpected audio; review the release folder".into()); }
            if size == 0 || size > MAX_FILE_SIZE { return Err("Release contains an invalid or oversized audio file (512 MB limit)".into()); }
            if !seen.insert(normalize_folder(&path)?) { return Err("Release contains a duplicate audio path".into()); }
            if files.len() >= MAX_AUDIO { return Err("Release has more than 500 audio files".into()); }
            total_size = total_size.checked_add(size).ok_or("Invalid release size")?;
            if total_size > MAX_TOTAL_SIZE { return Err("Release exceeds the 8 GB download limit".into()); }
            files.push(File { username: String::new(), name: path, size, attribs });
        }
    }
    if cursor.offset != data.len() { return Err("Folder reply contains unexpected trailing data".into()); }
    if files.is_empty() { return Err("Peer returned no audio files for the selected folder".into()); }
    Ok(FolderReply { token, folder, files })
}

pub struct FolderContentsResponseHandler;
impl MessageHandler<PeerMessage> for FolderContentsResponseHandler {
    fn get_code(&self) -> u8 { 37 }
    fn handle(&self, message: &mut Message, sender: Sender<PeerMessage>) {
        let _ = sender.send(PeerMessage::FolderContentsReceived(parse_folder_contents(message)));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::utils::zlib::compress_stored;

    fn record(body: &mut Message, name: &str, size: u64, attributes: &[(u32, u32)]) {
        body.write_int8(1).write_string(name).write_int64(size).write_string("").write_int32(attributes.len() as u32);
        for &(key, value) in attributes { body.write_int32(key).write_int32(value); }
    }
    fn frame(data: &[u8]) -> Message {
        let built = Message::new().write_int32(37).write_raw_bytes(compress_stored(data)).clone();
        let mut message = Message::new_with_data(built.get_buffer()); message.set_pointer(8); message
    }
    fn basic() -> Message {
        let mut body = Message::new(); body.write_int32(7).write_string("Music\\Creed\\Weathered").write_int32(1).write_string("Music\\Creed\\Weathered").write_int32(1);
        record(&mut body, "06 One Last Breath.flac", 1000, &[(0, 1000), (1, 238), (4, 44100), (5, 16)]); body
    }

    #[test]
    fn request_contains_code_token_and_exact_virtual_folder() {
        let request = build_folder_contents_request(23, "@@share\\Кино\\Чёрный альбом");
        let mut decoded = Message::new_with_data(request.get_buffer()); decoded.set_pointer(4);
        assert_eq!(decoded.read_int32(), 36); assert_eq!(decoded.read_int32(), 23); assert_eq!(decoded.read_string(), "@@share\\Кино\\Чёрный альбом");
    }
    #[test]
    fn complete_folder_preserves_paths_and_duration_bitrate_attributes() {
        let reply = parse_folder_contents(&mut frame(&basic().get_data())).unwrap();
        assert_eq!(reply.token, 7); assert_eq!(reply.folder, "Music\\Creed\\Weathered"); assert_eq!(reply.files.len(), 1);
        assert_eq!(reply.files[0].name, "Music\\Creed\\Weathered\\06 One Last Breath.flac"); assert_eq!(reply.files[0].attribs.get(&1), Some(&238)); assert_eq!(reply.files[0].attribs.get(&0), Some(&1000));
    }
    #[test]
    fn discs_and_encoding_children_are_allowed_but_other_albums_are_not() {
        for directory in ["Album", "Album/CD1", "Album/Disc 02/FLAC", "Album/FLAC/24bit 96kHz", "Album/CD1 (FLAC)", "Album/320"] { assert!(folder_within_release("Album", directory), "{directory}"); }
        for directory in ["Album Live", "Album2", "Album/Other Album", "Album/../Other", "Album/CD1 Live", "Elsewhere/Album"] { assert!(!folder_within_release("Album", directory), "{directory}"); }
        assert!(normalize_folder("Album/../Other").is_err()); assert!(normalize_folder("Album//CD1").is_err());
    }
    #[test]
    fn all_audio_in_two_discs_is_kept_and_artwork_is_skipped() {
        let mut body = Message::new(); body.write_int32(9).write_string("Artist/Release").write_int32(2);
        body.write_string("Artist/Release/CD1/FLAC").write_int32(2); record(&mut body, "01 First.flac", 1000, &[]); record(&mut body, "cover.jpg", 200, &[]);
        body.write_string("Artist/Release/CD2/FLAC").write_int32(1); record(&mut body, "01 Second.flac", 2000, &[]);
        let reply = parse_folder_contents(&mut frame(&body.get_data())).unwrap(); assert_eq!(reply.files.len(), 2); assert_eq!(reply.files[1].name, "Artist/Release/CD2/FLAC/01 Second.flac");
    }
    #[test]
    fn every_truncated_body_and_decoded_trailer_is_rejected() {
        let complete = basic().get_data();
        for length in 0..complete.len() { assert!(parse_folder_contents(&mut frame(&complete[..length])).is_err(), "prefix {length}"); }
        let mut trailing = complete; trailing.push(0); assert!(parse_folder_contents(&mut frame(&trailing)).is_err());
        let mut compressed = frame(&basic().get_data()).get_data(); compressed.push(0); let mut trailing = Message::new_with_data(compressed); trailing.set_pointer(8); assert!(parse_folder_contents(&mut trailing).is_err());
    }
    #[test]
    fn foreign_directory_and_escaping_file_are_rejected() {
        for (directory, filename) in [("Artist/Release Live", "song.mp3"), ("Artist/Release", "../Other/song.mp3"), ("Artist/Release", "Different/song.mp3"), ("Artist/Release", "Artist/Other/song.mp3")] {
            let mut body = Message::new(); body.write_int32(1).write_string("Artist/Release").write_int32(1).write_string(directory).write_int32(1); record(&mut body, filename, 1000, &[]); assert!(parse_folder_contents(&mut frame(&body.get_data())).is_err());
        }
        assert_eq!(virtual_file_path("Artist/Release", "Artist/Release/song.mp3").unwrap(), "Artist/Release/song.mp3");
    }
    #[test]
    fn limits_fail_instead_of_returning_a_truncated_release() {
        for (count, size) in [(501, 1000), (17, MAX_FILE_SIZE), (1, MAX_FILE_SIZE + 1), (1, 0)] {
            let mut body = Message::new(); body.write_int32(1).write_string("Band/Release").write_int32(1).write_string("Band/Release").write_int32(count);
            for i in 0..count { record(&mut body, &format!("{i}.mp3"), size, &[]); }
            assert!(parse_folder_contents(&mut frame(&body.get_data())).is_err(), "count={count} size={size}");
        }
        let mut count = Message::new(); count.write_int32(1).write_string("Band/Release").write_int32(u32::MAX); assert!(parse_folder_contents(&mut frame(&count.get_data())).is_err());
    }
    #[test]
    fn duplicate_paths_and_attribute_ids_are_rejected() {
        let mut duplicate = basic(); duplicate.write_raw_bytes(vec![0]); assert!(parse_folder_contents(&mut frame(&duplicate.get_data())).is_err());
        let mut body = Message::new(); body.write_int32(1).write_string("Band/Release").write_int32(1).write_string("Band/Release").write_int32(2); record(&mut body, "song.mp3", 1000, &[]); record(&mut body, "song.mp3", 1000, &[]); assert!(parse_folder_contents(&mut frame(&body.get_data())).is_err());
        let mut body = Message::new(); body.write_int32(1).write_string("Band/Release").write_int32(1).write_string("Band/Release").write_int32(1); record(&mut body, "song.mp3", 1000, &[(1, 10), (1, 11)]); assert!(parse_folder_contents(&mut frame(&body.get_data())).is_err());
    }
    #[test]
    fn legacy_latin_one_name_is_preserved_like_search_results() {
        let mut body = Message::new(); body.write_int32(1).write_string("Artist/Release").write_int32(1).write_string("Artist/Release").write_int32(1).write_int8(1);
        let legacy = b"Beyonc\xe9.mp3";
        body.write_int32(legacy.len() as u32).write_raw_bytes(legacy.to_vec()).write_int64(1000).write_string("").write_int32(0);
        let reply = parse_folder_contents(&mut frame(&body.get_data())).unwrap(); assert_eq!(reply.files[0].name, "Artist/Release/Beyoncé.mp3");
    }
    #[test]
    fn hostile_string_record_and_attribute_counts_fail_before_allocating() {
        let mut oversized = Message::new(); oversized.write_int32(1).write_int32(u32::MAX); assert!(parse_folder_contents(&mut frame(&oversized.get_data())).is_err());
        let mut count = Message::new(); count.write_int32(1).write_string("Band/Release").write_int32(1).write_string("Band/Release").write_int32(u32::MAX); assert!(parse_folder_contents(&mut frame(&count.get_data())).is_err());
        let mut attributes = Message::new(); attributes.write_int32(1).write_string("Band/Release").write_int32(1).write_string("Band/Release").write_int32(1).write_int8(1).write_string("Song.mp3").write_int64(1000).write_string("").write_int32(u32::MAX); assert!(parse_folder_contents(&mut frame(&attributes.get_data())).is_err());
    }
    #[test]
    fn known_artwork_children_are_fully_parsed_and_images_ignored() {
        let mut body = Message::new(); body.write_int32(1).write_string("Band/Release").write_int32(4);
        body.write_string("Band/Release").write_int32(1); record(&mut body, "01 Song.flac", 1000, &[]);
        for directory in ["Band/Release/Artwork", "Band/Release/CD1/Covers", "Band/Release/Scans/Booklet"] { body.write_string(directory).write_int32(1); record(&mut body, "front.jpg", 100, &[]); }
        let reply = parse_folder_contents(&mut frame(&body.get_data())).unwrap(); assert_eq!(reply.files.len(), 1); assert_eq!(reply.files[0].name, "Band/Release/01 Song.flac");
    }
    #[test]
    fn audio_inside_artwork_and_malformed_art_records_are_rejected() {
        for name in ["unexpected.mp3", "../outside.jpg"] {
            let mut body = Message::new(); body.write_int32(1).write_string("Band/Release").write_int32(2).write_string("Band/Release").write_int32(1); record(&mut body, "01 Song.flac", 1000, &[]);
            body.write_string("Band/Release/Artwork").write_int32(1); record(&mut body, name, 100, &[]); assert!(parse_folder_contents(&mut frame(&body.get_data())).is_err());
        }
    }
}
