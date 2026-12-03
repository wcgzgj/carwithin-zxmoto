package com.example.carwithin;

import android.graphics.Bitmap;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.view.Surface;
import java.nio.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Sender-thread-only Bitmap upload to the encoder. No CPU RGB-to-YUV conversion. */
final class GpuEncoderSurface implements AutoCloseable {
    private final Surface input;
    private final int width,height;
    private EGLDisplay display=EGL14.EGL_NO_DISPLAY;
    private EGLContext context=EGL14.EGL_NO_CONTEXT;
    private EGLSurface window=EGL14.EGL_NO_SURFACE;
    private EGLConfig eglConfig;
    // 单解码器：同一帧同时画到编码器 Surface 和手机预览 Surface。
    private volatile Surface previewSurface;
    private Surface previewSource;
    private EGLSurface previewWindow=EGL14.EGL_NO_SURFACE;
    private volatile boolean previewWindowActive;
    private volatile boolean previewNeedsRedraw;
    private boolean textureUpdated;
    private int program,texture,position,uv,sampler;
    private boolean textureReady;
    // 硬解直通：解码器输出到 SurfaceTexture，同一 EGL 上下文里再画到编码器 Surface。
    private SurfaceTexture cameraTexture;
    private Surface decoderSurface;
    private int oesProgram,oesTexture,oesPosition,oesUv,oesSampler,oesMatrix;
    private final AtomicBoolean texturePending=new AtomicBoolean();
    private final float[] textureMatrix=new float[16];
    private final FloatBuffer vertices=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private final FloatBuffer oesVertices=ByteBuffer.allocateDirect(16*4).order(ByteOrder.nativeOrder()).asFloatBuffer();
    private android.graphics.Rect contentRect;
    GpuEncoderSurface(Surface input,int width,int height) { this(input,width,height,false); }
    GpuEncoderSurface(Surface input,int width,int height,boolean externalInput) {
        this.input=input;this.width=width;this.height=height;
        try {
            display=EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            int[] versions=new int[2];
            require(display!=EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display,versions,0,versions,1),"eglInitialize");
            int[] attributes={EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,
                EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,0x3142,1,EGL14.EGL_NONE};
            EGLConfig[] configs=new EGLConfig[1];int[] count=new int[1];
            require(EGL14.eglChooseConfig(display,attributes,0,configs,0,1,count,0) && count[0]>0,"eglChooseConfig(recordable)");
            eglConfig=configs[0];
            context=EGL14.eglCreateContext(display,eglConfig,EGL14.EGL_NO_CONTEXT,new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
            require(context!=EGL14.EGL_NO_CONTEXT,"eglCreateContext");
            window=EGL14.eglCreateWindowSurface(display,eglConfig,input,new int[]{EGL14.EGL_NONE},0);
            require(window!=EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,window,window,context),"eglMakeCurrent");
            String vertex="attribute vec2 aPosition;attribute vec2 aUv;varying vec2 vUv;void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=aUv;}";
            String fragment="precision mediump float;uniform sampler2D uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";
            int vs=shader(GLES20.GL_VERTEX_SHADER,vertex),fs=0;
            try {
                fs=shader(GLES20.GL_FRAGMENT_SHADER,fragment);
                program=GLES20.glCreateProgram();GLES20.glAttachShader(program,vs);GLES20.glAttachShader(program,fs);GLES20.glLinkProgram(program);
                int[] linked=new int[1];GLES20.glGetProgramiv(program,GLES20.GL_LINK_STATUS,linked,0);
                require(linked[0]!=0,"GL link: "+GLES20.glGetProgramInfoLog(program));
            } finally {GLES20.glDeleteShader(vs);if(fs!=0)GLES20.glDeleteShader(fs);}
            position=GLES20.glGetAttribLocation(program,"aPosition");uv=GLES20.glGetAttribLocation(program,"aUv");
            sampler=GLES20.glGetUniformLocation(program,"uTexture");
            require(position>=0 && uv>=0,"GL attributes");
            int[] names=new int[1];GLES20.glGenTextures(1,names,0);texture=names[0];
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
            // Bitmap first row is its top. Flip texture coordinates, not the displayed picture.
            vertices.put(new float[]{-1,-1,0,1, 1,-1,1,1, -1,1,0,0, 1,1,1,0}).position(0);
            // SurfaceTexture 的 transform matrix 已包含生产端方向；OES 使用标准 UV，不能叠加 Bitmap 的翻转。
            oesVertices.put(new float[]{-1,-1,0,0, 1,-1,1,0, -1,1,0,1, 1,1,1,1}).position(0);
            if(externalInput) setupExternal();
            checkGl("setup");
        } catch(RuntimeException e){close();throw e;}
    }
    private void setupExternal() {
        int[] names=new int[1];GLES20.glGenTextures(1,names,0);oesTexture=names[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,oesTexture);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
        String vertex="attribute vec2 aPosition;attribute vec2 aUv;varying vec2 vUv;uniform mat4 uMatrix;void main(){gl_Position=vec4(aPosition,0.0,1.0);vUv=(uMatrix*vec4(aUv,0.0,1.0)).xy;}";
        String fragment="#extension GL_OES_EGL_image_external : require\nprecision mediump float;uniform samplerExternalOES uTexture;varying vec2 vUv;void main(){gl_FragColor=texture2D(uTexture,vUv);}";
        int vs=shader(GLES20.GL_VERTEX_SHADER,vertex),fs=0;
        try {
            fs=shader(GLES20.GL_FRAGMENT_SHADER,fragment);
            oesProgram=GLES20.glCreateProgram();GLES20.glAttachShader(oesProgram,vs);GLES20.glAttachShader(oesProgram,fs);GLES20.glLinkProgram(oesProgram);
            int[] linked=new int[1];GLES20.glGetProgramiv(oesProgram,GLES20.GL_LINK_STATUS,linked,0);
            require(linked[0]!=0,"GL link external: "+GLES20.glGetProgramInfoLog(oesProgram));
        } finally {GLES20.glDeleteShader(vs);if(fs!=0)GLES20.glDeleteShader(fs);}
        oesPosition=GLES20.glGetAttribLocation(oesProgram,"aPosition");
        oesUv=GLES20.glGetAttribLocation(oesProgram,"aUv");
        oesSampler=GLES20.glGetUniformLocation(oesProgram,"uTexture");
        oesMatrix=GLES20.glGetUniformLocation(oesProgram,"uMatrix");
        require(oesPosition>=0&&oesUv>=0,"GL external attributes");
        cameraTexture=new SurfaceTexture(oesTexture);
        cameraTexture.setDefaultBufferSize(width,height);
        cameraTexture.setOnFrameAvailableListener(st->texturePending.set(true));
        decoderSurface=new Surface(cameraTexture);
    }

    /** 给 MediaCodec 解码器用的输出 Surface；null 表示硬解直通不可用。 */
    Surface decoderSurface(){return decoderSurface;}

    /** 解码器输出尺寸（通常是 CarLife 画布），SurfaceTexture 按它做缓冲。 */
    void setDecoderSize(int w,int h){if(cameraTexture!=null&&w>0&&h>0)cameraTexture.setDefaultBufferSize(w,h);}

    /** 编码画布上的内容区域（左上原点）；null 表示铺满。 */
    void setContentRect(android.graphics.Rect rect){contentRect=rect==null?null:new android.graphics.Rect(rect);}

    /** 手机预览 Surface；null 表示只输出仪表。可从任意线程调用。 */
    void setPreviewSurface(Surface surface){if(surface==previewSurface)return;previewSurface=surface;previewNeedsRedraw=true;}

    /** 预览窗口是否仍占用手机 Surface；软解接管前必须等它释放。 */
    boolean previewActive(){return previewWindowActive;}

    /** 软解路径接管预览前，在 GL 线程释放预览窗口，避免和 MediaCodec 争同一个 Surface。 */
    void releasePreviewOnGlThread() {
        if(display==EGL14.EGL_NO_DISPLAY||previewWindow==EGL14.EGL_NO_SURFACE) return;
        Surface next=previewSurface;
        if(next!=null&&next.isValid()) return;
        EGL14.eglMakeCurrent(display,window,window,context);
        releasePreviewWindow();
    }

    /** 把解码器最新一帧画到编码器 Surface，并同步刷新手机预览。返回是否画了新帧。 */
    boolean pumpTexture() {
        if(cameraTexture==null) return false;
        updatePreviewWindow();
        boolean drew=false;
        if(texturePending.getAndSet(false)) {
            cameraTexture.updateTexImage();
            cameraTexture.getTransformMatrix(textureMatrix);
            textureUpdated=true;
            drawEncoder();
            drew=true;
        }
        if(previewWindow!=EGL14.EGL_NO_SURFACE && textureUpdated && (drew||previewNeedsRedraw)) {
            drawPreview();
            previewNeedsRedraw=false;
        }
        return drew;
    }

    /** 把最新 OES 纹理画到编码器输入 Surface（仪表输出）。 */
    private void drawEncoder() {
        require(EGL14.eglMakeCurrent(display,window,window,context),"eglMakeCurrent(encoder)");
        GLES20.glViewport(0,0,width,height);
        if(contentRect!=null) {
            // 内容未铺满时先清整块编码画布，保证 FIT/画面边距外是黑色；铺满时省掉这次 clear。
            if(contentRect.left>0||contentRect.top>0||contentRect.right<width||contentRect.bottom<height) {
                GLES20.glClearColor(0f,0f,0f,1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            }
            int vx=contentRect.left,vy=height-contentRect.bottom;
            int vw=Math.max(1,contentRect.width()),vh=Math.max(1,contentRect.height());
            GLES20.glViewport(vx,vy,vw,vh);
        }
        GLES20.glUseProgram(oesProgram);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,oesTexture);
        GLES20.glUniform1i(oesSampler,0);
        GLES20.glUniformMatrix4fv(oesMatrix,1,false,textureMatrix,0);
        oesVertices.position(0);GLES20.glVertexAttribPointer(oesPosition,2,GLES20.GL_FLOAT,false,16,oesVertices);GLES20.glEnableVertexAttribArray(oesPosition);
        oesVertices.position(2);GLES20.glVertexAttribPointer(oesUv,2,GLES20.GL_FLOAT,false,16,oesVertices);GLES20.glEnableVertexAttribArray(oesUv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);checkGl("draw external");
        long ptsNs=cameraTexture.getTimestamp();
        require(EGLExt.eglPresentationTimeANDROID(display,window,ptsNs),"eglPresentationTimeANDROID(external)");
        require(EGL14.eglSwapBuffers(display,window),"eglSwapBuffers(external)");
    }

    /** 在 GL 线程按需创建/销毁预览窗口；Surface 失效或换新时自动重建。 */
    private void updatePreviewWindow() {
        Surface next=previewSurface;
        if(next==previewSource) {
            if(previewWindow!=EGL14.EGL_NO_SURFACE && (next==null||!next.isValid())) releasePreviewWindow();
            return;
        }
        releasePreviewWindow();
        previewSource=next;
        if(next==null||!next.isValid()) return;
        try {
            previewWindow=EGL14.eglCreateWindowSurface(display,eglConfig,next,new int[]{EGL14.EGL_NONE},0);
            if(previewWindow==null||previewWindow==EGL14.EGL_NO_SURFACE) {
                previewWindow=EGL14.EGL_NO_SURFACE;
                previewSource=next;
                previewWindowActive=false;
                android.util.Log.w("CarWithin","GL 预览窗口创建失败，手机预览将保持空白");
            } else {
                previewWindowActive=true;
                previewNeedsRedraw=true;
            }
        } catch(RuntimeException error) {
            previewWindow=EGL14.EGL_NO_SURFACE;
            previewSource=next;
            previewWindowActive=false;
            android.util.Log.w("CarWithin","GL 预览窗口创建异常：" + error.getMessage());
        }
    }

    private void releasePreviewWindow() {
        if(previewWindow!=EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(display,previewWindow);
            previewWindow=EGL14.EGL_NO_SURFACE;
        }
        previewSource=null;
        previewWindowActive=false;
        previewNeedsRedraw=false;
    }

    /** 把当前 OES 纹理画到手机预览窗口；失败只关闭预览，不影响仪表编码。 */
    private void drawPreview() {
        boolean failed=false;
        try {
            if(!EGL14.eglMakeCurrent(display,previewWindow,previewWindow,context)){failed=true;return;}
            EGL14.eglSwapInterval(display,0);
            int[] pw=new int[1],ph=new int[1];
            if(!EGL14.eglQuerySurface(display,previewWindow,EGL14.EGL_WIDTH,pw,0) ||
               !EGL14.eglQuerySurface(display,previewWindow,EGL14.EGL_HEIGHT,ph,0) ||
               pw[0]<=0||ph[0]<=0){failed=true;return;}
            GLES20.glViewport(0,0,pw[0],ph[0]);
            GLES20.glUseProgram(oesProgram);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,oesTexture);
            GLES20.glUniform1i(oesSampler,0);
            GLES20.glUniformMatrix4fv(oesMatrix,1,false,textureMatrix,0);
            oesVertices.position(0);GLES20.glVertexAttribPointer(oesPosition,2,GLES20.GL_FLOAT,false,16,oesVertices);GLES20.glEnableVertexAttribArray(oesPosition);
            oesVertices.position(2);GLES20.glVertexAttribPointer(oesUv,2,GLES20.GL_FLOAT,false,16,oesVertices);GLES20.glEnableVertexAttribArray(oesUv);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);
            if(!EGL14.eglSwapBuffers(display,previewWindow)) failed=true;
        } catch(RuntimeException error) {
            failed=true;
        } finally {
            if(!EGL14.eglMakeCurrent(display,window,window,context)) failed=true;
            if(failed) {
                android.util.Log.w("CarWithin","GL 预览绘制失败，释放预览窗口");
                Surface failedSource=previewSurface;
                releasePreviewWindow();
                // 同一个 Surface 不每帧重试；换 Surface 或重新 attach 时再建窗口。
                previewSource=failedSource;
            }
        }
    }

    void submit(Bitmap bitmap,long ptsUs,boolean changed) {
        require(EGL14.eglMakeCurrent(display,window,window,context),"eglMakeCurrent(encoder)");
        GLES20.glViewport(0,0,width,height);GLES20.glUseProgram(program);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,texture);
        if(!textureReady){GLUtils.texImage2D(GLES20.GL_TEXTURE_2D,0,bitmap,0);textureReady=true;}
        else if(changed)GLUtils.texSubImage2D(GLES20.GL_TEXTURE_2D,0,0,0,bitmap);
        GLES20.glUniform1i(sampler,0);
        vertices.position(0);GLES20.glVertexAttribPointer(position,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(position);
        vertices.position(2);GLES20.glVertexAttribPointer(uv,2,GLES20.GL_FLOAT,false,16,vertices);GLES20.glEnableVertexAttribArray(uv);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP,0,4);checkGl("draw");
        require(EGLExt.eglPresentationTimeANDROID(display,window,ptsUs*1000),"eglPresentationTimeANDROID");
        require(EGL14.eglSwapBuffers(display,window),"eglSwapBuffers");
    }
    private static int shader(int kind,String text) {
        int shader=GLES20.glCreateShader(kind);GLES20.glShaderSource(shader,text);GLES20.glCompileShader(shader);
        int[] compiled=new int[1];GLES20.glGetShaderiv(shader,GLES20.GL_COMPILE_STATUS,compiled,0);
        if(compiled[0]==0){String reason=GLES20.glGetShaderInfoLog(shader);GLES20.glDeleteShader(shader);throw new IllegalStateException("GL shader: "+reason);}
        return shader;
    }
    private static void require(boolean ok,String operation){if(!ok)throw new IllegalStateException(operation+" failed");}
    private static void checkGl(String operation){int error=GLES20.glGetError();if(error!=GLES20.GL_NO_ERROR)throw new IllegalStateException(operation+" GL=0x"+Integer.toHexString(error));}
    public void close() {
        if(display!=EGL14.EGL_NO_DISPLAY){
            if(context!=EGL14.EGL_NO_CONTEXT && window!=EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display,window,window,context)){
                if(texture!=0)GLES20.glDeleteTextures(1,new int[]{texture},0);
                if(program!=0)GLES20.glDeleteProgram(program);
                if(oesTexture!=0)GLES20.glDeleteTextures(1,new int[]{oesTexture},0);
                if(oesProgram!=0)GLES20.glDeleteProgram(oesProgram);
            }
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            if(previewWindow!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,previewWindow);
            if(window!=EGL14.EGL_NO_SURFACE)EGL14.eglDestroySurface(display,window);
            if(context!=EGL14.EGL_NO_CONTEXT)EGL14.eglDestroyContext(display,context);
            EGL14.eglReleaseThread();EGL14.eglTerminate(display);
        }
        window=EGL14.EGL_NO_SURFACE;context=EGL14.EGL_NO_CONTEXT;display=EGL14.EGL_NO_DISPLAY;texture=0;program=0;textureReady=false;
        previewWindow=EGL14.EGL_NO_SURFACE;previewSource=null;previewSurface=null;previewWindowActive=false;previewNeedsRedraw=false;textureUpdated=false;eglConfig=null;
        if(decoderSurface!=null){decoderSurface.release();decoderSurface=null;}
        if(cameraTexture!=null){cameraTexture.release();cameraTexture=null;}
        oesTexture=0;oesProgram=0;
        input.release();
    }
}
