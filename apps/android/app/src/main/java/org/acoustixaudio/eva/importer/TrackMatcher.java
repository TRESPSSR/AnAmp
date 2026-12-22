package org.acoustixaudio.eva.importer;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative matching: versions and duration take precedence over fuzzy filenames. */
public final class TrackMatcher {
    private static final String[] VERSIONS={"live","remix","instrumental","karaoke","acoustic","demo","sped up","slowed","radio edit","single version","single edit","extended","original mix"};
    private static final Pattern MASTER_BRACKET=Pattern.compile("(?i)\\s*[\\(\\[][^\\)\\]]*\\b(?:remaster(?:ed)?|reissue(?:d)?|anniversary|deluxe|expanded|bonus tracks?|special edition)\\b[^\\)\\]]*[\\)\\]]");
    private static final Pattern MASTER_SUFFIX=Pattern.compile("(?i)\\s*[-–—:]\\s*(?:\\d{4}\\s+)?(?:remaster(?:ed)?|reissue(?:d)?|anniversary|deluxe|expanded|special edition)\\b.*$");
    private static final Pattern REMASTER=Pattern.compile("(?i)(?:\\b\\d{4}\\s+)?\\bremaster(?:ed)?(?:\\s+version)?(?:\\s+\\d{4})?\\b");
    private static final Pattern COLLAB=Pattern.compile("(?i)\\s*[\\(\\[]\\s*(?:feat\\.?|ft\\.?|featuring)\\s+[^\\)\\]]+[\\)\\]]");
    private static final Pattern NEUTRAL_BRACKET=Pattern.compile("(?i)\\s*[\\(\\[][^\\)\\]]*\\b(?:(?:album|lp)\\s+version|official\\s+(?:music\\s+)?(?:audio|video)|lyrics?\\s+video|audio only)\\b[^\\)\\]]*[\\)\\]]");
    private static final Pattern NEUTRAL_SUFFIX=Pattern.compile("(?i)\\s*[-–—:]\\s*(?:(?:album|lp)\\s+version|official\\s+(?:music\\s+)?(?:audio|video)|lyrics?\\s+video|audio only)\\b.*$");
    private static final Pattern NEUTRAL_TAG=Pattern.compile("(?i)\\b(?:(?:album|lp)\\s+version|official\\s+(?:music\\s+)?(?:audio|video)|lyrics?\\s+video|audio only)\\b");
    private static final Pattern VERSION_BRACKET=Pattern.compile("(?i)\\s*[\\(\\[][^\\)\\]]*\\b(?:live|remix|instrumental|karaoke|acoustic|demo|sped up|slowed|radio edit|single version|single edit|extended|original mix)\\b[^\\)\\]]*[\\)\\]]");
    private static final Pattern VERSION_SUFFIX=Pattern.compile("(?i)\\s*[-–—:]\\s*(?:live|remix|instrumental|karaoke|acoustic|demo|sped up|slowed|radio edit|single version|single edit|extended|original mix)\\b.*$");
    public static String normalize(String value){return Normalizer.normalize(value,Normalizer.Form.NFKD).replaceAll("\\p{M}","").toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").trim();}
    /** Mastering/edition labels are useful preferences, but poor Soulseek search terms. */
    public static String canonicalTitle(String value){
        Matcher bracket=MASTER_BRACKET.matcher(value);StringBuffer result=new StringBuffer();while(bracket.find()){String text=bracket.group();boolean version=false;String words=" "+normalize(text)+" ";for(String kind:VERSIONS)if(words.contains(" "+kind+" ")){version=true;break;}bracket.appendReplacement(result,Matcher.quoteReplacement(version?REMASTER.matcher(text).replaceAll(""):" "));}bracket.appendTail(result);
        String clean=MASTER_SUFFIX.matcher(result.toString()).replaceAll("");clean=COLLAB.matcher(clean).replaceAll(" ");clean=stripNeutral(clean,NEUTRAL_BRACKET);clean=stripNeutral(clean,NEUTRAL_SUFFIX);
        clean=clean.replaceAll("\\s+"," ").trim();return clean.isEmpty()?value.trim():clean;
    }
    private static String stripNeutral(String value,Pattern pattern){Matcher matcher=pattern.matcher(value);StringBuffer clean=new StringBuffer();while(matcher.find()){String part=matcher.group(),words=" "+normalize(part)+" ";boolean version=false;for(String kind:VERSIONS)if(words.contains(" "+kind+" ")){version=true;break;}matcher.appendReplacement(clean,Matcher.quoteReplacement(version?NEUTRAL_TAG.matcher(part).replaceAll(""):" "));}matcher.appendTail(clean);return clean.toString();}
    public static String canonicalAlbum(String value){return canonicalTitle(value);}
    public static String primaryArtist(String value){
        String clean=value.trim();int semicolon=clean.indexOf(';');if(semicolon>0)clean=clean.substring(0,semicolon).trim();
        return clean.replaceFirst("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+.*$","").trim();
    }
    /** Literal Unicode spelling is preserved for peers; punctuation becomes word spacing. */
    public static String trackQuery(ImportTrack wanted){return query(primaryArtist(wanted.artist)+" "+canonicalTitle(wanted.title));}
    public static String titleQuery(ImportTrack wanted){return query(canonicalTitle(wanted.title));}
    public static String albumQuery(ImportTrack wanted){if(wanted.album.trim().isEmpty()||wanted.artist.trim().isEmpty())return "";return query(primaryArtist(wanted.artist)+" "+canonicalAlbum(wanted.album));}
    public static String albumKey(ImportTrack wanted){return wanted.album.trim().isEmpty()?"":normalize(primaryArtist(wanted.artist))+"\n"+normalize(canonicalAlbum(wanted.album));}
    private static String query(String value){String clean=Normalizer.normalize(value,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}\\p{M}]+"," ").trim();return clean.length()>120?clean.substring(0,120).trim():clean;}
    private static boolean versions(String a,String b){a=" "+normalize(a)+" ";b=" "+normalize(b)+" ";for(String version:VERSIONS)if(a.contains(" "+version+" ")!=b.contains(" "+version+" "))return false;return true;}
    private static boolean duration(long a,long b){return a<=0||b<=0||Math.abs(a-b)<=Math.max(3500,Math.min(a,b)*0.018);}
    public static int local(ImportTrack wanted,ImportTrack found){
        if(!versions(wanted.title,found.title)||!duration(wanted.duration,found.duration))return 0;
        if(!wanted.isrc.isEmpty()&&!found.isrc.isEmpty())return wanted.isrc.equalsIgnoreCase(found.isrc)?100:0;
        if(!normalize(wanted.title).equals(normalize(found.title)))return 0;
        if(!wanted.artist.isEmpty()&&!normalize(wanted.artist).equals(normalize(found.artist)))return 0;
        if(wanted.artist.isEmpty()&&wanted.duration<=0)return 65;
        if(!wanted.album.isEmpty()&&!found.album.isEmpty()&&!normalize(wanted.album).equals(normalize(found.album)))return 80;
        return 100;
    }
    public static int remote(ImportTrack wanted,String path,long remoteDuration){
        String name=ImportText.baseName(path).replaceFirst("^\\d{1,3}[ ._-]+","");
        if(!remoteVersions(wanted,path)||!duration(wanted.duration,remoteDuration))return 0;
        String file=normalize(canonicalTitle(name)),whole=" "+normalize(path)+" ";String title=normalize(canonicalTitle(wanted.title)),artist=normalize(primaryArtist(wanted.artist));
        if(title.isEmpty())return 0;
        Set<String> tokens=new HashSet<>(Arrays.asList(file.split(" ")));for(String token:title.split(" "))if(!tokens.contains(token))return 0;
        boolean exact=exactRemoteTitle(wanted,path);
        boolean hasArtist=!artist.isEmpty()&&whole.contains(" "+artist+" ");
        int score=exact?70:55;
        if(hasArtist)score+=20;
        if(wanted.duration>0&&remoteDuration>0)score+=10;
        return Math.min(100,score);
    }
    public static boolean remoteVersions(ImportTrack wanted,String path){
        String versionName=normalize(ImportText.baseName(path).replaceFirst("^\\d{1,3}[ ._-]+","")),artist=normalize(primaryArtist(wanted.artist));
        if(!artist.isEmpty()){if(versionName.startsWith(artist+" "))versionName=versionName.substring(artist.length()+1);else if(versionName.endsWith(" "+artist))versionName=versionName.substring(0,versionName.length()-artist.length()-1);}return versions(wanted.title,versionName);
    }
    public static boolean remoteDuration(ImportTrack wanted,long found){return duration(wanted.duration,found);}
    /** Broad album replies need a related song title; a per-song query may show all offers. */
    public static boolean relatedRemoteTitle(ImportTrack wanted,String path){
        if(exactRemoteTitle(wanted,path))return true;String title=normalize(baseRecordingTitle(wanted.title)),file=normalize(baseRecordingTitle(ImportText.baseName(path).replaceFirst("^\\d{1,3}[ ._-]+",""))),artist=normalize(primaryArtist(wanted.artist));
        return !title.isEmpty()&&(file.equals(title)||(!artist.isEmpty()&&(file.equals(artist+" "+title)||file.equals(title+" "+artist))));
    }
    private static String baseRecordingTitle(String value){return VERSION_SUFFIX.matcher(VERSION_BRACKET.matcher(canonicalTitle(value)).replaceAll(" ")).replaceAll("");}
    public static boolean remoteArtist(ImportTrack wanted,String path){String artist=normalize(primaryArtist(wanted.artist));return artist.isEmpty()||(" "+normalize(path)+" ").contains(" "+artist+" ");}
    public static boolean exactRemoteTitle(ImportTrack wanted,String path){
        String name=ImportText.baseName(path).replaceFirst("^\\d{1,3}[ ._-]+","");String file=normalize(canonicalTitle(name)),title=normalize(canonicalTitle(wanted.title)),artist=normalize(primaryArtist(wanted.artist));
        return !title.isEmpty()&&(file.equals(title)||(!artist.isEmpty()&&(file.equals(artist+" "+title)||file.equals(title+" "+artist))));
    }
    public static boolean albumInPath(ImportTrack wanted,String path){
        String album=normalize(canonicalAlbum(wanted.album)),artist=normalize(primaryArtist(wanted.artist));if(album.isEmpty())return false;String[] pieces=path.replace('\\','/').split("/");
        for(int i=0;i<pieces.length-1;i++){String folder=normalize(canonicalAlbum(pieces[i]));if(folder.equals(album))return true;folder=folder.replaceFirst("^\\d{4} ","");if(!artist.isEmpty()&&folder.startsWith(artist+" "))folder=folder.substring(artist.length()+1);
            if(folder.equals(album))return true;if(folder.startsWith(album+" ")&&folder.substring(album.length()+1).matches("(?:(?:flac|mp3|wav|aiff|alac|aac|ogg|opus|lossless|cd|disc|bit|bits|khz|kbps|\\d+)[ ]*)+"))return true;
        }return false;
    }
    public static boolean sameMastering(ImportTrack wanted,String path){String original=normalize(wanted.title),file=normalize(ImportText.baseName(path));return !original.equals(normalize(canonicalTitle(wanted.title)))&&(" "+file+" ").contains(" "+original+" ");}
    public static ImportTrack bestLocal(ImportTrack wanted,List<ImportTrack> files){
        ImportTrack best=null;int score=0;boolean ambiguous=false;
        for(ImportTrack found:files){int current=local(wanted,found);if(current>score){score=current;best=found;ambiguous=false;}else if(current==score&&score>=90&&best!=null&&!best.uri.equals(found.uri)&&!normalize(best.album).equals(normalize(found.album)))ambiguous=true;}
        return score>=90&&!ambiguous?best:null;
    }
    /** Bounded Levenshtein edit distance (returns maxDist+1 when exceeded) for typo-tolerant matching. */
    public static int boundedEditDistance(String a,String b,int maxDist){
        if(a.equals(b))return 0;int n=a.length(),m=b.length();if(Math.abs(n-m)>maxDist)return maxDist+1;if(n==0)return m;if(m==0)return n;
        int[] prev=new int[m+1],curr=new int[m+1];for(int j=0;j<=m;j++)prev[j]=j;
        for(int i=1;i<=n;i++){curr[0]=i;int rowMin=curr[0];char ca=a.charAt(i-1);for(int j=1;j<=m;j++){int cost=ca==b.charAt(j-1)?0:1;int d=Math.min(Math.min(curr[j-1]+1,prev[j]+1),prev[j-1]+cost);curr[j]=d;if(d<rowMin)rowMin=d;}if(rowMin>maxDist)return maxDist+1;int[] tmp=prev;prev=curr;curr=tmp;}
        return prev[m];
    }
    /** Fuzzy local matcher tolerating remaster tags, minor typos (e.g. Mettalica), and swapped tokens. */
    public static int smartLocalScore(ImportTrack wanted,ImportTrack found){
        if(!versions(wanted.title,found.title)||!duration(wanted.duration,found.duration))return 0;
        int exact=local(wanted,found);if(exact>0)return exact;
        String wTitle=normalize(canonicalTitle(wanted.title)),fTitle=normalize(canonicalTitle(found.title));
        if(wTitle.isEmpty()||fTitle.isEmpty())return 0;
        int titleScore=fuzzyTextScore(wTitle,fTitle);if(titleScore<65)return 0;
        String wArtist=normalize(primaryArtist(wanted.artist)),fArtist=normalize(primaryArtist(found.artist));
        int artistScore;
        if(wArtist.isEmpty()||fArtist.isEmpty()){
            artistScore=(!wArtist.isEmpty()&&(" "+normalize(found.title)+" "+normalize(found.album)+" ").contains(" "+wArtist+" "))?90:72;
        }else{
            artistScore=fuzzyTextScore(wArtist,fArtist);
            if(artistScore<68)return 0;
        }
        int total=(titleScore*68+artistScore*32)/100;
        if(wanted.duration>0&&found.duration>0)total=Math.min(100,total+4);
        return Math.min(100,total);
    }
    private static int fuzzyTextScore(String a,String b){
        if(a.equals(b))return 100;
        int maxDist=Math.min(3,Math.max(1,Math.min(a.length(),b.length())/4));
        int ed=boundedEditDistance(a,b,maxDist);
        if(ed<=maxDist)return Math.max(82,100-ed*6);
        String[] ta=a.split(" "),tb=b.split(" ");
        int hits=0;
        for(String wa:ta){
            if(wa.isEmpty())continue;
            boolean ok=false;int wDist=wa.length()>=5?1:0;
            for(String wb:tb){if(wa.equals(wb)||(wDist>0&&boundedEditDistance(wa,wb,wDist)<=wDist)){ok=true;break;}}
            if(ok)hits++;
        }
        if(hits==0)return 0;
        int cov=(hits*100)/Math.max(ta.length,tb.length);
        if(hits==ta.length&&Math.abs(ta.length-tb.length)<=1)return Math.max(84,cov);
        return cov;
    }
}
