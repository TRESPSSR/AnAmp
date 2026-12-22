package org.acoustixaudio.eva.importer;

import org.json.JSONObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** This class is referenced only in :imports, never during player startup. */
public final class SoulseekNative {
    static {System.loadLibrary("amp_import");}
    private static native byte[] nativeCall(byte[] request);
    public static JSONObject call(JSONObject request)throws Exception {
        byte[] response=nativeCall(request.toString().getBytes(StandardCharsets.UTF_8));if(response==null)throw new IOException("The import engine is unavailable");JSONObject result=new JSONObject(new String(response,StandardCharsets.UTF_8));if(!result.optBoolean("ok"))throw new IOException(result.optString("error","The import could not finish"));return result;
    }
}
