package org.acoustixaudio.eva.importer;

import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import org.json.JSONObject;
import java.io.File;
import java.util.Locale;

/** Concise uppercase Winamp-style quality badges (e.g. SLSK · FLAC, YT · OPUS 160, SC · MP3 128). */
public final class QualityBadge {
    private QualityBadge() {}

    public static String fromSoulseekCandidate(JSONObject candidate) {
        if (candidate == null) return "";
        String path = candidate.optString("path", "");
        String ext = ImportCandidates.extension(path).toUpperCase(Locale.ROOT);
        if (ext.isEmpty()) return "SLSK";
        if (ext.equals("AIF")) ext = "AIFF";
        if (ImportCandidates.lossless(path)) {
            int bitrate = candidate.optInt("bitrate", 0);
            if (bitrate > 200) return "SLSK · " + ext + " " + bitrate;
            long size = candidate.optLong("size", 0L);
            long dur = candidate.optLong("duration", 0L);
            if (size > 0 && dur > 1000L) {
                int kbps = (int) Math.round((size * 8.0) / (dur / 1000.0) / 1000.0);
                if (kbps > 200) return "SLSK · " + ext + " " + kbps;
            }
            return "SLSK · " + ext;
        }
        int bitrate = candidate.optInt("bitrate", 0);
        if (bitrate <= 0) {
            long size = candidate.optLong("size", 0L);
            long dur = candidate.optLong("duration", 0L);
            if (size > 0 && dur > 1000L) {
                bitrate = snapKbps((int) Math.round((size * 8.0) / (dur / 1000.0) / 1000.0));
            }
        }
        return bitrate > 0 ? ("SLSK · " + ext + " " + bitrate) : ("SLSK · " + ext);
    }

    public static String fromYouTubeStream(String ext, int bitrateBps, boolean muxed) {
        String codec = (".webm".equalsIgnoreCase(ext) || ".opus".equalsIgnoreCase(ext)) ? "OPUS" : "AAC";
        int rawKbps = bitrateBps > 0
            ? Math.round(bitrateBps / 1000f)
            : (".webm".equalsIgnoreCase(ext) ? 160 : (muxed ? 96 : 128));
        int kbps = snapKbps(rawKbps);
        return "YT · " + codec + (kbps > 0 ? " " + kbps : "");
    }

    public static String codecFromPathOrMime(String pathOrName, String mime) {
        String lowMime = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (lowMime.contains("opus") || lowMime.contains("webm")) return "OPUS";
        if (lowMime.contains("vorbis") || lowMime.contains("ogg")) return "OGG";
        if (lowMime.contains("flac")) return "FLAC";
        if (lowMime.contains("mpeg") || lowMime.contains("mp3")) return "MP3";
        if (lowMime.contains("mp4") || lowMime.contains("aac") || lowMime.contains("latm")) return "AAC";
        if (lowMime.contains("raw") || lowMime.contains("wav") || lowMime.contains("pcm")) return "WAV";
        String ext = ImportCandidates.extension(pathOrName == null ? "" : pathOrName).toUpperCase(Locale.ROOT);
        if (ext.equals("WEBM") || ext.equals("OPUS")) return "OPUS";
        if (ext.equals("M4A") || ext.equals("AAC")) return "AAC";
        if (ext.equals("AIF")) return "AIFF";
        return ext;
    }

    public static String inspectAudioFile(File file, String sourcePrefix, long knownDurationMs) {
        String src = (sourcePrefix == null || sourcePrefix.isEmpty()) ? "LOCAL" : sourcePrefix.toUpperCase(Locale.ROOT);
        if (file == null || !file.isFile()) return src;
        String mime = "";
        int reportedBitrate = 0;
        long durMs = knownDurationMs;
        try {
            MediaExtractor ex = new MediaExtractor();
            try {
                ex.setDataSource(file.getAbsolutePath());
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat fmt = ex.getTrackFormat(i);
                    String m = fmt.getString(MediaFormat.KEY_MIME);
                    if (m != null && m.startsWith("audio/")) {
                        mime = m;
                        if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            reportedBitrate = fmt.getInteger(MediaFormat.KEY_BIT_RATE);
                        }
                        if (durMs <= 0 && fmt.containsKey(MediaFormat.KEY_DURATION)) {
                            durMs = fmt.getLong(MediaFormat.KEY_DURATION) / 1000L;
                        }
                        break;
                    }
                }
            } finally {
                ex.release();
            }
        } catch (Throwable ignored) {}

        if (durMs <= 0) {
            try (MediaMetadataRetriever r = new MediaMetadataRetriever()) {
                r.setDataSource(file.getAbsolutePath());
                String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durMs = Long.parseLong(d);
                if (reportedBitrate <= 0) {
                    String br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE);
                    if (br != null) reportedBitrate = Integer.parseInt(br);
                }
            } catch (Throwable ignored) {}
        }

        String codec = codecFromPathOrMime(file.getName(), mime);
        if (codec.isEmpty()) return src;
        int kbps = reportedBitrate > 0 ? Math.round(reportedBitrate / 1000f) : 0;
        if (kbps <= 0 && durMs > 1000L && file.length() > 0L) {
            kbps = (int) Math.round((file.length() * 8.0) / (durMs / 1000.0) / 1000.0);
        }
        boolean isLossless = "FLAC".equals(codec) || "WAV".equals(codec) || "AIFF".equals(codec) || "ALAC".equals(codec);
        if (!isLossless && kbps > 0) {
            kbps = snapKbps(kbps);
        }
        return kbps > 0 ? (src + " · " + codec + " " + kbps) : (src + " · " + codec);
    }

    public static String resolveForTrack(ImportTrack t) {
        if (t == null) return "";
        if (t.qualityBadge != null && !t.qualityBadge.trim().isEmpty()) {
            return t.qualityBadge.trim();
        }
        String src;
        if ("soundcloud".equals(t.peer) || (t.sourceId != null && t.sourceId.startsWith("soundcloud:"))) {
            src = "SC";
        } else if (t.sourceId != null && t.sourceId.startsWith("youtube:")) {
            src = "YT";
        } else if (t.peer != null && !t.peer.trim().isEmpty()) {
            src = "SLSK";
        } else if (t.ready()) {
            src = "LOCAL";
        } else {
            return "";
        }

        String codec = codecFromPathOrMime(!t.path.isEmpty() ? t.path : t.uri, "");
        if (codec.isEmpty() && "YT".equals(src)) codec = t.ready() ? "OPUS" : "OPUS ~160";
        if (codec.isEmpty() && "SC".equals(src)) codec = "MP3";
        if (codec.isEmpty()) return src;

        if (t.ready() && t.size > 0L && t.duration > 1000L && !codec.contains("~")) {
            int kbps = (int) Math.round((t.size * 8.0) / (t.duration / 1000.0) / 1000.0);
            boolean lossless = "FLAC".equals(codec) || "WAV".equals(codec) || "AIFF".equals(codec) || "ALAC".equals(codec);
            if (!lossless) kbps = snapKbps(kbps);
            if (kbps > 0) return src + " · " + codec + " " + kbps;
        }
        return src + " · " + codec;
    }

    static int snapKbps(int kbps) {
        if (kbps <= 0) return 0;
        if (kbps >= 58 && kbps <= 70) return 64;
        if (kbps >= 88 && kbps <= 104) return 96;
        if (kbps >= 120 && kbps <= 136) return 128;
        if (kbps >= 150 && kbps <= 170) return 160;
        if (kbps >= 184 && kbps <= 200) return 192;
        if (kbps >= 246 && kbps <= 266) return 256;
        if (kbps >= 308 && kbps <= 332) return 320;
        return kbps;
    }
}
