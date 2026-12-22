package org.acoustixaudio.eva.importer;


/** Catalog entries can exist without audio. Only entries with a local URI reach the player. */
public final class ImportTrack {
    public String id="", title="", artist="", album="", isrc="", sourceId="", uri="", state="missing", peer="", path="", error="", candidates="[]", qualityBadge="";
    public long duration, size, bytes;
    public long speed;
    public int queue=-1;
    public int disc, number, ordinal;
    public ImportTrack() {}
    public ImportTrack(String title,String artist,long duration){this.title=title;this.artist=artist;this.duration=duration;}
    public boolean ready(){return !uri.isEmpty()&&(state.equals("local")||state.equals("done"));}
    public static long duration(String text){
        try {
            if(text.contains(":")){String[] parts=text.split(":");long result=0;for(String part:parts)result=result*60+Long.parseLong(part.trim());return result*1000;}
            return Math.round(Double.parseDouble(text.trim())*1000);
        }catch(Exception ignored){return 0;}
    }
}
