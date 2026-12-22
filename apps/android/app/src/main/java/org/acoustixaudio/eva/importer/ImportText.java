package org.acoustixaudio.eva.importer;

import java.io.IOException;
import java.util.*;

/** UTF-8 playlist files; quoted CSV fields, embedded newlines and intentional duplicates survive. */
public final class ImportText {
    public static final int MAX_TRACKS=10000, MAX_BYTES=4*1024*1024;
    public static List<ImportTrack> csv(String input)throws IOException {
        if(input.length()>MAX_BYTES)throw new IOException("Playlist file is too large (4 MB limit)");
        input=input.replaceFirst("^\uFEFF","");
        String first=input.split("\n",2)[0];char delimiter=first.indexOf('\t')>=0&&first.indexOf(',')<0&&first.indexOf(';')<0?'\t':(first.indexOf(';')>=0&&first.indexOf(',')<0?';':',');
        List<List<String>> rows=new ArrayList<>();List<String> row=new ArrayList<>();StringBuilder cell=new StringBuilder();boolean quoted=false;
        for(int i=0;i<input.length();i++){
            char c=input.charAt(i);
            if(c=='"'){
                if(quoted&&i+1<input.length()&&input.charAt(i+1)=='"'){cell.append('"');i++;}
                else if(quoted||cell.length()==0)quoted=!quoted;else cell.append(c);
            }else if(!quoted&&(c==delimiter||c=='\n'||c=='\r')){
                row.add(cell.toString());cell.setLength(0);
                if(c!=delimiter){if(c=='\r'&&i+1<input.length()&&input.charAt(i+1)=='\n')i++;rows.add(row);row=new ArrayList<>();if(rows.size()>MAX_TRACKS+1)throw new IOException("Playlist has more than 10,000 songs");}
            }else cell.append(c);
        }
        if(quoted)throw new IOException("A quoted CSV field is unfinished");
        if(cell.length()>0||!row.isEmpty()){row.add(cell.toString());rows.add(row);}
        if(rows.size()<2)throw new IOException("CSV needs a header and at least one song");
        List<String> headers=new ArrayList<>();for(String h:rows.get(0))headers.add(h.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]",""));
        int title=column(headers,"trackname","tracktitle","title","song","name"),artist=column(headers,"artistnames","artistname","artist","artists","performer"),album=column(headers,"albumname","album","albumtitle");
        if(title<0)throw new IOException("CSV must contain a Title or Track Name column");
        int ms=column(headers,"durationms","trackdurationms"),seconds=column(headers,"duration","durationseconds","length"),isrc=column(headers,"isrc"),uri=column(headers,"uri","file","path"),source=column(headers,"trackuri","spotifyuri","url"),disc=column(headers,"discnumber","disc"),track=column(headers,"tracknumber","track");
        List<ImportTrack> tracks=new ArrayList<>();
        for(int i=1;i<rows.size();i++){
            row=rows.get(i);String name=get(row,title);if(name.isEmpty())continue;
            ImportTrack t=new ImportTrack(name,get(row,artist),ms>=0?integer(get(row,ms)):ImportTrack.duration(get(row,seconds)));t.album=get(row,album);t.isrc=get(row,isrc);t.sourceId=get(row,source);t.disc=(int)integer(get(row,disc));t.number=(int)integer(get(row,track));
            String local=get(row,uri);if(isLocalUri(local))t.uri=local;
            t.ordinal=tracks.size();tracks.add(t);if(tracks.size()>MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        if(tracks.isEmpty())throw new IOException("No songs found in the CSV");return tracks;
    }
    public static List<ImportTrack> m3u(String input)throws IOException {
        List<ImportTrack> tracks=new ArrayList<>();String label="";long duration=0;
        for(String line:input.replaceFirst("^\uFEFF","").split("\r?\n")){
            line=line.trim();if(line.startsWith("#EXTINF:")){int comma=line.indexOf(',');if(comma>0){duration=ImportTrack.duration(line.substring(8,comma));label=line.substring(comma+1).trim();}continue;}
            if(line.isEmpty()||line.startsWith("#"))continue;
            String title=label.isEmpty()?baseName(line):label,artist="";int sep=title.indexOf(" - ");if(sep>0){artist=title.substring(0,sep);title=title.substring(sep+3);}
            ImportTrack t=new ImportTrack(title,artist,Math.max(0,duration));t.sourceId=line;if(isLocalUri(line))t.uri=line;t.ordinal=tracks.size();tracks.add(t);label="";duration=0;
            if(tracks.size()>MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        if(tracks.isEmpty())throw new IOException("No songs found in the M3U");return tracks;
    }
    public static List<ImportTrack> pls(String input)throws IOException {
        Map<Integer,String> files=new LinkedHashMap<>(),titles=new LinkedHashMap<>(),lengths=new LinkedHashMap<>();
        for(String raw:input.replaceFirst("^\uFEFF","").split("\r?\n")){
            String line=raw.trim();int eq=line.indexOf('=');
            if(eq<=0)continue;
            String k=line.substring(0,eq).trim().toLowerCase(Locale.ROOT),v=line.substring(eq+1).trim();
            if(k.matches("file\\d+"))files.put(Integer.parseInt(k.substring(4)),v);
            else if(k.matches("title\\d+"))titles.put(Integer.parseInt(k.substring(5)),v);
            else if(k.matches("length\\d+"))lengths.put(Integer.parseInt(k.substring(6)),v);
        }
        Set<Integer> indices=new TreeSet<>();
        indices.addAll(files.keySet());indices.addAll(titles.keySet());
        List<ImportTrack> tracks=new ArrayList<>();
        for(Integer idx:indices){
            String f=files.getOrDefault(idx,""),label=titles.getOrDefault(idx,"");
            String rawTitle=label.isEmpty()?baseName(f):label,artist="";
            if(rawTitle.isEmpty())continue;
            for(String sep:new String[]{" — "," – "," - "}){int n=rawTitle.indexOf(sep);if(n>0){artist=rawTitle.substring(0,n).trim();rawTitle=rawTitle.substring(n+sep.length()).trim();break;}}
            long dur=0;String len=lengths.getOrDefault(idx,"");
            try{long sec=Long.parseLong(len);if(sec>0)dur=sec*1000L;}catch(NumberFormatException ignored){}
            ImportTrack t=new ImportTrack(rawTitle,artist,dur);t.sourceId=f;if(isLocalUri(f))t.uri=f;
            t.ordinal=tracks.size();tracks.add(t);if(tracks.size()>MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        if(tracks.isEmpty())throw new IOException("No songs found in the PLS");return tracks;
    }
    public static List<ImportTrack> cue(String input)throws IOException {
        List<ImportTrack> tracks=new ArrayList<>();
        String albumPerformer="",albumTitle="";
        String curTitle="",curPerformer="",curFile="";int curTrackNum=0;boolean inTrack=false;
        for(String raw:input.replaceFirst("^\uFEFF","").split("\r?\n")){
            String line=raw.trim();
            if(line.isEmpty())continue;
            if(line.regionMatches(true,0,"TRACK ",0,6)){
                if(inTrack&&!curTitle.isEmpty()){
                    ImportTrack t=new ImportTrack(curTitle,curPerformer.isEmpty()?albumPerformer:curPerformer,0);
                    t.album=albumTitle;t.number=curTrackNum;t.sourceId=curFile;t.ordinal=tracks.size();
                    tracks.add(t);if(tracks.size()>MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
                }
                inTrack=true;curTitle="";curPerformer="";
                String[] parts=line.split("\\s+");curTrackNum=parts.length>1?(int)integer(parts[1]):tracks.size()+1;
            }else if(line.regionMatches(true,0,"FILE ",0,5)){
                curFile=unquoteCue(line.substring(5));
            }else if(line.regionMatches(true,0,"TITLE ",0,6)){
                String val=unquoteCue(line.substring(6));
                if(inTrack)curTitle=val;else albumTitle=val;
            }else if(line.regionMatches(true,0,"PERFORMER ",0,10)){
                String val=unquoteCue(line.substring(10));
                if(inTrack)curPerformer=val;else albumPerformer=val;
            }
        }
        if(inTrack&&!curTitle.isEmpty()){
            ImportTrack t=new ImportTrack(curTitle,curPerformer.isEmpty()?albumPerformer:curPerformer,0);
            t.album=albumTitle;t.number=curTrackNum;t.sourceId=curFile;t.ordinal=tracks.size();
            tracks.add(t);if(tracks.size()>MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");
        }
        if(tracks.isEmpty())throw new IOException("No songs found in the CUE sheet");return tracks;
    }
    private static String unquoteCue(String s){
        s=s.trim();
        if(s.startsWith("\"")){int end=s.indexOf('"',1);if(end>0)return s.substring(1,end).trim();}
        return s.replaceAll("\\s+(?:WAVE|MP3|FLAC|AIFF|BINARY)$","").trim();
    }
    public static String baseName(String path){String name=path.replace('\\','/');name=name.substring(name.lastIndexOf('/')+1);int dot=name.lastIndexOf('.');return dot>0?name.substring(0,dot):name;}
    public static List<ImportTrack> requests(String input)throws IOException {
        return plain(input,200);
    }
    public static List<ImportTrack> plain(String input,int limit)throws IOException {
        List<ImportTrack> tracks=new ArrayList<>();if(input.length()>MAX_BYTES)throw new IOException("Song list is too large");
        for(String line:input.replaceFirst("^\uFEFF","").split("\\r?\\n")){
            line=line.trim();if(line.isEmpty())continue;String title=line,artist="";
            for(String separator:new String[]{" — "," – "," - ","\t"}){int n=line.indexOf(separator);if(n>0){artist=line.substring(0,n).trim();title=line.substring(n+separator.length()).trim();break;}}
            if(title.isEmpty())throw new IOException("Enter a song title after the artist");if(title.length()>512||artist.length()>256)throw new IOException("A song name is too long");
            ImportTrack track=new ImportTrack(title,artist,0);track.ordinal=tracks.size();tracks.add(track);if(tracks.size()>limit)throw new IOException(limit==200?"Add up to 200 songs at once, or import a file for longer lists":"Playlist has more than 10,000 songs");
        }
        if(tracks.isEmpty())throw new IOException("Add at least one song");return tracks;
    }
    public static boolean isLocalUri(String uri){return uri.startsWith("content://")||uri.startsWith("file://");}
    private static int column(List<String> headers,String...choices){for(String choice:choices){int i=headers.indexOf(choice);if(i>=0)return i;}return -1;}
    private static String get(List<String> row,int i){return i>=0&&i<row.size()?row.get(i).trim():"";}
    private static long integer(String text){try{return Math.max(0,Long.parseLong(text));}catch(Exception ignored){return 0;}}
}
