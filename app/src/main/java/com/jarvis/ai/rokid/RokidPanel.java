package com.jarvis.ai.rokid;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import dev.rokidbridge.Wire;
import dev.rokidbridge.direct.DirectLink;

public final class RokidPanel {
    private final Activity host;
    private LinearLayout panel;
    private boolean closed;
    private boolean shown;
    public RokidPanel(Activity host) { this.host=host; }
    public static final int EXPORT=8701, WIFI_PERMISSION=8702;
    private volatile ServerSocket listener;
    private volatile Socket active;
    private volatile String displayText="";
    private String latestAnswer="";
    public void setLatestAnswer(String answer){latestAnswer=answer;}
    private File inbox, export;
    private LinearLayout items;
    private TextView status, pairing;
    private String code;
    private boolean explicitlyStarted, directMode, visible;
    private DirectLink direct;
    private InetAddress directAddress;

    public View createView() {
        inbox = new File(host.getFilesDir(),"rokid-inbox"); inbox.mkdirs();
        code = host.getSharedPreferences("rokid_pair",Activity.MODE_PRIVATE).getString("pair",null);
        if(code==null) rotate();
        LinearLayout root=new LinearLayout(host); root.setOrientation(1); root.setPadding(24,22,24,16);
        root.setBackgroundColor(0xFFF3F5F7);
        panel=root;
        TextView heading=new TextView(host); heading.setText("Джарвис · Очки Rokid"); heading.setTextSize(25); root.addView(heading);
        pairing=new TextView(host); pairing.setTextIsSelectable(true); root.addView(pairing);
        status=new TextView(host); root.addView(status);
        direct=new DirectLink(host,this::directState);
        button(root,"Создать сеть Wi-Fi Direct",this::startDirect);
        button(root,"Приём через обычный Wi-Fi",()->{
            if (directMode) direct.stop("Wi-Fi Direct выключен");
            stopReceiver(); directMode=false; directAddress=null; explicitlyStarted=true;
            startReceiver();
        });
        button(root,"Остановить приём и сеть",()->{
            explicitlyStarted=false;
            directMode=false;
            directAddress=null;
            direct.stop("Wi-Fi Direct выключен");
            stopReceiver();
            status.setText("Приём выключен");
        });
        button(root,"Показать последний ответ на очках",()->{
            if(listener==null){status.setText("Сначала включи соединение с очками");return;}
            if(latestAnswer.isEmpty()){status.setText("В чате ещё нет ответа");return;}
            displayText=latestAnswer; status.setText("Последний ответ доступен на очках");
        });
        button(root,"Очистить дисплей",()->{displayText="";status.setText("Текст снят с показа");});
        button(root,"Сменить код пары",()->{
            if(directMode){
                directMode=false;directAddress=null;explicitlyStarted=false;
                direct.stop("Wi-Fi Direct выключен");status.setText("Создай сеть заново с новым кодом");
            }
            stopReceiver(); rotate(); showPair(); if(explicitlyStarted) startReceiver();
        });
        TextView hint=new TextView(host);
        hint.setText("Нажми на файл, чтобы сохранить его через системное меню. Долгое нажатие удаляет копию из приёмника.");
        root.addView(hint);
        items=new LinearLayout(host); items.setOrientation(1); root.addView(items);
        status.setText("Приём выключен"); showPair(); refresh(); return panel;
    }
    private void startDirect() {
        if (!direct.supported()) {
            status.setText("Wi-Fi Direct недоступен. Можно использовать точку доступа телефона.");
            return;
        }
        if (host.checkSelfPermission(DirectLink.permission()) != PackageManager.PERMISSION_GRANTED) {
            host.requestPermissions(DirectLink.permissions(),WIFI_PERMISSION); return;
        }
        stopReceiver(); explicitlyStarted=true; directMode=true; directAddress=null;
        direct.begin(code,true);
    }
    private void directState(String message,InetAddress owner){
        if(!directMode || closed)return;
        if(!Objects.equals(directAddress,owner))stopReceiver();
        directAddress=owner;
        if(owner==null)stopReceiver();
        if(!visible)return;
        status.setText(message);
        if(owner!=null)startReceiver();
    }
    public void onRequestPermissionsResult(int request,String[] permissions,int[] results){
        if(request!=WIFI_PERMISSION || !shown || closed)return;
        if(host.checkSelfPermission(DirectLink.permission())==PackageManager.PERMISSION_GRANTED)startDirect();
        else status.setText("Разрешение для Wi-Fi Direct не выдано");
    }
    private void rotate() {
        code=Wire.newCode(); host.getSharedPreferences("rokid_pair",Activity.MODE_PRIVATE).edit().putString("pair",code).apply();
    }
    private void button(LinearLayout view,String title,Runnable run) {
        Button b=new Button(host); b.setText(title); b.setAllCaps(false); b.setOnClickListener(v->run.run()); view.addView(b);
    }
    private void showPair() {
        List<String> ips=new ArrayList<>();
        try {
            for(NetworkInterface n:Collections.list(NetworkInterface.getNetworkInterfaces()))
                if(n.isUp()) for(InetAddress ip:Collections.list(n.getInetAddresses()))
                    if(ip instanceof Inet4Address && (ip.isSiteLocalAddress() || ip.isLinkLocalAddress()))
                        ips.add(ip.getHostAddress());
        } catch(Exception ignored) {}
        pairing.setText("Локальный IPv4: "+(ips.isEmpty()?"подключи Wi-Fi":String.join(", ",ips))
            +"\nКод пары: "+code+"\nНе передавай этот код другим.");
    }
    private void startReceiver() {
        if(listener!=null || !visible || (directMode && directAddress==null)) return;
        try {
            showPair();
            final byte[] key=Wire.key(code);
            ServerSocket s=new ServerSocket(); s.setReuseAddress(true);
            try {s.bind(new InetSocketAddress(directMode ? directAddress : InetAddress.getByName("0.0.0.0"),Wire.PORT),4);}
            catch(IOException e){s.close();throw e;}
            listener=s; status.setText(directMode ? "Wi-Fi Direct готов. На очках введи код и нажми подключение." : "Приём включён. Оставь этот экран открытым.");
            new Thread(()->{
                while(listener==s) {
                    try (Socket client=s.accept()) {
                        active=client;
                        if(listener!=s) break;
                        InetAddress ip=client.getInetAddress();
                        if(!ip.isSiteLocalAddress() && !ip.isLinkLocalAddress() && !ip.isLoopbackAddress()) continue;
                        if(Wire.receive(client,key,inbox,()->displayText)==null) continue;
                        host.runOnUiThread(()->{if(listener==s){status.setText("Файл получен. Приём включён.");refresh();}});
                    } catch(Exception ignored) {
                        if(s.isClosed()) break;
                    } finally { if(listener==s) active=null; }
                }
            },"rokid-inbox").start();
        } catch(IOException e) {status.setText("Не удалось открыть порт: "+e.getMessage());}
    }
    private void stopReceiver() {
        displayText=""; ServerSocket s=listener; listener=null;
        if(s!=null) try{s.close();}catch(IOException ignored){}
        Socket c=active; active=null;
        if(c!=null) try{c.close();}catch(IOException ignored){}
    }
    private void refresh() {
        items.removeAllViews();
        File[] list=inbox.listFiles((d,n)->!n.endsWith(".part"));
        if(list==null) return;
        Arrays.sort(list,Comparator.comparingLong(File::lastModified).reversed());
        for(File f:list) {
            Button b=new Button(host); b.setAllCaps(false);
            b.setText(extension(f).toUpperCase(Locale.ROOT)+" · "+android.text.format.DateFormat.format("dd.MM HH:mm:ss",f.lastModified())+" · "+f.length()/1024+" КБ");
            b.setOnClickListener(v->export(f));
            b.setOnLongClickListener(v->{new AlertDialog.Builder(host).setMessage("Удалить копию с телефона?")
                .setNegativeButton("Отмена",null).setPositiveButton("Удалить",(dialog,which)->{
                    if(!f.delete()) status.setText("Не удалось удалить файл");
                    refresh();
                }).show();return true;});
            items.addView(b);
        }
    }
    private static String extension(File f) {return f.getName().substring(f.getName().lastIndexOf('.')+1);}
    private void export(File f) {
        int kind=Arrays.asList(Wire.EXT).indexOf(extension(f));
        if(kind<0)return;
        export=f;
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
            .setType(Wire.MIME[kind]).putExtra(Intent.EXTRA_TITLE,"rokid-"+f.getName());
        try {host.startActivityForResult(intent,EXPORT);}
        catch(ActivityNotFoundException e){status.setText("На телефоне нет системного диалога сохранения");}
    }
    public void onActivityResult(int request,int result,Intent data) {
        if(request!=EXPORT || result!=Activity.RESULT_OK || export==null || data==null || data.getData()==null) return;
        File f=export; export=null;
        new Thread(()->{
            try(InputStream in=new FileInputStream(f);OutputStream out=host.getContentResolver().openOutputStream(data.getData())) {
                if(out==null) throw new IOException("Хранилище недоступно");
                byte[] buf=new byte[65536]; for(int n;(n=in.read(buf))!=-1;)out.write(buf,0,n);
                host.runOnUiThread(()->Toast.makeText(host,"Файл сохранён",Toast.LENGTH_SHORT).show());
            } catch(IOException e){host.runOnUiThread(()->Toast.makeText(host,"Сохранение не удалось",Toast.LENGTH_SHORT).show());}
        },"rokid-export").start();
    }
    public void shown(boolean value) {
        shown=value;
        if(value) onStart();
        else {
            onStop();
            explicitlyStarted=false;
            directMode=false;
            directAddress=null;
            direct.stop("Wi-Fi Direct выключен");
        }
    }
    public void onStart(){
        if(!shown || closed)return;
        visible=true; direct.foreground(true);
        host.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(explicitlyStarted)startReceiver();
    }
    public void onStop(){
        visible=false;direct.foreground(false);
        stopReceiver();status.setText("Приём выключен");
        host.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    public void close(){
        closed=true;shown=false;directMode=false;
        stopReceiver();
        direct.close();
    }
}
