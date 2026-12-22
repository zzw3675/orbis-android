package com.xiaojia.profilebrowser;
import android.content.Context;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
public class Store {
    public static class Env {
        public String id="",name="",account="",url="https://hark.com",node="",proxy="",group="",lastIp="";
        public boolean fingerprint=false; public long seed=1; public int slot=0;
        JSONObject toJson(){try{JSONObject o=new JSONObject();o.put("id",id);o.put("name",name);o.put("account",account);o.put("url",url);o.put("node",node);o.put("proxy",proxy);o.put("group",group);o.put("lastIp",lastIp);o.put("fingerprint",fingerprint);o.put("seed",seed);o.put("slot",slot);return o;}catch(Exception e){return new JSONObject();}}
        static Env fromJson(JSONObject o){Env e=new Env();e.id=o.optString("id");e.name=o.optString("name");e.account=o.optString("account");e.url=o.optString("url","https://hark.com");e.node=o.optString("node");e.proxy=o.optString("proxy");e.group=o.optString("group");e.lastIp=o.optString("lastIp");e.fingerprint=o.optBoolean("fingerprint",false);e.seed=o.optLong("seed",1);e.slot=o.optInt("slot",0);return e;}
    }
    public static String globalNode(Context c){
        return c.getSharedPreferences("settings",Context.MODE_PRIVATE).getString("globalNode","");
    }
    public static void setGlobalNode(Context c,String node){
        c.getSharedPreferences("settings",Context.MODE_PRIVATE).edit()
            .putString("globalNode",node==null?"":node).apply();
    }
    public static class LibNode {
        public String id="",name="",link="";
        JSONObject toJson(){try{JSONObject o=new JSONObject();o.put("id",id);o.put("name",name);o.put("link",link);return o;}catch(Exception e){return new JSONObject();}}
        static LibNode fromJson(JSONObject o){LibNode n=new LibNode();n.id=o.optString("id");n.name=o.optString("name");n.link=o.optString("link");return n;}
    }
    static File libFile(Context c){return new File(c.getFilesDir(),"nodes.json");}
    public static List<LibNode> loadLib(Context c){
        List<LibNode> out=new ArrayList<>();
        try{File f=libFile(c);if(!f.exists())return out;
            String t=new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);
            JSONArray a=new JSONArray(t);for(int i=0;i<a.length();i++)out.add(LibNode.fromJson(a.getJSONObject(i)));
        }catch(Exception ignored){}
        return out;
    }
    public static void saveLib(Context c,List<LibNode> nodes){
        try{JSONArray a=new JSONArray();for(LibNode n:nodes)a.put(n.toJson());
            writeAtomic(libFile(c),a.toString());
        }catch(Exception ignored){}
    }
    // 原子写：先写临时文件再改名，多进程并发/写一半被杀不会留下半截 JSON
    // （半截文件会被 load 当空列表，随后一次保存就把环境/节点全清掉）。
    static synchronized void writeAtomic(File f,String text) throws Exception {
        File tmp=new File(f.getParentFile(),f.getName()+".tmp"+android.os.Process.myPid());
        java.nio.file.Files.write(tmp.toPath(),text.getBytes(StandardCharsets.UTF_8));
        if(!tmp.renameTo(f)){
            java.nio.file.Files.write(f.toPath(),text.getBytes(StandardCharsets.UTF_8));
            tmp.delete();
        }
    }
    static File file(Context c){return new File(c.getFilesDir(),"envs.json");}
    public static List<Env> load(Context c){
        List<Env> out=new ArrayList<>();
        try{File f=file(c);if(!f.exists())return out;
            String s=new String(java.nio.file.Files.readAllBytes(f.toPath()),StandardCharsets.UTF_8);
            JSONArray a=new JSONArray(s);for(int i=0;i<a.length();i++)out.add(Env.fromJson(a.getJSONObject(i)));
        }catch(Exception ignored){}
        return out;
    }
    public static void save(Context c,List<Env> envs){
        try{JSONArray a=new JSONArray();for(Env e:envs)a.put(e.toJson());
            writeAtomic(file(c),a.toString());
        }catch(Exception ignored){}
    }
}
