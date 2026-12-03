package com.example.carwithin;

import android.graphics.*;
import android.media.*;
import android.net.Network;
import android.os.*;
import android.system.ErrnoException;
import android.system.OsConstants;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.locks.LockSupport;

public final class MirrorSession {
    public interface Listener {
        void log(String message);
        void stats(String message);
        void finished();
        default void finished(String reason) { finished(); }
        /** 硬解直通：把编码器输入 Surface 交给视频源；返回 false 表示不支持，回退软解。 */
        default boolean onHardwareSurface(android.view.Surface surface) { return false; }
        default void onHardwareFallback() {}
    }
    public interface FrameSource {
        boolean draw(Canvas canvas, Paint paint, int frame);
        default long freshFrames() { return -1; }
        default long captureStartedNs() { return 0; }
        default long readyNs() { return 0; }
        default boolean freshFrame() { return true; }
        default boolean hasFreshFrame() { return true; }
        default void submitted() {}
        default long maxReadyGapNs() { return 0; }
        /** 仪表协商出的编码尺寸与预设不同时，由输出在开流前通知画面源。 */
        default void retarget(int width, int height) {}
        default void close() {}
    }
    private final android.content.Context context;
    private final P2pController.Route route;
    private final Inet4Address directRemote;
    private final Network directNetwork;
    private final int sourceWidth, sourceHeight;
    private final Listener listener;
    private final File capture;
    private final boolean repeatKey;
    private final StreamProfile profile;
    private final FrameSource source;
    private volatile boolean stopped;
    private volatile DatagramSocket video,control;
    private volatile TailingConnection tailing;
    private volatile ZxMotoConnection zxmoto;
    private volatile long lastSendAt;
    private volatile long readyAt;
    private final java.util.function.IntSupplier sourceFps;
    private volatile boolean hardwareInput;
    private final android.graphics.Rect hardwareRect;
    private volatile android.view.Surface previewSurface;
    private volatile GpuEncoderSurface gpuSurface;

    public MirrorSession(android.content.Context context,P2pController.Route route,File capture,boolean repeatKey,StreamProfile profile,FrameSource source,Listener listener) {
        this(context,route,capture,repeatKey,profile,source,listener,null,null,0,0,null,false,null);
    }
    /** 直连仪表（张雪 ZXMOTO）：没有 Wi-Fi Direct 路由，自行给出发送地址与 CarLife 画布。 */
    public MirrorSession(android.content.Context context,Inet4Address remote,Network network,
                         int sourceWidth,int sourceHeight,java.util.function.IntSupplier sourceFps,boolean hardwareInput,
                         android.graphics.Rect hardwareRect,
                         StreamProfile profile,FrameSource source,Listener listener) {
        this(context,null,null,false,profile,source,listener,remote,network,sourceWidth,sourceHeight,sourceFps,hardwareInput,hardwareRect);
    }
    private MirrorSession(android.content.Context context,P2pController.Route route,File capture,boolean repeatKey,
                          StreamProfile profile,FrameSource source,Listener listener,
                          Inet4Address remote,Network network,int sourceWidth,int sourceHeight,java.util.function.IntSupplier sourceFps,boolean hardwareInput,
                          android.graphics.Rect hardwareRect) {
        this.context=context.getApplicationContext();this.route=route;this.capture=capture;this.repeatKey=repeatKey;this.profile=profile;this.listener=listener;
        this.directRemote=remote;this.directNetwork=network;
        this.sourceWidth=sourceWidth;this.sourceHeight=sourceHeight;this.sourceFps=sourceFps;this.hardwareInput=hardwareInput;
        this.hardwareRect=hardwareRect;
        this.source=source!=null?source:(canvas,paint,frame)->{
            float scaleX=canvas.getWidth()/848f,scaleY=canvas.getHeight()/480f;
            canvas.save();canvas.scale(scaleX,scaleY);TestPattern.draw(canvas,paint,frame,profile.fps());canvas.restore();return true;
        };
    }
    public void stop() {
        stopped=true;
        ZxMotoConnection session=zxmoto;
        if(session!=null)session.close();
        TailingConnection connection=tailing;
        if(connection!=null) {
            if(profile.transport()==StreamProfile.Transport.ZEEHO_TCP)connection.cancelVideoRead();
            else connection.close();
        }

    }
    private DatagramSocket socket(int port) throws Exception {
        DatagramSocket s=new DatagramSocket(null);
        try {
            if(route.network()!=null)route.network().bindSocket(s);
            s.bind(new InetSocketAddress(route.local(),port));
            s.connect(route.remote(),port);s.setSoTimeout(1);s.setSendBufferSize(256*1024);
            return s;
        } catch(Exception e){s.close();throw e;}
    }
    public void run() {
        if (stopped) return;
        if(profile.transport()==StreamProfile.Transport.ZXMOTO_TCP){
            if(directRemote==null){listener.log("ZXMOTO 缺少仪表地址，请先在输出设置中填写");listener.finished();return;}
            runZxMoto();return;
        }
        if(profile.transport()==StreamProfile.Transport.TAILING_TCP && route!=null){runTailing();return;}
        if(profile.codec()==StreamProfile.Codec.JPEG){runJpeg();return;}
        boolean zeeho=profile.transport()==StreamProfile.Transport.ZEEHO_TCP && route!=null;
        TailingConnection pxc=zeeho?new TailingConnection(context,route,profile,listener):null;
        tailing=pxc;
        MediaCodec codec=null;GpuEncoderSurface gpu=null;Bitmap bitmap=null;FileOutputStream saved=null;
        long[] packets={0},bytes={0};int frames=0,replies=0,counter=0;long lastReply=0;
        try {
            if(stopped)return;
            boolean self=route==null;
            if(pxc!=null)pxc.start();
            else if(!self) {
                video=socket(5012);control=socket(5013);
                listener.log("UDP 已绑定 "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+
                    (route.network()==null?"（P2P 本地地址绑定）":"（P2P Network 绑定）"));
            }
            if(capture!=null)saved=new FileOutputStream(capture);
            int width=profile.width(),height=profile.height();
            MediaFormat format=MediaFormat.createVideoFormat("video/avc",width,height);
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE,profile.bitrate());format.setInteger(MediaFormat.KEY_FRAME_RATE,profile.fps());
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,1);
            format.setInteger(MediaFormat.KEY_PRIORITY,0);
            format.setInteger(MediaFormat.KEY_LATENCY,1); // Encoder hint; actual support is device dependent.
            if(Build.VERSION.SDK_INT>=29)format.setInteger(MediaFormat.KEY_MAX_B_FRAMES,0);
            format.setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            int level=profile.avcLevel();
            format.setInteger(MediaFormat.KEY_LEVEL,level==30?MediaCodecInfo.CodecProfileLevel.AVCLevel3:level==31?MediaCodecInfo.CodecProfileLevel.AVCLevel31:MediaCodecInfo.CodecProfileLevel.AVCLevel4);
            String name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
            try {
                if(name==null)throw new IllegalStateException("没有Surface H.264编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);
                gpu=new GpuEncoderSurface(codec.createInputSurface(),width,height);codec.start();
                listener.log("输入路径：OpenGL → 编码器Surface（省去CPU RGB→YUV，来源仍为Bitmap）");
            } catch(Exception e) {
                if(gpu!=null){gpu.close();gpu=null;}
                if(codec!=null){codec.release();codec=null;}
                listener.log("Surface初始化不可用，回退原YUV输入："+e.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name=new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if(name==null)throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec=MediaCodec.createByCodecName(name);codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE);codec.start();
            }
            if(Build.VERSION.SDK_INT>=29)listener.log("编码器能力：硬件加速="+codec.getCodecInfo().isHardwareAccelerated()+"，纯软件="+codec.getCodecInfo().isSoftwareOnly());
            listener.log("编码器 "+name+"，"+width+"×"+height+" Baseline / "+profile.fps()+"fps / "+profile.bitrate()/1000+"kbps；约每0.5秒请求关键帧");
            bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            int[] rgb=gpu==null?new int[width*height]:null;
            byte[] yRow=gpu==null?new byte[width]:null;
            NinebotProtocol protocol=new NinebotProtocol();MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            Kcp kcp=null;
            if(profile.transport()==StreamProfile.Transport.KCP && control!=null) {
                byte[] initial=NinebotProtocol.heartbeat(0);
                control.send(new DatagramPacket(initial,initial.length));
                byte[] reset=NinebotProtocol.bye();
                control.send(new DatagramPacket(reset,reset.length));
                long deadline=SystemClock.elapsedRealtime()+3000;
                Long conversation=null;
                while(!stopped && SystemClock.elapsedRealtime()<deadline) {
                    DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                    try{control.receive(response);}catch(SocketTimeoutException e){continue;}
                    byte[] reply=Arrays.copyOf(response.getData(),response.getLength());
                    if(reply.length==24 && NinebotProtocol.heartbeatReply(reply)==0) {
                        conversation=NinebotProtocol.kcpConversation(reply);
                        break;
                    }
                }
                if(conversation==null)throw new IOException("七寸未完成KCP会话协商，请检查仪表投屏模式");
                kcp=new Kcp(conversation,(pkt,len)->{
                    if(stopped)throw new InterruptedIOException("已停止");
                    if(video!=null)video.send(new DatagramPacket(pkt,len));
                    packets[0]++;bytes[0]+=len;
                });
                kcp.setNodelay(1,10,2,true);
                kcp.setMtu(1400);kcp.setWndSize(10240,10240);
                listener.log("七寸KCP协商完成：conv="+conversation+"，MTU1400，窗口10240");
            }
            final Kcp kcpRef=kcp;
            byte[] csd=new byte[0];ByteArrayOutputStream partial=new ByteArrayOutputStream();
            long partialPts=-1;boolean partialKey=false;int submitted=0;
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began+1000,nextSync=began+500,nextStats=began+1000,firstPts=-1,lastSubmittedAt=-1;
            Map<Integer,Long> probes=new LinkedHashMap<>();
            long lastStatsAt=began,lastSourceFrames=0,lastEncodedFrames=0,sourceFrames=0;
            record Pending(long captured,long ready,long drawStarted,long queued,boolean fresh) {}
            Map<Long,Pending> inFlight=new HashMap<>();
            long conversionNs=0,conversionCount=0,codecNs=0,codecCount=0;
            long sourceNs=0,busNs=0,phoneNs=0,phoneMaxNs=0,freshCount=0,sendNs=0,sendMaxNs=0,sendCount=0;
            long inputMaxNs=0,lastOutputNs=0,outputGapMaxNs=0;int keyCount=0,maxFrameBytes=0;
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if((kcpRef==null || kcpRef.waitSnd()<256) && inFlight.size()<2 && FramePacing.shouldSubmit(now,nextFrame,lastSubmittedAt,source.hasFreshFrame(),profile.fps())) {
                    if(now>=nextSync) {Bundle b=new Bundle();b.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0);codec.setParameters(b);nextSync=now+500;}
                    long drawStartedNs=SystemClock.elapsedRealtimeNanos();
                    int input=source.draw(canvas,paint,submitted)?(gpu!=null?0:codec.dequeueInputBuffer(0)):-1;
                    if(input>=0) {
                        long pts=(now-began)*1000;
                        if(gpu!=null)gpu.submit(bitmap,pts,source.freshFrame());
                        else {
                            bitmap.getPixels(rgb,0,width,0,0,width,height);
                            Image image=codec.getInputImage(input);
                            if(image==null)throw new IllegalStateException("编码器未提供 YUV 输入图像，需适配此手机输入格式");
                            try{writeYuv(image,rgb,width,height,yRow);}finally{image.close();}
                            codec.queueInputBuffer(input,0,width*height*3/2,pts,0);
                        }
                        long queuedNs=SystemClock.elapsedRealtimeNanos();
                        conversionNs+=queuedNs-drawStartedNs;conversionCount++;
                        inputMaxNs=Math.max(inputMaxNs,queuedNs-drawStartedNs);
                        long captured=source.captureStartedNs(),ready=source.readyNs();
                        inFlight.put(pts,new Pending(captured>0?captured:drawStartedNs,ready>0?ready:drawStartedNs,drawStartedNs,queuedNs,source.freshFrame()));submitted++;
                        source.submitted();lastSubmittedAt=now;
                        nextFrame=FramePacing.nextDeadline(now,nextFrame,profile.fps());
                    }
                }
                int output;
                while((output=codec.dequeueOutputBuffer(info,0))!=MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if(output==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual=codec.getOutputFormat();csd=new byte[0];
                        for(String k:new String[]{"csd-0","csd-1"})if(actual.containsKey(k))csd=Avc.join(csd,Avc.annexB(Avc.bytes(actual.getByteBuffer(k))));
                        listener.log("实际输出 "+actual);continue;
                    }
                    if(output<0)continue;
                    byte[] data;
                    try {
                        ByteBuffer b=codec.getOutputBuffer(output);
                        if(b==null||info.size==0)continue;
                        b.position(info.offset);b.limit(info.offset+info.size);data=Avc.bytes(b);
                    } finally {codec.releaseOutputBuffer(output,false);}
                    if((info.flags&MediaCodec.BUFFER_FLAG_CODEC_CONFIG)!=0){csd=Avc.annexB(data);continue;}
                    boolean key=(info.flags&MediaCodec.BUFFER_FLAG_KEY_FRAME)!=0;
                    if(partial.size()>0 && partialPts!=info.presentationTimeUs)throw new IllegalStateException("编码器分片 PTS 不一致");
                    partialPts=info.presentationTimeUs;partialKey|=key;partial.write(data,0,data.length);
                    if((info.flags&MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)!=0)continue;
                    Pending pending=inFlight.remove(info.presentationTimeUs);
                    if(pending!=null){codecNs+=SystemClock.elapsedRealtimeNanos()-pending.queued();codecCount++;}
                    data=Avc.annexB(partial.toByteArray());partial.reset();key=partialKey||Avc.hasNal(data,5);partialKey=false;
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))data=Avc.join(csd,data);
                    if(key && (!Avc.hasNal(data,7)||!Avc.hasNal(data,8)))throw new IllegalStateException("关键帧缺少 SPS/PPS");
                    if(firstPts<0)firstPts=info.presentationTimeUs;
                    long timestamp=Math.max(0,(info.presentationTimeUs-firstPts)/1000);
                    if(saved!=null)saved.write(data);
                    long sendStartedNs=SystemClock.elapsedRealtimeNanos();
                    if(pxc!=null) {
                        pxc.sendAvc(data);
                        packets[0]++;
                        bytes[0]+=data.length;
                    } else protocol.sendFrame(data,timestamp,key,repeatKey,p->{
                        if(stopped)throw new InterruptedIOException("已停止");
                        if(kcpRef!=null){kcpRef.send(p);kcpRef.update(SystemClock.elapsedRealtime());}
                        else{if(video!=null)video.send(new DatagramPacket(p,p.length));packets[0]++;bytes[0]+=p.length;}
                    });frames++;
                    long sentNs=SystemClock.elapsedRealtimeNanos(),sendElapsed=sentNs-sendStartedNs;
                    if(lastOutputNs>0)outputGapMaxNs=Math.max(outputGapMaxNs,sentNs-lastOutputNs);
                    lastOutputNs=sentNs;maxFrameBytes=Math.max(maxFrameBytes,data.length);if(key)keyCount++;
                    sendNs+=sendElapsed;sendMaxNs=Math.max(sendMaxNs,sendElapsed);sendCount++;
                    if(pending!=null && pending.fresh()) {
                        sourceNs+=Math.max(0,pending.ready()-pending.captured());
                        busNs+=Math.max(0,pending.drawStarted()-pending.ready());
                        long age=Math.max(0,sentNs-pending.captured());phoneNs+=age;phoneMaxNs=Math.max(phoneMaxNs,age);freshCount++;
                    }
                }
                now=SystemClock.elapsedRealtime();
                long fresh=source.freshFrames();sourceFrames=Math.max(sourceFrames,fresh<0?submitted:fresh);
                if(kcpRef!=null && video!=null) {
                    for(int n=0;n<16;n++) {
                        DatagramPacket ack=new DatagramPacket(new byte[2048],2048);
                        try{video.receive(ack);}catch(SocketTimeoutException e){break;}
                        kcpRef.input(Arrays.copyOf(ack.getData(),ack.getLength()));
                    }
                    kcpRef.update(now);
                    if(kcpRef.getState()<0)throw new IOException("七寸KCP连接失效，请停止后重新连接仪表");
                }
                if(control!=null) {
                    if(now>=nextBeat) {
                        byte[] beat=NinebotProtocol.heartbeat(++counter);control.send(new DatagramPacket(beat,beat.length));
                        probes.put(counter,now);while(probes.size()>8)probes.remove(probes.keySet().iterator().next());nextBeat=now+1000;
                    }
                    for(int n=0;n<8;n++) {
                        DatagramPacket response=new DatagramPacket(new byte[2048],2048);
                        try{control.receive(response);}catch(SocketTimeoutException e){break;}
                        byte[] p=Arrays.copyOf(response.getData(),response.getLength());int c=NinebotProtocol.heartbeatReply(p);
                        Long sent=probes.remove(c);
                        if(sent!=null){replies++;lastReply=now;listener.log("RTCP #"+c+" 回应，往返 "+(SystemClock.elapsedRealtime()-sent)+"ms");}
                        else listener.log("RTCP RX "+p.length+"B "+NinebotProtocol.hex(p,48));
                    }
                }
                if(now>=nextStats) {
                    long elapsed=Math.max(1,now-lastStatsAt);
                    String rates=String.format(Locale.US,"来源 %.1f FPS · 编码 %.1f FPS",(sourceFrames-lastSourceFrames)*1000.0/elapsed,(frames-lastEncodedFrames)*1000.0/elapsed);
                    listener.stats((self?"本机自检":"发送中")+" · "+rates+"\n累计编码 "+frames+" 帧 · "+(zeeho?"TCP":"RTP")+" "+packets[0]+" 包 / "+bytes[0]/1024+" KiB\n"+
                        (self?"未发送网络数据":zeeho?"仪表已请求 "+packets[0]+" 帧": "仪表 RTCP 回应 "+replies+" 次"+(lastReply==0?"；尚无回应":"；距上次 "+(now-lastReply)/1000+" 秒")));
                    listener.log("FPS："+rates+"，目标 "+profile.fps()+" FPS");
                    if(kcpRef!=null)listener.log("KCP待确认/排队："+kcpRef.waitSnd()+"段");
                    listener.log(String.format(Locale.US,"手机耗时：画面合成+输入准备 %.1f ms/帧，编码提交至输出 %.1f ms/帧，待编码 %d 帧（非端到端延迟）",
                        conversionNs/1e6/Math.max(1,conversionCount),codecNs/1e6/Math.max(1,codecCount),inFlight.size()));
                    if(freshCount>0)listener.log(String.format(Locale.US,"新来源帧：采集转换 %.1f ms，等候编码 %.1f ms，处理开始至发送返回 %.1f / 最大 %.1f ms（%d帧；不含仪表显示/空口排队）",
                        sourceNs/1e6/freshCount,busNs/1e6/freshCount,phoneNs/1e6/freshCount,phoneMaxNs/1e6,freshCount));
                    listener.log(String.format(Locale.US,"封包/发送：平均 %.1f / 最大 %.1f ms/帧",sendNs/1e6/Math.max(1,sendCount),sendMaxNs/1e6));
                    listener.log(String.format(Locale.US,"节奏：来源最大间隔 %.1f ms，输出最大间隔 %.1f ms，输入最长 %.1f ms，最大压缩帧 %.1f KiB，关键帧 %d（静止补帧间隔会变长）",
                        source.maxReadyGapNs()/1e6,outputGapMaxNs/1e6,inputMaxNs/1e6,maxFrameBytes/1024.0,keyCount));
                    inputMaxNs=0;outputGapMaxNs=0;keyCount=0;maxFrameBytes=0;
                    sourceNs=0;busNs=0;phoneNs=0;phoneMaxNs=0;freshCount=0;sendNs=0;sendMaxNs=0;sendCount=0;
                    conversionNs=0;conversionCount=0;codecNs=0;codecCount=0;
                    lastStatsAt=now;lastSourceFrames=sourceFrames;lastEncodedFrames=frames;
                    nextStats=now+1000;
                }
                LockSupport.parkNanos(1000000);
            }
            listener.log((self?"SELF_TEST_OK":"发送结束")+"：来源更新 "+sourceFrames+" 帧，编码 "+frames+" 帧，封包 "+packets[0]+" 个"+(zeeho?"（TCP）":"，RTCP 回应 "+replies+" 次")+
                (capture==null?"":"，本机视频="+capture.getName()));
        } catch(Exception e) {if(!stopped)listener.log("会话失败："+e.getClass().getSimpleName()+" / "+e.getMessage());}
        finally {
            if(pxc!=null){pxc.finishMedia();pxc.close();tailing=null;}
            if(control!=null) {try {byte[] b=NinebotProtocol.bye();control.send(new DatagramPacket(b,b.length));}catch(Exception ignored){} control.close();control=null;}
            if(video!=null){video.close();video=null;}
            if(codec!=null){try{codec.stop();}catch(Exception ignored){}codec.release();}
            if(gpu!=null)gpu.close();
            if(bitmap!=null)bitmap.recycle();if(saved!=null)try{saved.close();}catch(IOException ignored){}
            source.close();
            listener.finished();
        }
    }
    /** 张雪 ZXMOTO：仪表回报的尺寸/帧率/码率就是编码参数，因此握手要先于编码器创建。 */
    private void runZxMoto() {
        MediaCodec codec = null; GpuEncoderSurface gpu = null; Bitmap bitmap = null;
        ZxMotoConnection connection = null;
        try {
            if (stopped) return;
            int srcWidth = sourceWidth > 0 ? sourceWidth : profile.width();
            int srcHeight = sourceHeight > 0 ? sourceHeight : profile.height();
            listener.stats("正在连接张雪仪表 " + directRemote.getHostAddress());
            listener.log("ZXMOTO：仪表 " + directRemote.getHostAddress() + "，控制通道 " + profile.zxmotoControlPort()
                + "，视频通道 " + profile.zxmotoVideoPort() + "，源画布 " + srcWidth + "×" + srcHeight);
            ZxMotoProtocol.Parameters negotiated = null;
            IOException lastError = null;
            for (int attempt = 1; attempt <= 3 && !stopped && negotiated == null; attempt++) {
                connection = new ZxMotoConnection(directRemote, directNetwork, srcWidth, srcHeight,
                    profile.zxmotoVideoPort(), profile.zxmotoControlPort(), listener);
                zxmoto = connection;
                try {
                    negotiated = connection.start();
                } catch (IOException error) {
                    lastError = error;
                    listener.log("ZXMOTO 第 " + attempt + "/3 次连接失败：" + error.getMessage());
                    connection.close();
                    connection = null;
                    zxmoto = null;
                    if (attempt < 3 && !stopped) Thread.sleep(1_500);
                }
            }
            if (negotiated == null) throw lastError != null ? lastError : new IOException("ZXMOTO 连接失败");
            if (stopped) return;
            readyAt = SystemClock.elapsedRealtime();
            // 与 500RR 参考实现一致：视频时间戳以“会话开始”为基准，而不是首帧 PTS。
            long sessionStart = SystemClock.elapsedRealtime();
            int width = negotiated.width(), height = negotiated.height();
            // 编码帧率不超过 CarLife 实际协商帧率，避免把同一帧重复编码浪费 CPU/码率。
            int fps = Math.max(5, negotiated.fps());
            int actualSourceFps = sourceFps == null ? 0 : sourceFps.getAsInt();
            if (actualSourceFps > 0 && actualSourceFps < fps) {
                listener.log("仪表要求 " + fps + "fps，CarLife 源 " + actualSourceFps + "fps，按 " + actualSourceFps + "fps 编码");
                fps = actualSourceFps;
            }
            int bitrate = Math.min(8_000_000, Math.max(250_000, negotiated.bitrateKbps() * 1_000));
            StreamProfile target = new StreamProfile(width, height, fps, bitrate, 0, profile.scale(),
                StreamProfile.Codec.H264, 80, StreamProfile.Transport.ZXMOTO_TCP);
            source.retarget(width, height);
            android.graphics.Point phone = phoneSize();
            connection.sendWindow(phone.x, phone.y);
            listener.log("ZXMOTO 已协商 " + width + "×" + height + " @" + fps + "fps " + bitrate / 1_000 + "kbps（竖屏 "
                + negotiated.portraitWidth() + "×" + negotiated.portraitHeight() + "），已上报手机窗口 "
                + phone.x + "×" + phone.y);

            MediaFormat format = MediaFormat.createVideoFormat("video/avc", target.width(), target.height());
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            format.setInteger(MediaFormat.KEY_BIT_RATE, target.bitrate());
            format.setInteger(MediaFormat.KEY_FRAME_RATE, target.fps());
            // 与 500RR 参考实现对齐：Baseline、1 秒 GOP、CBR。
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            format.setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline);
            format.setInteger(MediaFormat.KEY_BITRATE_MODE,
                MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR);
            format.setInteger(MediaFormat.KEY_PRIORITY, 0);
            format.setInteger(MediaFormat.KEY_LATENCY, 1);
            if (Build.VERSION.SDK_INT >= 29) format.setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0);
            String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
            listener.log("ZXMOTO 编码器候选：" + name + "，目标 " + target.width() + "×" + target.height() + "@" + target.fps());
            try {
                if (name == null) throw new IllegalStateException("没有 Surface H.264 编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                gpu = new GpuEncoderSurface(codec.createInputSurface(), target.width(), target.height(), hardwareInput);
                gpuSurface = gpu;
                gpu.setPreviewSurface(previewSurface);
                if (hardwareRect != null) gpu.setContentRect(hardwareRect);
                if (hardwareInput) {
                    gpu.setDecoderSize(sourceWidth, sourceHeight);
                    android.view.Surface sink = gpu.decoderSurface();
                    boolean accepted = sink != null && listener.onHardwareSurface(sink);
                    if (!accepted) {
                        listener.log("ZXMOTO 硬解直通不可用，回退软解");
                        hardwareInput = false;
                        listener.onHardwareFallback();
                    } else {
                        listener.log("ZXMOTO 硬解直通已启用");
                    }
                }
                codec.start();
            } catch (Exception error) {
                boolean attemptedHardware = hardwareInput;
                hardwareInput = false;
                disableHardwareInput();
                // 先让 CarLife 侧关掉硬解 sink，再释放编码器 Surface，避免解码器仍向已释放的
                // Surface 输出；随后重建 YUV 编码器并使用软件转码链路。
                if (attemptedHardware) {
                    try { listener.onHardwareFallback(); } catch (Exception ignored) {}
                }
                if (gpu != null) { gpu.close(); gpu = null; }
                if (codec != null) { codec.release(); codec = null; }
                listener.log("ZXMOTO Surface 输入不可用，回退 YUV：" + error.getMessage());
                format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
                name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format);
                if (name == null) throw new IllegalStateException("手机没有支持此配置的 H.264 编码器");
                codec = MediaCodec.createByCodecName(name);
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                codec.start();
            }

            bitmap = Bitmap.createBitmap(target.width(), target.height(), Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            int[] rgb = gpu == null ? new int[target.width() * target.height()] : null;
            byte[] yRow = gpu == null ? new byte[target.width()] : null;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            ByteArrayOutputStream partial = new ByteArrayOutputStream();
            java.util.List<byte[]> packets = new ArrayList<>();
            java.util.List<byte[]> sets = new ArrayList<>();
            ByteArrayOutputStream picture = new ByteArrayOutputStream();
            long partialPts = -1; boolean partialKey = false;
            byte[] csd = new byte[0];
            boolean parameterSetsSent = false;
            byte[] sentCsd = new byte[0];
            long began = SystemClock.elapsedRealtime(), nextFrame = began, nextWindow = began + 2_000, nextStats = began + 1_000, nextLog = began + 10_000;
            long firstPts = -1, lastSubmittedAt = -1, lastFreshAt = began, lastRepeatLog = began;
            long lastSyncRequest = 0, catchUpSince = 0;
            boolean catchUp = false;
            int frames = 0, statFrames = 0, pending = 0, dumped = 0;
            while (!stopped) {
                long now = SystemClock.elapsedRealtime();
                connection.checkHealth();
                if (now >= nextWindow) {
                    connection.sendWindow(phone.x, phone.y);
                    nextWindow = now + 2_000;
                }
                // 与其它仪表一致：没有新画面时按 2 帧间隔重发上一帧，保持码流连续，
                // 避免车机侧因长时间收不到数据停在最后一帧（iOS 也是每帧周期持续发送）。
                boolean fresh = source.hasFreshFrame();
                long lag = connection.lagFromCar(now - began);
                if (lag > 2_000 && !catchUp) {
                    catchUp = true;
                    catchUpSince = now;
                    listener.log("ZXMOTO 进入追帧模式：仪表时间差 " + lag + "ms，只发送关键帧");
                }
                if (catchUp && now - catchUpSince > 5_000) {
                    catchUp = false;
                    listener.log("ZXMOTO 追帧超时未拿到关键帧，恢复发送");
                }
                if (catchUp && now - lastSyncRequest > 1_000) {
                    Bundle sync = new Bundle();
                    sync.putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0);
                    codec.setParameters(sync);
                    lastSyncRequest = now;
                }
                boolean submit = FramePacing.shouldSubmit(now, nextFrame, lastSubmittedAt, fresh, target.fps());
                if (catchUp) submit = fresh && submit;
                if (hardwareInput) {
                    // 帧由解码器直接推进编码器 Surface，这里只负责把新帧画进去。
                    gpu.pumpTexture();
                } else {
                    // 从硬解切回软解时，先由 GL 线程释放预览窗口，避免和 surfaceDecoder
                    // 同时把同一个 Surface 当生产者。
                    if (gpu != null) gpu.releasePreviewOnGlThread();
                    if (submit) {
                        int input = source.draw(canvas, paint, frames) ? (gpu != null ? 0 : codec.dequeueInputBuffer(0)) : -1;
                        if (input >= 0) {
                            long pts = (now - began) * 1_000;
                            if (gpu != null) gpu.submit(bitmap, pts, source.freshFrame());
                            else {
                                bitmap.getPixels(rgb, 0, target.width(), 0, 0, target.width(), target.height());
                                Image image = codec.getInputImage(input);
                                if (image == null) throw new IllegalStateException("编码器未提供 YUV 输入图像，需适配此手机输入格式");
                                try { writeYuv(image, rgb, target.width(), target.height(), yRow); } finally { image.close(); }
                                codec.queueInputBuffer(input, 0, target.width() * target.height() * 3 / 2, pts, 0);
                            }
                            source.submitted();
                            lastSubmittedAt = now;
                            if (fresh) {
                                lastFreshAt = now;
                            } else if (now - lastFreshAt > 5_000 && now - lastRepeatLog > 10_000) {
                                lastRepeatLog = now;
                                listener.log("CarLife 已 " + ((now - lastFreshAt) / 1000) + " 秒没有新画面，正在重发上一帧");
                            }
                            pending++;
                            nextFrame = FramePacing.nextDeadline(now, nextFrame, target.fps());
                        }
                    }
                }
                int output;
                while ((output = codec.dequeueOutputBuffer(info, 0)) != MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        MediaFormat actual = codec.getOutputFormat();
                        csd = new byte[0];
                        for (String key : new String[]{"csd-0", "csd-1"})
                            if (actual.containsKey(key)) csd = Avc.join(csd, Avc.annexB(Avc.bytes(actual.getByteBuffer(key))));
                        continue;
                    }
                    if (output < 0) continue;
                    byte[] data;
                    try {
                        ByteBuffer buffer = codec.getOutputBuffer(output);
                        if (buffer == null || info.size == 0) continue;
                        buffer.position(info.offset); buffer.limit(info.offset + info.size);
                        data = Avc.bytes(buffer);
                    } finally { codec.releaseOutputBuffer(output, false); }
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0) { csd = Avc.annexB(data); continue; }
                    boolean key = (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
                    if (partial.size() > 0 && partialPts != info.presentationTimeUs) {
                        listener.log("ZXMOTO 编码器分片 PTS 不一致，丢弃上一帧");
                        partial.reset();
                        partialKey = false;
                    }
                    partialPts = info.presentationTimeUs; partialKey |= key;
                    partial.write(data, 0, data.length);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_PARTIAL_FRAME) != 0) continue;
                    data = Avc.annexB(partial.toByteArray()); partial.reset();
                    key = partialKey || Avc.hasNal(data, 5); partialKey = false;
                    boolean needParameterSets = false;
                    if (key) {
                        needParameterSets = !parameterSetsSent || !java.util.Arrays.equals(sentCsd, csd);
                        if (needParameterSets) {
                            // 只有需要重发参数集时才要求关键帧带 SPS/PPS；
                            // 后续关键帧可以只带 IDR（官方码流也是如此）。
                            data = Avc.join(csd, data);
                            if (Avc.parameterSet(data, 7) == null || Avc.parameterSet(data, 8) == null)
                                throw new IllegalStateException("关键帧缺少 SPS/PPS");
                        }
                    }
                    long milliseconds = Math.max(0, SystemClock.elapsedRealtime() - sessionStart);
                    if (catchUp && !key) {
                        pending = Math.max(0, pending - 1);
                        continue;
                    }
                    ZxMotoFrames.buildInto(data, key, needParameterSets, milliseconds, packets, picture);
                    if (key && needParameterSets && !packets.isEmpty()) {
                        if (packets.size() < 2) listener.log("ZXMOTO 关键帧只含参数集，无图像，已跳过图像");
                        parameterSetsSent = true;
                        sentCsd = csd.clone();
                        listener.log("ZXMOTO 已发送参数集（NAL " + ZxMotoProtocol.nalTypes(data) + "）");
                    }
                    if (frames == 0) {
                        for (byte[] packet : packets) {
                            listener.log("ZXMOTO 首帧包 " + packet.length + "B " + ZxMotoProtocol.hex(packet, 28));
                        }
                    }
                    if (dumped < 30) {
                        dumped++;
                        DiagnosticLog.INSTANCE.appendStream(data);
                    }
                    long sendStarted = SystemClock.elapsedRealtime();
                    connection.send(packets.toArray(new byte[0][]));
                    long sendCost = SystemClock.elapsedRealtime() - sendStarted;
                    if (sendCost > 500) {
                        listener.log("ZXMOTO 视频发送阻塞 " + sendCost + "ms（车机未读取）");
                    }
                    lastSendAt = SystemClock.elapsedRealtime();
                    if (catchUp && key) {
                        catchUp = false;
                        listener.log("ZXMOTO 追帧模式结束：已发送关键帧");
                    }
                    if (frames == 0) listener.log("ZXMOTO 已发送首帧");
                    pending = Math.max(0, pending - 1);
                    frames++; statFrames++;
                }
                if (now >= nextStats) {
                    listener.stats("张雪仪表发送中 · " + statFrames + " 帧/秒 · " + target.width() + "×" + target.height()
                        + " " + target.fps() + "fps " + target.bitrate() / 1_000 + "kbps");
                    if (now >= nextLog) {
                        listener.log("ZXMOTO 累计 " + frames + " 帧 · " + statFrames + "fps");
                        nextLog = now + 10_000;
                    }
                    statFrames = 0; nextStats = now + 1_000;
                }
                // 有编码任务时 1 ms 轮询；空闲时最多 8 ms 一次，减少唤醒与耗电。
                long sleepMs = 1;
                if (pending == 0) {
                    long untilFrame = source.hasFreshFrame() ? Math.max(1, nextFrame - now) : 8;
                    sleepMs = Math.max(1, Math.min(8, Math.min(untilFrame, Math.min(nextWindow - now, nextStats - now))));
                }
                LockSupport.parkNanos(sleepMs * 1_000_000L);
            }
            listener.log("ZXMOTO 发送结束，共 " + frames + " 帧");
        } catch (Exception error) {
            if (!stopped) listener.log("ZXMOTO 会话失败：" + error.getClass().getSimpleName() + " / " + error.getMessage());
        } finally {
            if (connection != null) connection.close();
            zxmoto = null;
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) {} codec.release(); }
            gpuSurface = null;
            if (gpu != null) gpu.close();
            if (bitmap != null) bitmap.recycle();
            source.close();
            listener.finished();
        }
    }

    /** 最近一次成功发送视频包的时间（elapsedRealtime），供上层看门狗判断是否卡死。 */
    public long lastSendAt() { return lastSendAt; }

    /** 协商完成、可以开始编码的时间；0 表示尚未就绪。 */
    public long readyAt() { return readyAt; }

    /** 运行时从硬解直通切回软解；发送循环下一轮会改走 Bitmap→GL 上传并释放 GL 预览窗口。 */
    public void disableHardwareInput() {
        hardwareInput = false;
        previewSurface = null;
        GpuEncoderSurface gpu = gpuSurface;
        if (gpu != null) gpu.setPreviewSurface(null);
    }

    /** 手机预览 Surface；单解码器硬解模式下同一个 GL 纹理同时画到预览和编码器。 */
    public void setPreviewSurface(android.view.Surface surface) {
        previewSurface = surface;
        GpuEncoderSurface gpu = gpuSurface;
        if (gpu != null) gpu.setPreviewSurface(surface);
    }

    /** GL 预览是否仍占用手机 Surface；软解接管前由上层等待它释放。 */
    public boolean previewActive() {
        GpuEncoderSurface gpu = gpuSurface;
        return gpu != null && gpu.previewActive();
    }

    /** 0x06 上报手机横屏像素尺寸，按官方抓包取真实分辨率。 */
    private android.graphics.Point phoneSize() {
        android.graphics.Point size = new android.graphics.Point();
        android.view.WindowManager windows = (android.view.WindowManager) context.getSystemService(android.content.Context.WINDOW_SERVICE);
        if (windows != null) try { windows.getDefaultDisplay().getRealSize(size); } catch (Exception ignored) {}
        if (size.x <= 0 || size.y <= 0) { size.x = 1080; size.y = 2400; }
        return size;
    }

    private static boolean isTransientJpegSocketError(Exception error) {
        if (error instanceof PortUnreachableException || error instanceof NoRouteToHostException) return true;
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof ErrnoException errno) {
                return errno.errno == OsConstants.ECONNREFUSED || errno.errno == OsConstants.EHOSTUNREACH
                    || errno.errno == OsConstants.ENETUNREACH || errno.errno == OsConstants.ENETDOWN
                    || errno.errno == OsConstants.EADDRNOTAVAIL || errno.errno == OsConstants.ENOBUFS
                    || errno.errno == OsConstants.EAGAIN;
            }
        }
        return false;
    }

    private boolean openJpegSockets() throws Exception {
        boolean waitingForRoute = false;
        while (!stopped) {
            try {
                video = socket(NinebotProtocol.VIDEO_PORT);
                control = socket(NinebotProtocol.CONTROL_PORT);
                return true;
            } catch (Exception error) {
                if (video != null) {
                    video.close();
                    video = null;
                }
                if (!isTransientJpegSocketError(error)) throw error;
                if (!waitingForRoute) {
                    String message = "九号 4.3 寸：仪表网络尚未就绪，正在重试";
                    listener.stats(message);
                    listener.log(message + "（" + error.getMessage() + "）");
                    waitingForRoute = true;
                }
                SystemClock.sleep(250);
            }
        }
        return false;
    }

    private void runJpeg() {
        Bitmap bitmap=null;FileOutputStream saved=null;
        NinebotJpegProtocol protocol=new NinebotJpegProtocol(new java.security.SecureRandom().nextInt());
        long timestampBase=new java.security.SecureRandom().nextInt()&0xffffffffL,lastTimestamp=timestampBase;
        long[] packetCount={0},byteCount={0};int frames=0,replies=0,counter=0;
        boolean self=route==null;
        NinebotJpegHeartbeat heartbeat = new NinebotJpegHeartbeat();
        String finishedReason = null;
        try {
            if (!self && !openJpegSockets()) return;
            if(capture!=null)saved=new FileOutputStream(capture);
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            long began=SystemClock.elapsedRealtime(),nextFrame=began,nextBeat=began,nextStats=began+1000;
            long priorFrames=0,priorAt=began;
            listener.log("JPEG/RTP："+profile.width()+"×"+profile.height()+" / "+profile.fps()+"FPS / 质量"+profile.jpegQuality()+"；1400字节分片，不使用H.264关键帧重复");
            if (!self) {
                listener.log("UDP "+route.local().getHostAddress()+":5012/5013 → "+route.remote().getHostAddress()+"（已验证P2P路由）");
                listener.stats("等待九号 4.3 寸仪表回应…");
            }
            while(!stopped && (!self || SystemClock.elapsedRealtime()-began<3000)) {
                long now=SystemClock.elapsedRealtime();
                if (!self) {
                    if (now >= nextBeat) {
                        int id = counter++;
                        byte[] probe = NinebotJpegProtocol.heartbeat(id);
                        try {
                            control.send(new DatagramPacket(probe, probe.length));
                            heartbeat.sent(id, SystemClock.elapsedRealtime());
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        nextBeat = now + 1_000;
                    }
                    for (int n = 0; n < 8 && !stopped; n++) {
                        DatagramPacket response = new DatagramPacket(new byte[2048], 2048);
                        try {
                            control.receive(response);
                        } catch (SocketTimeoutException timeout) {
                            break;
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                            break;
                        }
                        byte[] packet = Arrays.copyOf(response.getData(), response.getLength());
                        int id = NinebotProtocol.heartbeatReply(packet);
                        long delay = heartbeat.receive(id, SystemClock.elapsedRealtime());
                        if (delay >= 0) {
                            replies++;
                            if (replies == 1) listener.log("九号 4.3 寸收到有效 RTCP 回应 #" + id + "，往返 " + delay + "ms");
                        }
                    }
                    now = SystemClock.elapsedRealtime();
                    NinebotJpegHeartbeat.State state = heartbeat.state(now);
                    if (state == NinebotJpegHeartbeat.State.LOST) {
                        finishedReason = "九号 4.3 寸仪表已停止回应，投屏已结束";
                        listener.log(finishedReason);
                        break;
                    }
                    if (state == NinebotJpegHeartbeat.State.WAITING) {
                        if (now >= nextStats) {
                            listener.stats("等待九号 4.3 寸仪表回应，请检查仪表是否已进入投屏模式");
                            nextStats = now + 1_000;
                        }
                        LockSupport.parkNanos(5_000_000);
                        continue;
                    }
                }
                if(now>=nextFrame) {
                    if(source.draw(canvas,paint,frames)) {
                        encoded.reset();if(!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),encoded))throw new IOException("JPEG编码失败");
                        if (!self && heartbeat.state(SystemClock.elapsedRealtime()) != NinebotJpegHeartbeat.State.READY) continue;
                        byte[] data=encoded.toByteArray();lastTimestamp=(timestampBase+now-began)&0xffffffffL;
                        if(saved!=null)saved.write(data);
                        try {
                            protocol.sendFrame(data,lastTimestamp,p->{
                                if(stopped)throw new InterruptedIOException("已停止");
                                if(video!=null)video.send(new DatagramPacket(p,p.length));packetCount[0]++;byteCount[0]+=p.length;
                            });
                            frames++;
                        } catch (IOException error) {
                            if (!isTransientJpegSocketError(error)) throw error;
                        }
                        source.submitted();
                    }
                    nextFrame=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),nextFrame,profile.fps());
                }
                now=SystemClock.elapsedRealtime();
                if(now>=nextStats) {
                    long fresh=source.freshFrames();
                    String status = self ? "本机自检" : frames == 0 ? "仪表已回应，等待发送画面" : "手机已发送画面，仪表显示状态未知";
                    listener.stats(status+String.format(Locale.US," · %.1f FPS",(frames-priorFrames)*1000.0/Math.max(1,now-priorAt))+"\nJPEG "+frames+"帧 · RTP "+packetCount[0]+"包 / "+byteCount[0]/1024+"KiB · RTCP回应 "+replies+"次");
                    listener.log("JPEG统计：来源 "+(fresh<0?frames:fresh)+" 帧，编码 "+frames+" 帧，发送 "+packetCount[0]+" 包，回应 "+replies+" 次");
                    priorFrames=frames;priorAt=now;nextStats=now+1000;
                }
                LockSupport.parkNanos(1000000);
            }
            listener.log((self?"JPEG_SELF_TEST_OK":"JPEG发送结束")+"：编码 "+frames+" 帧，RTP "+packetCount[0]+" 包，RTCP回应 "+replies+" 次"+(capture==null?"":"，本机文件="+capture.getName()));
        }catch(Exception e){
            if (!stopped) {
                finishedReason = "JPEG会话失败："+e.getClass().getSimpleName()+" / "+e.getMessage();
                listener.log(finishedReason);
            }
        }
        finally {
            if (control != null) {
                if (heartbeat.state(SystemClock.elapsedRealtime()) == NinebotJpegHeartbeat.State.READY) {
                    try {
                        byte[] goodbye = protocol.bye(lastTimestamp, System.currentTimeMillis());
                        control.send(new DatagramPacket(goodbye, goodbye.length));
                    } catch (IOException ignored) {}
                }
                control.close();
                control = null;
            }
            if(video!=null){video.close();video=null;}if(bitmap!=null)bitmap.recycle();
            if(saved!=null)try{saved.close();}catch(IOException ignored){}source.close();listener.finished(finishedReason);
        }
    }
    private void runTailing() {
        Bitmap bitmap=null;TailingConnection connection=new TailingConnection(context,route,profile,listener);tailing=connection;
        try {
            if(stopped)return;
            connection.start();if(stopped)return;
            bitmap=Bitmap.createBitmap(profile.width(),profile.height(),Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(bitmap);Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
            ByteArrayOutputStream encoded=new ByteArrayOutputStream(32768);
            int frames=0,previous=0;long now=SystemClock.elapsedRealtime(),next=now,at=now,nextLog=now+5000;
            while(!stopped) {
                now=SystemClock.elapsedRealtime();
                if(now>=next) {
                    if(source.draw(canvas,paint,frames)) {
                        encoded.reset();if(!bitmap.compress(Bitmap.CompressFormat.JPEG,profile.jpegQuality(),encoded))throw new IOException("JPEG编码失败");
                        connection.send(encoded.toByteArray());frames++;source.submitted();
                    }
                    next=FramePacing.nextDeadline(SystemClock.elapsedRealtime(),next,profile.fps());
                }
                if(now-at>=1000) {
                    listener.stats(String.format(Locale.US,"台铃会话已就绪 · %.1f FPS\nJPEG %d 帧 · 仪表反馈 %d 次",(frames-previous)*1000.0/(now-at),frames,frames));
                    previous=frames;at=now;
                }
                if(now>=nextLog){listener.log("台铃JPEG累计发送 "+frames+" 帧，仪表有效反馈 "+frames+" 次");nextLog=now+5000;}
                LockSupport.parkNanos(1000000);
            }
        }catch(Exception e){if(!stopped)listener.log("台铃投屏失败："+e.getClass().getSimpleName()+" / "+e.getMessage());}
        finally{connection.close();tailing=null;if(bitmap!=null)bitmap.recycle();source.close();listener.finished();}
    }
    private static void writeYuv(Image image,int[] rgb,int width,int height,byte[] yRow) {
        Image.Plane[] planes=image.getPlanes();
        if(planes.length!=3)throw new IllegalStateException("不是三平面 YUV420 图像");
        ByteBuffer y=planes[0].getBuffer(),u=planes[1].getBuffer(),v=planes[2].getBuffer();
        int y0=y.position(),u0=u.position(),v0=v.position();
        int ys=planes[0].getRowStride(),yp=planes[0].getPixelStride();
        int us=planes[1].getRowStride(),up=planes[1].getPixelStride();
        int vs=planes[2].getRowStride(),vp=planes[2].getPixelStride();
        for(int row=0;row<height;row++) {
          for(int col=0;col<width;col++) {
            int color=rgb[row*width+col],r=(color>>16)&255,g=(color>>8)&255,b=color&255;
            byte luma=(byte)clamp(((66*r+129*g+25*b+128)>>8)+16);
            if(yp==1)yRow[col]=luma;else y.put(y0+row*ys+col*yp,luma);
            if((row&1)==0 && (col&1)==0) {
                int ar=0,ag=0,ab=0;
                for(int dy=0;dy<2;dy++)for(int dx=0;dx<2;dx++){int p=rgb[(row+dy)*width+col+dx];ar+=(p>>16)&255;ag+=(p>>8)&255;ab+=p&255;}
                ar/=4;ag/=4;ab/=4;
                u.put(u0+(row/2)*us+(col/2)*up,(byte)clamp(((-38*ar-74*ag+112*ab+128)>>8)+128));
                v.put(v0+(row/2)*vs+(col/2)*vp,(byte)clamp(((112*ar-94*ag-18*ab+128)>>8)+128));
            }
          }
          if(yp==1){y.position(y0+row*ys);y.put(yRow,0,width);}
        }
    }
    private static int clamp(int n){return Math.max(0,Math.min(255,n));}
}
