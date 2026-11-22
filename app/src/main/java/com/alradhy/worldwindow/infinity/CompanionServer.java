package com.alradhy.worldwindow.infinity;

import android.app.Activity;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.text.TextUtils;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.Consumer;

/** Optional in-memory pairing on the TV's active private IPv4 subnet. */
final class CompanionServer implements AutoCloseable {
    private final Activity host;
    private final LibraryStore library;
    private final Consumer<Scene> queue;
    private final Consumer<String> add;
    private final SecureRandom random=new SecureRandom();
    private volatile ServerSocket listener;
    private volatile String pin="",session="";
    private volatile long sessionExpires;
    private int failedAttempts;
    private long retryAfter;

    CompanionServer(Activity host,LibraryStore library,Consumer<Scene> queue,Consumer<String> add){
        this.host=host;this.library=library;this.queue=queue;this.add=add;
    }

    synchronized void start()throws IOException{
        if(running())return;
        ConnectivityManager network=host.getSystemService(ConnectivityManager.class);
        LinkProperties link=network==null?null:network.getLinkProperties(network.getActiveNetwork());
        if(link==null)throw new IOException("Connect the TV to a private local network");
        LinkAddress selected=null;
        for(LinkAddress address:link.getLinkAddresses()){
            InetAddress candidate=address.getAddress();
            if(candidate instanceof Inet4Address&&candidate.isSiteLocalAddress()){
                selected=address;break;
            }
        }
        if(selected==null)throw new IOException("The TV has no private IPv4 address on its active network");
        ServerSocket server=new ServerSocket();
        try{server.bind(new InetSocketAddress(selected.getAddress(),0),4);}
        catch(IOException error){server.close();throw error;}
        pin=String.format(Locale.ROOT,"%06d",random.nextInt(1_000_000));
        session="";
        sessionExpires=0;
        failedAttempts=0;
        retryAfter=0;
        listener=server;
        final LinkAddress subnet=selected;
        new Thread(()->serve(server,subnet),"Infinity phone companion").start();
    }

    boolean running(){ServerSocket current=listener;return current!=null&&!current.isClosed();}
    String pin(){return pin;}

    String address(){
        ServerSocket current=listener;
        return current==null?"":"http://"+authority(current);
    }

    private String authority(ServerSocket server){
        return server.getInetAddress().getHostAddress()+":"+server.getLocalPort();
    }

    private void serve(ServerSocket server,LinkAddress subnet){
        while(!server.isClosed()){
            try(Socket socket=server.accept()){
                socket.setSoTimeout(3500);
                if(!sameSubnet(subnet,socket.getInetAddress()))continue;
                exchange(server,socket);
            }catch(IOException ignored){/* One malformed request cannot stop the listener. */}
        }
    }

    static boolean sameSubnet(LinkAddress subnet,InetAddress remote){
        byte[] a=subnet.getAddress().getAddress(),b=remote.getAddress();
        if(a.length!=4||b.length!=a.length||!remote.isSiteLocalAddress())return false;
        int bits=subnet.getPrefixLength();
        if(bits<8)return false;
        for(int i=0;i<a.length&&bits>0;i++,bits-=8){
            int mask=(255<<(8-Math.min(8,bits)))&255;
            if((a[i]&mask)!=(b[i]&mask))return false;
        }
        return true;
    }

    private void exchange(ServerSocket server,Socket socket)throws IOException{
        BufferedInputStream request=new BufferedInputStream(socket.getInputStream());
        OutputStream response=socket.getOutputStream();
        String[] first=line(request,1024).split(" ");
        if(first.length!=3||!first[2].startsWith("HTTP/1."))return;
        String verb=first[0],target=first[1];
        if(!verb.equals("GET")&&!verb.equals("POST"))return;
        Map<String,String> headers=new HashMap<>();
        for(int i=0;i<32;i++){
            String header=line(request,1024);
            if(header.isEmpty())break;
            int delimiter=header.indexOf(':');
            if(delimiter>0)headers.put(header.substring(0,delimiter).toLowerCase(Locale.ROOT),header.substring(delimiter+1).trim());
            if(i==31)return;
        }
        if(!authority(server).equals(headers.get("host"))){
            write(response,403,"",page("<p>Use the address shown on the TV.</p>"));return;
        }
        boolean post=verb.equals("POST");
        String origin=headers.get("origin");
        if(post&&origin!=null&&!origin.equals("http://"+authority(server))){
            write(response,403,"",page("<p>Request blocked.</p>"));return;
        }
        int query=target.indexOf('?');
        String path=query>=0?target.substring(0,query):target;
        String payload=query>=0?target.substring(query+1):"";
        if(post){
            if(!headers.getOrDefault("content-type","").startsWith("application/x-www-form-urlencoded"))return;
            int byteCount;
            try{byteCount=Integer.parseInt(headers.getOrDefault("content-length","0"));}
            catch(NumberFormatException invalid){return;}
            if(byteCount<0||byteCount>2048)return;
            byte[] data=new byte[byteCount];
            new DataInputStream(request).readFully(data);
            payload=new String(data,StandardCharsets.UTF_8);
        }
        Map<String,String> values=form(payload);
        if(path.equals("/pair")&&post){
            pair(response,values.getOrDefault("pin",""));
            return;
        }
        if(!authorized(headers.getOrDefault("cookie",""))){
            write(response,200,"",login("Enter the PIN shown on your TV."));
            return;
        }
        if(post&&path.equals("/queue")){
            Scene scene=library.byId(values.getOrDefault("id",""));
            if(scene!=null){
                host.runOnUiThread(()->{if(!host.isDestroyed()&&listener==server)queue.accept(scene);});
                write(response,200,"",results("",scene.title+" added to queue"));
            }else write(response,404,"",results("","Destination not found"));
        }else if(post&&path.equals("/add")){
            String term=values.getOrDefault("q","").trim();
            if(term.length()>=2&&term.length()<=100)
                host.runOnUiThread(()->{if(!host.isDestroyed()&&listener==server)add.accept(term);});
            write(response,200,"",results("","Continue the add-place flow on your TV."));
        }else if(!post&&path.equals("/")){
            write(response,200,"",results(values.getOrDefault("q",""),""));
        }else write(response,404,"",page("<p>Page unavailable.</p>"));
    }

    private boolean authorized(String cookies){
        if(session.isEmpty()||System.currentTimeMillis()>sessionExpires)return false;
        for(String cookie:cookies.split(";"))
            if(equal(cookie.trim(),"infinity_session="+session))return true;
        return false;
    }

    private void pair(OutputStream response,String candidate)throws IOException{
        long now=System.currentTimeMillis();
        if(now<retryAfter){
            write(response,429,"",login("Wait 30 seconds before trying again."));
            return;
        }
        if(!equal(candidate,pin)){
            if(++failedAttempts>=5){failedAttempts=0;retryAfter=now+30_000;}
            write(response,403,"",login("The PIN did not match."));
            return;
        }
        failedAttempts=0;
        byte[] bytes=new byte[24];
        random.nextBytes(bytes);
        session=android.util.Base64.encodeToString(bytes,android.util.Base64.URL_SAFE|android.util.Base64.NO_PADDING|android.util.Base64.NO_WRAP);
        sessionExpires=now+30*60_000;
        String cookie="Set-Cookie: infinity_session="+session+"; HttpOnly; SameSite=Strict; Path=/; Max-Age=1800\r\n";
        write(response,200,cookie,results("","Paired with your TV"));
    }

    private boolean equal(String a,String b){
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8),b.getBytes(StandardCharsets.UTF_8));
    }

    private String results(String query,String message){
        StringBuilder html=new StringBuilder();
        if(!message.isEmpty())html.append("<p role=status>").append(escape(message)).append("</p>");
        html.append("<form action='/'><label for=q>Search destinations</label><div class=field><input id=q name=q maxlength=100 value=\"")
            .append(escape(query)).append("\"><button>Search</button></div></form>");
        html.append("<form action='/add' method=post><label for=add>Add a place</label><div class=field><input id=add required name=q maxlength=100><button>Continue on TV</button></div></form>");
        int shown=0;
        for(Scene scene:library.scenes){
            if(!LibrarySearch.matches(scene,query))continue;
            if(++shown>40)break;
            html.append("<article><div><strong>").append(escape(scene.title)).append("</strong><div>")
                .append(escape(scene.arabic)).append(" · ").append(escape(scene.category)).append("</div></div>");
            if(scene.isOffline())html.append("<span>Saved</span>");
            else html.append("<form action='/queue' method=post><input type=hidden name=id value=\"")
                .append(escape(scene.id)).append("\"><button>Queue media</button></form>");
            html.append("</article>");
        }
        if(shown==0)html.append("<p>No matching destinations.</p>");
        return page(html.toString());
    }

    private String login(String hint){
        return page("<p>"+escape(hint)+"</p><form action='/pair' method=post>"+
            "<label for=pin>TV PIN</label><div class=field><input required id=pin name=pin inputmode=numeric "+
            "maxlength=6 autocomplete=one-time-code pattern='[0-9]{6}'><button>Pair</button></div></form>");
    }

    private String page(String body){
        return "<!doctype html><html lang=en><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"+
            "<title>ALRADHY INFINITY</title><style>html{color-scheme:dark}body{margin:clamp(1rem,5vw,3rem) auto;max-width:44rem;"+
            "padding:0 1rem;background:#071820;color:#f5f4e8;font:17px system-ui}h1{color:#dfb56f;font-size:2rem}"+
            "label{display:block;margin:1.2rem 0 .35rem}.field,article{display:flex;gap:.6rem;align-items:center}"+
            "article{justify-content:space-between;margin:.6rem 0;background:#14313c;border-radius:.6rem;padding:.8rem}"+
            "input,button{font:inherit;border:1px solid #6b9099;border-radius:.45rem;padding:.55rem;min-width:0}"+
            "input{flex:1}button{background:#dfb56f;color:#071820;border-color:#dfb56f}a{color:#dfb56f}</style>"+
            "<h1>ALRADHY INFINITY</h1>"+body+"</html>";
    }

    private void write(OutputStream response,int status,String extra,String body)throws IOException{
        byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
        String label=status==200?"OK":status==403?"Forbidden":status==429?"Too Many Requests":"Not Found";
        String headers="HTTP/1.1 "+status+" "+label+"\r\nContent-Type: text/html; charset=utf-8\r\n"+
            "Cache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"+
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'\r\n"+
            "Connection: close\r\nContent-Length: "+bytes.length+"\r\n"+extra+"\r\n";
        response.write(headers.getBytes(StandardCharsets.US_ASCII));
        response.write(bytes);
        response.flush();
    }

    private Map<String,String> form(String raw)throws IOException{
        Map<String,String> fields=new HashMap<>();
        for(String pair:raw.split("&")){
            int split=pair.indexOf('=');
            if(split<1)continue;
            try{fields.put(URLDecoder.decode(pair.substring(0,split),"UTF-8"),URLDecoder.decode(pair.substring(split+1),"UTF-8"));}
            catch(IllegalArgumentException invalid){throw new IOException("Malformed form",invalid);}
        }
        return fields;
    }

    private String line(InputStream input,int limit)throws IOException{
        ByteArrayOutputStream output=new ByteArrayOutputStream();
        for(int i=0;i<limit;i++){
            int next=input.read();
            if(next==-1||next=='\n')return output.toString("US-ASCII");
            if(next!='\r')output.write(next);
        }
        throw new IOException("Request header too long");
    }

    private String escape(String value){return TextUtils.htmlEncode(value);}

    @Override public synchronized void close(){
        ServerSocket server=listener;
        listener=null;
        pin="";
        session="";
        if(server!=null)try{server.close();}catch(IOException ignored){}
    }
}
