package dev.rokidbridge;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.function.Supplier;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.*;
import javax.crypto.spec.*;

public final class Wire {
    private Wire() {}
    public static final int PORT = 8765, MAX = 24 * 1024 * 1024;
    private static final int MAGIC = 0x524d4231, BLOCK = 65536, HEAD = 33;
    private static final SecureRandom RNG = new SecureRandom();
    private static final ScheduledExecutorService LIMITS = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r,"wire-timeout"); t.setDaemon(true); return t;
    });
    private static ScheduledFuture<?> closeLater(Socket s) {
        return LIMITS.schedule(() -> {try{s.close();}catch(IOException ignored){}},90,TimeUnit.SECONDS);
    }
    public static final String[] EXT = {"jpg", "mp4", "m4a", "json"};
    public static final String[] MIME = {"image/jpeg","video/mp4","audio/mp4","application/json"};

    public static String newCode() {
        byte[] k = new byte[16]; RNG.nextBytes(k);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(k);
    }
    public static byte[] key(String s) {
        byte[] k = Base64.getUrlDecoder().decode(s.trim());
        if (k.length != 16) throw new IllegalArgumentException("Неверный код пары");
        return k;
    }
    public static InetAddress localAddress(String s) throws IOException {
        String[] parts = s.trim().split("\\.", -1);
        if (parts.length != 4) throw new IOException("Нужен локальный IPv4 телефона");
        byte[] b = new byte[4];
        for (int i=0;i<4;i++) {
            if (!parts[i].matches("[0-9]{1,3}")) throw new IOException("Неверный IPv4");
            int n = Integer.parseInt(parts[i]); if(n > 255) throw new IOException("Неверный IPv4");
            b[i] = (byte)n;
        }
        InetAddress ip = InetAddress.getByAddress(b);
        if (!ip.isSiteLocalAddress() && !ip.isLinkLocalAddress() && !ip.isLoopbackAddress())
            throw new IOException("Допускается только локальная сеть");
        return ip;
    }
    private static byte[] mac(byte[] k, byte domain, byte[] input) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256"); m.init(new SecretKeySpec(k,"HmacSHA256"));
        m.update(domain); return m.doFinal(input);
    }
    private static byte[] chunk(boolean enc, byte[] content, int count,
            byte[] session, byte[] header, byte[] seed, int index) throws GeneralSecurityException {
        byte[] nonce = ByteBuffer.allocate(12).put(seed).putInt(index).array();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(enc ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE,
                new SecretKeySpec(session,"AES"), new GCMParameterSpec(128,nonce));
        c.updateAAD(header);
        return c.doFinal(content,0,count);
    }
    public static void send(InetAddress ip, int port, byte[] key, File file, UUID id, int kind)
            throws IOException, GeneralSecurityException {
        if (kind < 0 || kind >= EXT.length || file.length() < 1 || file.length() > MAX)
            throw new IOException("Неверный тип или размер файла");
        byte[] seed = new byte[8]; RNG.nextBytes(seed);
        byte[] h = ByteBuffer.allocate(HEAD).putInt(MAGIC).put((byte)kind)
            .putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits())
            .putInt((int)file.length()).put(seed).array();
        byte[] session = mac(key,(byte)1,h);
        try(Socket s = new Socket(); DataInputStream src = new DataInputStream(new FileInputStream(file))) {
            ScheduledFuture<?> limit = closeLater(s);
            try {
            s.connect(new InetSocketAddress(ip,port), 4000); s.setSoTimeout(10000);
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            out.write(h);
            byte[] buf = new byte[BLOCK];
            for (int i=0,left=ByteBuffer.wrap(h).getInt(21);left>0;i++) {
                int n = Math.min(BLOCK,left); src.readFully(buf,0,n);
                out.write(chunk(true,buf,n,session,h,seed,i)); left -= n;
            }
            out.flush(); s.shutdownOutput();
            byte[] ack = new byte[32]; new DataInputStream(s.getInputStream()).readFully(ack);
            if (!MessageDigest.isEqual(ack,mac(key,(byte)2,h))) throw new IOException("Нет подтверждения приёма");
            } finally {limit.cancel(false);}
        }
    }
    public static File receive(Socket s, byte[] key, File dir) throws IOException, GeneralSecurityException {
        ScheduledFuture<?> limit=closeLater(s);
        try{return receiveFile(s,key,dir,null);}finally{limit.cancel(false);}
    }
    public static File receive(Socket s, byte[] key, File dir, Supplier<String> display) throws IOException, GeneralSecurityException {
        ScheduledFuture<?> limit=closeLater(s);
        try{return receiveFile(s,key,dir,display);}finally{limit.cancel(false);}
    }
    private static final int DISPLAY_MAGIC = 0x524d4431;
    private static final int TEXT_LIMIT = 8192;
    public static String fetchDisplay(InetAddress ip, int port, byte[] key) throws IOException, GeneralSecurityException {
        byte[] nonces = new byte[32]; RNG.nextBytes(nonces);
        try(Socket s=new Socket()) {
            s.connect(new InetSocketAddress(ip,port),4000); s.setSoTimeout(5000);
            DataOutputStream out=new DataOutputStream(s.getOutputStream());
            DataInputStream in=new DataInputStream(s.getInputStream());
            out.writeInt(DISPLAY_MAGIC); out.write(nonces,0,16); out.flush();
            in.readFully(nonces,16,16);
            byte[] proof=new byte[32]; in.readFully(proof);
            if(!MessageDigest.isEqual(proof,mac(key,(byte)3,nonces))) throw new IOException("Телефон не подтвердил код пары");
            out.write(mac(key,(byte)4,nonces)); out.flush();
            int size=in.readInt();
            if(size<16 || size>TEXT_LIMIT+16) throw new IOException("Недопустимый размер ответа");
            byte[] encrypted=new byte[size]; in.readFully(encrypted);
            return new String(chunk(false,encrypted,size,mac(key,(byte)5,nonces),nonces,new byte[8],0),StandardCharsets.UTF_8);
        }
    }
    private static void replyDisplay(Socket s, DataInputStream in, byte[] key, Supplier<String> display)
            throws IOException, GeneralSecurityException {
        if(display==null) throw new IOException("Дисплей недоступен");
        byte[] nonces=new byte[32]; RNG.nextBytes(nonces);
        in.readFully(nonces,0,16);
        DataOutputStream out=new DataOutputStream(s.getOutputStream());
        out.write(nonces,16,16); out.write(mac(key,(byte)3,nonces)); out.flush();
        byte[] proof=new byte[32]; in.readFully(proof);
        if(!MessageDigest.isEqual(proof,mac(key,(byte)4,nonces))) throw new IOException("Устройство не подтвердило код пары");
        String text=Objects.toString(display.get(),"");
        if(text.length()>2000) text=text.substring(0,2000);
        byte[] plain=text.getBytes(StandardCharsets.UTF_8);
        byte[] encrypted=chunk(true,plain,plain.length,mac(key,(byte)5,nonces),nonces,new byte[8],0);
        out.writeInt(encrypted.length); out.write(encrypted); out.flush();
    }
    private static File receiveFile(Socket s, byte[] key, File dir, Supplier<String> display) throws IOException, GeneralSecurityException {
        s.setSoTimeout(5000);
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
        byte[] h = new byte[HEAD]; in.readFully(h,0,4);
        int magic=ByteBuffer.wrap(h).getInt();
        if(magic==DISPLAY_MAGIC){replyDisplay(s,in,key,display); return null;}
        if(magic!=MAGIC)throw new IOException("Неверный формат");
        in.readFully(h,4,HEAD-4);
        ByteBuffer b = ByteBuffer.wrap(h);
        if (b.getInt()!=MAGIC) throw new IOException("Неверный формат");
        int kind = b.get() & 255; UUID id = new UUID(b.getLong(),b.getLong());
        int left = b.getInt();
        if (kind>=EXT.length || left<1 || left>MAX) throw new IOException("Неверный тип или размер");
        byte[] seed = new byte[8]; b.get(seed);
        byte[] session = mac(key,(byte)1,h);
        File dest = new File(dir,id + "." + EXT[kind]);
        File temp = File.createTempFile("upload-", ".part", dir);
        long deadline=System.nanoTime()+90_000_000_000L;
        try {
            try(FileOutputStream file = new FileOutputStream(temp)) {
                byte[] buf = new byte[BLOCK+16];
                for(int i=0;left>0;i++) {
                    if(System.nanoTime()>deadline) throw new IOException("Таймаут");
                    int n = Math.min(BLOCK,left);
                    in.readFully(buf,0,n+16); file.write(chunk(false,buf,n+16,session,h,seed,i)); left -= n;
                }
                file.getFD().sync();
            }
            if(in.read()!=-1) throw new IOException("Лишние данные");
            if (!dest.exists()) {
                File[] files=dir.listFiles((d,name)->!name.endsWith(".part"));
                long total=0; if(files!=null) for(File f:files) total+=f.length();
                if (total + temp.length() > 256L*1024*1024) throw new IOException("Лимит папки приёма");
                Files.move(temp.toPath(),dest.toPath(),StandardCopyOption.ATOMIC_MOVE);
            }
            s.getOutputStream().write(mac(key,(byte)2,h));
            return dest;
        } finally { Files.deleteIfExists(temp.toPath()); }
    }
}
