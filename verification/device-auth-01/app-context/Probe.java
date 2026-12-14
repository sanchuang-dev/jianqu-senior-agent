package cn.sanchuang.jianqu.authprobe;
import android.app.Instrumentation;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Process;
import android.provider.Settings;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.*;
import java.nio.file.*;
import java.security.KeyStore;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

public class Probe extends Instrumentation {
  private String phase;
  @Override public void onCreate(Bundle args) { super.onCreate(args); phase=args.getString("phase",""); start(); }
  private void require(boolean ok,String msg) { if(!ok) throw new AssertionError(msg); }
  @Override public void onStart() {
    Bundle out=new Bundle();
    try {
      Context c=getTargetContext();
      int boot=Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT,-1);
      long now=SystemClock.elapsedRealtime();
      require(boot>=0 && now>0,"app-context boot/time unavailable");
      AtomicFile f=new AtomicFile(new File(c.getFilesDir(),"anchor"));
      KeyStore ks=KeyStore.getInstance("AndroidKeyStore"); ks.load(null);
      String alias="auth01_probe_only";
      if("write".equals(phase)){
        require(!ks.containsAlias(alias),"unexpected existing key");
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build());
        SecretKey key=kg.generateKey();
        ByteArrayOutputStream b=new ByteArrayOutputStream(); DataOutputStream p=new DataOutputStream(b);
        p.writeInt(boot); p.writeLong(now); p.writeInt(Process.myPid()); p.flush();
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE,key);
        byte[] enc=cipher.doFinal(b.toByteArray()),iv=cipher.getIV();
        require(iv.length==12,"unexpected IV");
        FileOutputStream stream=f.startWrite();
        try { stream.write(iv); stream.write(enc); f.finishWrite(stream); } catch(Exception ex){f.failWrite(stream);throw ex;}
        out.putString("result","PASS write boot="+boot+" elapsed="+now+" pid="+Process.myPid()+" AES-GCM AtomicFile");
      } else if("read".equals(phase)){
        SecretKey key=(SecretKey)ks.getKey(alias,null); require(key!=null,"missing key");
        byte[] stored=f.readFully(); require(stored.length>28,"invalid state");
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,stored,0,12));
        DataInputStream p=new DataInputStream(new ByteArrayInputStream(cipher.doFinal(stored,12,stored.length-12)));
        int oldBoot=p.readInt(); long anchor=p.readLong(); int oldPid=p.readInt();
        require(oldPid!=Process.myPid(),"process did not restart");
        require(oldBoot==boot && now>=anchor,"not same boot or clock regressed");
        require(now-anchor<86400000L,"expired");
        stored[stored.length-1]^=1;
        boolean rejected=false;
        try { Cipher bad=Cipher.getInstance("AES/GCM/NoPadding"); bad.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,stored,0,12)); bad.doFinal(stored,12,stored.length-12); }
        catch(AEADBadTagException expected){rejected=true;}
        require(rejected,"tampered persisted anchor accepted");
        out.putString("result","PASS read boot="+boot+" elapsed="+now+" delta_ms="+(now-anchor)+" old_pid="+oldPid+" new_pid="+Process.myPid()+" tamper_rejected=true");
      } else throw new AssertionError("unknown phase");
      finish(-1,out);
    } catch(Throwable t){out.putString("failure",t.toString());finish(0,out);}
  }
}

