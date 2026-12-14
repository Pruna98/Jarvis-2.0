import dev.rokidbridge.Wire;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.security.*;

public final class WireTest {
    interface Handler { void run(Socket socket) throws Exception; }
    interface Sender { void run(int port) throws Exception; }
    static void check(boolean ok,String name){if(!ok)throw new AssertionError(name);}
    static void round(Handler receiver,Sender sender, boolean pass) throws Exception {
        InetAddress local=InetAddress.getLoopbackAddress();
        try(ServerSocket server=new ServerSocket(0,1,local)){
            FutureTask<Void> t=new FutureTask<>(()->{try(Socket s=server.accept()){receiver.run(s);}return null;});
            new Thread(t).start();
            boolean sendOk=true, receiveOk=true;
            try{sender.run(server.getLocalPort());}
            catch(IOException | GeneralSecurityException e){sendOk=false;}
            try{t.get(8,TimeUnit.SECONDS);}
            catch(ExecutionException e){receiveOk=false;}
            check(sendOk==pass && receiveOk==pass,"sender="+sendOk+" receiver="+receiveOk);
        }
    }
    public static void main(String[] args) throws Exception {
        File root=Files.createTempDirectory("wire-test").toFile();
        try{
            byte[] key=Wire.key(Wire.newCode());
            byte[] contents=new byte[3*65536+721]; new Random(22464).nextBytes(contents);
            File source=new File(root,"source"); Files.write(source.toPath(),contents);
            File inbox=new File(root,"inbox"); check(inbox.mkdir(),"inbox");
            for(int kind=0;kind<Wire.EXT.length;kind++){
                int k=kind; UUID id=UUID.randomUUID();
                Sender send=port->Wire.send(InetAddress.getLoopbackAddress(),port,key,source,id,k);
                round(s->Wire.receive(s,key,inbox),send,true);
                round(s->Wire.receive(s,key,inbox),send,true);
                File f=new File(inbox,id+"."+Wire.EXT[k]); check(Arrays.equals(contents,Files.readAllBytes(f.toPath())),"bytes "+k);
            }
            check(inbox.list().length==4,"no duplicates");
            round(s->Wire.receive(s,Wire.key(Wire.newCode()),inbox),
                port->Wire.send(InetAddress.getLoopbackAddress(),port,key,source,UUID.randomUUID(),2),false);
            check(inbox.list().length==4,"reject wrong key and remove temp");
            byte[] transmitted;
            try(ServerSocket endpoint=new ServerSocket(0,1,InetAddress.getLoopbackAddress())){
                FutureTask<byte[]> tap=new FutureTask<>(()->{
                    try(Socket socket=endpoint.accept()){
                        byte[] raw=socket.getInputStream().readAllBytes();
                        socket.getOutputStream().write(new byte[32]);
                        return raw;
                    }
                });
                new Thread(tap).start();
                try{
                    Wire.send(InetAddress.getLoopbackAddress(),endpoint.getLocalPort(),key,source,UUID.randomUUID(),1);
                    throw new AssertionError("forged ACK accepted");
                }catch(IOException expected){}
                transmitted=tap.get(6,TimeUnit.SECONDS);
            }
            transmitted[transmitted.length-1]^=1;
            round(s->Wire.receive(s,key,inbox),port->{
                try(Socket c=new Socket(InetAddress.getLoopbackAddress(),port)){
                    c.getOutputStream().write(transmitted); c.shutdownOutput();
                    if(c.getInputStream().read()==-1)throw new EOFException("bad frame rejected");
                }
            },false);
            check(inbox.list().length==4,"no partial writes after corrupt final frame");
            String answer="Джарвис: зелёный дисплей ✓";
            round(socket->check(Wire.receive(socket,key,inbox,()->answer)==null,"not a media file"),
                port->check(Wire.fetchDisplay(InetAddress.getLoopbackAddress(),port,key).equals(answer),"display text"),true);
            round(socket->Wire.receive(socket,key,inbox,()->{throw new AssertionError("unauthenticated text read");}),
                port->Wire.fetchDisplay(InetAddress.getLoopbackAddress(),port,Wire.key(Wire.newCode())),false);
            round(socket->Wire.receive(socket,key,inbox,()->""),
                port->check(Wire.fetchDisplay(InetAddress.getLoopbackAddress(),port,key).isEmpty(),"empty update"),true);
            check(inbox.list().length==4,"display must not write files");
            System.out.println("PASS: authenticated display answer, reject wrong key, clear display");
            check(Wire.localAddress("192.168.56.1").getHostAddress().equals("192.168.56.1"),"private IP");
            try{Wire.localAddress("8.8.8.8");throw new AssertionError("public IP accepted");}catch(IOException expected){}
            System.out.println("PASS: 4 formats, multichunk payload, deduplication, wrong key, forged ACK, corrupted final block, private IPv4");
        }finally{
            try(var paths=Files.walk(root.toPath())){for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.delete(p);}
        }
    }
}
