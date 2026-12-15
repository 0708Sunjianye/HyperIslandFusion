package com.example.islandfusion;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.FutureTask;

public final class WechatWindowService extends IWindowCheck.Stub {
    public WechatWindowService() {}
    @Override public void destroy() { System.exit(0); }
    private static final Pattern WECHAT = Pattern.compile("(?<![a-zA-Z0-9_.])com[.]tencent[.]mm(?:/|[} ,]|$)");
    private static final Pattern MODE = Pattern.compile("(?:mode|windowingMode)=(freeform|fullscreen|5|1)\\b");
    private static final Pattern SIZE = Pattern.compile("mBounds=Rect[(](-?[0-9]+), *(-?[0-9]+) - (-?[0-9]+), *(-?[0-9]+)[)]");
    static String inspect(BufferedReader reader, boolean launching) throws Exception {
        String line;
        boolean found=false, accepted=false, rejected=false, task=false;
        String mode=null, size="";
        while ((line=reader.readLine())!=null) {
            String s=line.trim();
            if(launching){
                if(s.startsWith("Error:") || s.contains("SecurityException") || s.contains("Permission Denial"))rejected=true;
                if(s.equals("Status: ok"))accepted=true;
                continue;
            }
            if(s.startsWith("* Task{") || s.startsWith("Task{") || s.startsWith("* RootTask{")){
                task=WECHAT.matcher(s).find() && !s.contains("visible=false") && s.contains("visible=true");
                if(task){
                    found=true;
                    Matcher m=MODE.matcher(s);
                    if(m.find()){
                        String name=(m.group(1).equals("freeform")||m.group(1).equals("5"))?"自由小窗":"全屏";
                        if(mode!=null && !mode.equals(name))return "微信有多个可见窗口，无法唯一判断";
                        mode=name;
                    }
                }
            }
            if(task && size.isEmpty() && (s.startsWith("mBounds=")||s.startsWith("mConfiguration="))){
                Matcher b=SIZE.matcher(s);
                if(b.find()){
                    int w=Integer.parseInt(b.group(3))-Integer.parseInt(b.group(1));
                    int h=Integer.parseInt(b.group(4))-Integer.parseInt(b.group(2));
                    if(w>0 && h>0)size=" · 任务边界 "+w+" × "+h;
                }
            }
        }
        if(launching)return rejected?"系统拒绝或找不到微信入口":accepted?"系统接受启动请求":"启动状态未知";
        return !found?"未识别到可见微信任务":(mode==null?"微信窗口模式未知":mode)+size;
    }
    private String runFixed(boolean launch) throws Exception {
        String[] cmd=launch?new String[]{"/system/bin/am","start","-W","--user","current","--windowingMode","5","-n","com.tencent.mm/.ui.LauncherUI"}:
            new String[]{"/system/bin/dumpsys","activity","activities"};
        Process p=new ProcessBuilder(cmd).redirectErrorStream(true).start();
        FutureTask<String> task=new FutureTask<>(()->{
            try(BufferedReader lines=new BufferedReader(new InputStreamReader(p.getInputStream()))){
                return inspect(lines,launch);
            }
        });
        Thread t=new Thread(task,"FusionWindowCheck");
        t.setDaemon(true);
        t.start();
        try{
            if(!p.waitFor(8,TimeUnit.SECONDS))return "系统命令超时";
            String state=task.get(2,TimeUnit.SECONDS);
            return p.exitValue()==0?state:"命令失败，退出码 "+p.exitValue();
        }finally{p.destroyForcibly();task.cancel(true);}
    }
    @Override public synchronized String checkWechat(boolean launch){
        if(android.os.Process.myUid()!=2000)return "此测试只使用 ADB 模式的 Shizuku";
        try{
            if(!launch)return runFixed(false);
            String result=runFixed(true);
            Thread.sleep(1100);
            return result+"\n"+runFixed(false);
        }catch(Exception e){return "测试中断 · "+e.getClass().getSimpleName();}
    }
}
