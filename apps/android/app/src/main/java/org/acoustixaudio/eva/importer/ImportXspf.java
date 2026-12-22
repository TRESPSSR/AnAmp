package org.acoustixaudio.eva.importer;

import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;

/** Bounded XSPF metadata import with no external entities or remote audio playback. */
public final class ImportXspf {
    public static List<ImportTrack> read(String text)throws Exception {
        if(text.length()>ImportText.MAX_BYTES)throw new IOException("Playlist file is too large");
        if(text.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")||text.toUpperCase(Locale.ROOT).contains("<!ENTITY"))throw new IOException("Playlist XML must not contain document types or entities");
        XmlPullParser parser=Xml.newPullParser();parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES,true);parser.setInput(new StringReader(text));
        List<ImportTrack> rows=new ArrayList<>();ImportTrack track=null;boolean playlist=false;
        for(int event=parser.next();event!=XmlPullParser.END_DOCUMENT;event=parser.next()){
            if(parser.getDepth()>32)throw new IOException("Playlist XML is nested too deeply");
            if(event==XmlPullParser.START_TAG){
                String tag=parser.getName();if(parser.getDepth()==1){if(!tag.equals("playlist"))throw new IOException("Choose an XSPF playlist file");playlist=true;}
                if(tag.equals("track")){track=new ImportTrack();continue;}
                if(track==null)continue;
                if(Arrays.asList("title","creator","album","duration","identifier","location","trackNum").contains(tag)){
                    String value=parser.nextText().trim();
                    switch(tag){case "title":track.title=value;break;case "creator":track.artist=value;break;case "album":track.album=value;break;case "identifier":track.sourceId=value;break;case "location":if(ImportText.isLocalUri(value))track.uri=value;break;case "duration":try{track.duration=Math.max(0,Long.parseLong(value));}catch(NumberFormatException ignored){}break;case "trackNum":try{track.number=Math.max(0,Integer.parseInt(value));}catch(NumberFormatException ignored){}break;}
                }
            }else if(event==XmlPullParser.END_TAG&&parser.getName().equals("track")&&track!=null){if(!track.title.isEmpty()){track.ordinal=rows.size();rows.add(track);if(rows.size()>ImportText.MAX_TRACKS)throw new IOException("Playlist has more than 10,000 songs");}track=null;}
        }
        if(!playlist||rows.isEmpty())throw new IOException("No songs found in the XSPF playlist");return rows;
    }
}
