package org.acoustixaudio.eva.importer;

import android.content.Context;
import android.security.keystore.*;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** Account details never enter intents, logs, backup or the playlist database. */
public final class ImportCredentials {
    private static final String ALIAS="amp.soulseek.v1";
    private static AtomicFile file(Context c){return new AtomicFile(new File(c.getNoBackupFilesDir(),"soulseek.account"));}
    private static javax.crypto.SecretKey key()throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);if(ks.containsAlias(ALIAS))return (javax.crypto.SecretKey)ks.getKey(ALIAS,null);
        KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");generator.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());return generator.generateKey();
    }
    public static void save(Context context,String user,String password)throws Exception {
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.ENCRYPT_MODE,key());byte[] secret=new JSONObject().put("user",user).put("password",password).toString().getBytes(StandardCharsets.UTF_8);byte[] encrypted=cipher.doFinal(secret);byte[] iv=cipher.getIV();AtomicFile target=file(context);FileOutputStream out=null;
        try{out=target.startWrite();out.write(iv.length);out.write(iv);out.write(encrypted);target.finishWrite(out);}catch(Exception e){if(out!=null)target.failWrite(out);throw e;}finally{java.util.Arrays.fill(secret,(byte)0);}
    }
    public static JSONObject read(Context context)throws Exception {
        try(InputStream in=file(context).openRead()){
            int size=in.read();if(size!=12)throw new IOException("Re-enter your Soulseek account");byte[] iv=new byte[size];if(in.read(iv)!=size)throw new IOException("Re-enter your Soulseek account");ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[1024];int n;while((n=in.read(buffer))!=-1){if(bytes.size()>8192)throw new IOException("Account data is invalid");bytes.write(buffer,0,n);}Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");cipher.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,iv));byte[] plain=cipher.doFinal(bytes.toByteArray());try{return new JSONObject(new String(plain,StandardCharsets.UTF_8));}finally{java.util.Arrays.fill(plain,(byte)0);}
        }
    }
    public static boolean exists(Context c){return file(c).getBaseFile().exists();}
    public static void clear(Context c){file(c).delete();}
}
